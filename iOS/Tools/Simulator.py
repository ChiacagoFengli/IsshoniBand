"""Build once, run XCTest on dedicated simulators, and keep the evidence local."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import uuid

ROOT = Path(__file__).resolve().parents[1]
OUT = Path(os.environ.get("IB_REPORT_DIR", str(ROOT / "Report"))).resolve()
DERIVED = Path(os.environ.get("IB_DERIVED_DIR", str(ROOT / "DerivedData"))).resolve()
STATE = {}
SCREENS = ("home", "home-dark", "practice", "library", "arrange", "bookmarks", "mix", "settings", "help", "gp")
BUNDLE = "com.isshoniband.ios"


def record(stage, status, **info):
    STATE[stage] = dict(status=status, **info)
    (OUT / "stages.json").write_text(json.dumps(STATE, ensure_ascii=False, indent=2), encoding="utf-8")
    print(stage, status, info, flush=True)


def sim(*args, timeout=60):
    p = subprocess.run(["xcrun", "simctl", *args], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                       encoding="utf-8", errors="replace", timeout=timeout)
    if p.returncode:
        raise RuntimeError("simctl " + args[0] + " failed: " + p.stdout[-1800:])
    return p.stdout.strip()


def choices(inventory, family):
    """An installed iOS runtime may not have any pre-created devices."""
    options = []
    for runtime in inventory.get("runtimes", []):
        rid = runtime.get("identifier", "")
        if not runtime.get("isAvailable", True) or ".SimRuntime.iOS-" not in rid:
            continue
        version = tuple(int(n) for n in re.findall(r"[0-9]+", runtime.get("version", rid)))
        if not version or version[0] < 17:
            continue
        types = {}
        for device in inventory.get("devices", {}).get(rid, []):
            if device.get("isAvailable", True):
                types[device.get("deviceTypeIdentifier")] = device.get("name", "")
        for device in runtime.get("supportedDeviceTypes", []):
            if isinstance(device, dict):
                types[device.get("identifier")] = device.get("name", "")
        for tid, name in types.items():
            if not tid or not tid.startswith("com.apple.CoreSimulator.SimDeviceType." + family + "-"):
                continue
            # Never use a personal simulator name in the report.
            model = tid.split(".SimDeviceType.", 1)[-1].replace("-", " ")
            if not re.fullmatch(r"[a-zA-Z0-9 .()]+", model):
                continue
            # Prefer a normal phone, or a large iPad, on the newest installed runtime.
            priority = ("Pro" not in tid and "Max" not in tid and "Plus" not in tid and "SE-" not in tid
                        and "mini" not in tid) if family == "iPhone" else ("Pro" in tid and "13" in tid)
            numbers = tuple(int(n) for n in re.findall(r"[0-9]+", model))
            options.append((version, priority, numbers, rid, tid, model))
    return sorted(set(options), reverse=True)


def target(inventory, family, token):
    for version, _, _, rid, tid, model in choices(inventory, family):
        name = "Isshoni-" + token + "-" + family
        for item in inventory["devices"].get(rid, []):
            if (item.get("name") == name and item.get("deviceTypeIdentifier") == tid
                    and item.get("isAvailable", True)):
                if item.get("state") != "Shutdown":
                    raise RuntimeError("Dedicated simulator already in use: " + name)
                return str(uuid.UUID(item["udid"])).upper(), model, ".".join(map(str, version))
        udid = str(uuid.UUID(sim("create", name, tid, rid))).upper()
        return udid, model, ".".join(map(str, version))
    return None


def logged(command, log, seconds):
    with log.open("w", encoding="utf-8") as stream:
        result = subprocess.run(command, stdout=stream, stderr=subprocess.STDOUT, timeout=seconds)
    text = log.read_text(encoding="utf-8", errors="replace")
    print("\n".join(line[:850] for line in text.splitlines()
                    if any(key in line for key in ("error:", "Executed ", "** TEST", "** BUILD", " failed (")))[-6000:])
    if result.returncode:
        print(text[-1800:])
    return result.returncode, text


def count_tests(text):
    counts = [int(n) for n in re.findall(r"Executed\s+(\d+)\s+tests?", text)]
    cases = re.findall(r"Test Case ['\u2018](.+?)['\u2019]\s+(passed|failed|skipped)\b", text)
    count = max(counts + [len(set(case[0] for case in cases))])
    skipped = any(status == "skipped" for _, status in cases) or bool(re.search(r"\b[1-9]\d*\s+tests? skipped|\b[1-9]\d* skipped", text))
    return count, skipped


def check_device(label, target_device, common):
    udid, model, os_version = target_device
    info = {"model": model, "ios": os_version}
    record(label, "started", **info)
    directory = OUT / label
    directory.mkdir(parents=True, exist_ok=True)
    try:
        sim("bootstatus", udid, "-b", timeout=240)
        command = common + ["-destination", "platform=iOS Simulator,id=" + udid]
        if label == "tablet":
            command += ["-only-testing:IsshoniBandTests/ScreenTests"]
        start = time.time()
        code, log = logged(command + ["test-without-building"], directory / "tests.txt", 900)
        total, skipped = count_tests(log)
        info.update(tests=total, skipped=skipped, exit=code)
        shots = []
        try:
            container = Path(sim("get_app_container", udid, BUNDLE, "data"))
            for name in SCREENS:
                path = container / "Documents" / "Snapshots" / (name + ".png")
                if not (path.is_file() and not path.is_symlink() and path.stat().st_mtime >= start):
                    continue
                dest = directory / "Snapshots"
                dest.mkdir(exist_ok=True)
                shutil.copyfile(str(path), str(dest / path.name))
                shots.append(name)
        except (RuntimeError, OSError, subprocess.TimeoutExpired) as error:
            print("Snapshot extraction failed:", error)
        info["shots"] = shots
        required = 24 if label == "phone" else 2
        status = "failed" if code else ("partial" if skipped or total < required or len(shots) != len(SCREENS) else "passed")
        record(label, status, **info)
    except (OSError, RuntimeError, subprocess.TimeoutExpired) as error:
        print(label, "error:", error)
        record(label, "blocked", **info)
    finally:
        try:
            sim("shutdown", udid)
        except (OSError, RuntimeError, subprocess.TimeoutExpired) as error:
            print("Dedicated simulator shutdown warning:", error)


def main():
    os.chdir(ROOT)
    OUT.mkdir(parents=True, exist_ok=True)
    DERIVED.mkdir(parents=True, exist_ok=True)
    key = DERIVED / "IsshoniSimulatorID.txt"
    if not key.exists():
        key.write_text(uuid.uuid4().hex[:12], encoding="ascii")
    token = key.read_text(encoding="ascii").strip()
    if not re.fullmatch(r"[a-f0-9]{12}", token):
        raise ValueError("Invalid local simulator token")
    subprocess.run(["xcodebuild", "-version"], check=True)
    common = ["xcodebuild", "-project", "IsshoniBand.xcodeproj", "-scheme", "IsshoniBand",
              "-configuration", "Debug", "-derivedDataPath", str(DERIVED), "-parallel-testing-enabled", "NO",
              "-disableAutomaticPackageResolution"]
    inventory = {"devices": {}}
    phone = None
    try:
        inventory = json.loads(sim("list", "--json"))
        phone = target(inventory, "iPhone", token)
    except (OSError, RuntimeError, ValueError, subprocess.TimeoutExpired) as error:
        print("iPhone selection error:", error)
    destination = "platform=iOS Simulator,id=" + phone[0] if phone else "generic/platform=iOS Simulator"
    record("build", "started")
    code, _ = logged(common + ["-destination", destination, "build-for-testing"], OUT / "build.txt", 900)
    record("build", "failed" if code else "passed", exit=code)
    if code:
        return 1
    if phone:
        check_device("phone", phone, common)
    else:
        record("phone", "blocked")
    try:
        tablet = target(inventory, "iPad", token)
        if tablet:
            check_device("tablet", tablet, common)
        else:
            record("tablet", "blocked")
    except (OSError, RuntimeError, ValueError, subprocess.TimeoutExpired) as error:
        print("iPad selection error:", error)
        record("tablet", "blocked")
    return 0 if all(STATE[label]["status"] == "passed" for label in ("phone", "tablet")) else 1


if __name__ == "__main__":
    sys.exit(main())
