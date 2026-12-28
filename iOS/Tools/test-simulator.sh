#!/bin/bash
# Local simulator build only. No archives, distribution signing or uploads.
set -euo pipefail
cd "$(dirname "$0")/.."
exec python3 -B Tools/Simulator.py
