import com.isshoniband.v2.net.*;
import com.isshoniband.v2.sync.*;
import com.isshoniband.v2.transfer.Offer;
import com.isshoniband.v2.prefs.SongPackage;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import kotlinx.serialization.json.Json;

// Run with a local Android debug unit-test classpath. The frames contain
// invented names, timings and checksums only. No app data is ever read.
public final class AndroidContract {
    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("Android contract mismatch");
    }
    private static Msg decode(String value) {
        return Json.Default.decodeFromString(Msg.Companion.serializer(), value);
    }
    private static String encode(Msg msg) throws Exception {
        // Use Android's real wire writer, including its own serialization defaults.
        var bytes = new ByteArrayOutputStream();
        Socket memory = new Socket() {
            @Override public void setTcpNoDelay(boolean enabled) {}
            @Override public InputStream getInputStream() { return InputStream.nullInputStream(); }
            @Override public OutputStream getOutputStream() { return bytes; }
        };
        var link = new JsonLineLink(memory, 0);
        require(link.write(msg));
        return bytes.toString(StandardCharsets.UTF_8).strip();
    }

    private static void generate(Path root) throws Exception {
        var hello = ProtocolKt.handshake("join", "client", "鼓手", "");
        var accept = ProtocolKt.joinResponse(hello, "合奏", "test-member");
        require(ProtocolKt.handshakeError(accept) == null);
        var data = new ArrayList<String>();
        data.add(encode(hello));
        data.add(encode(accept));
        data.add(encode(decode("""
            {"type":"members","songId":"song","members":[{"id":"host","name":"吉他","ready":true},{"id":"member","name":"鼓"}]}
            """)));
        data.add(encode(decode("""
            {"type":"bookmarks","bookmarks":{"songId":"song","revision":3,"items":[{"id":"a","positionMs":1200,"name":"开始"},{"id":"b","positionMs":5000,"bar":3,"beat":2}]}}
            """)));
        var share = decode("""
            {"type":"song.offer","from":"host","reason":"song","ver":12,"appVersion":"3.5.3","songId":"song",
            "share":{"owner":"host","author":"乐手","address":"","port":12000,"token":"11111111-2222-3333-4444-555555555555","song":true,
            "data":{"format":1,"song":{"name":"合奏","beatsPerBar":3,"countInBeats":4},"chosen":0,
            "tracks":[{"name":"测试.wav","bytes":18000,"point":{"fileUs":120000,"bar":1,"beat":3,"savedBeatsPerBar":3},
            "sha256":"0000000000000000000000000000000000000000000000000000000000000000"}]}}}
            """);
        require(share.getShare().validated$app_debug()!=null);
        data.add(encode(share));
        var timing = new ArrayList<String>();
        for (int bpm : new int[]{3000, 6105, 10000, 12345, 17700, 32500}) {
            for (int meter : new int[]{1, 3, 4, 7, 12}) {
                var grid = decode("{\"type\":\"plan\",\"plan\":{\"grid\":{\"bpm\":"+
                    Math.round(bpm / 100.0)+",\"autoBpmCenti\":"+bpm+",\"beatsPerBar\":"+meter+
                    ",\"countInBeats\":5}}}").getPlan().getGrid();
                for (long point : new long[]{0, 1, 1234567, (long)Math.floor(grid.beatTimeUs(9)), 23765432}) {
                    var made = PlanMath.INSTANCE.startAt(point,grid,null,7000000,6,false);
                    var value = Json.Default.encodeToString(RoomPlan.Companion.serializer(), made);
                    var wrapper = decode("{\"type\":\"plan\",\"plan\":"+value+"}");
                    String s = encode(wrapper);
                    var parsed = decode(s).getPlan();
                    require(parsed.equals(made));
                    timing.add("[" + bpm + "," + meter + "," + point + "," + parsed.getPositionUs() + "," + parsed.getTargetUs() + "]");
                }
            }
        }
        Files.createDirectories(root);
        String fixture = "{\n  \"messages\": [\n    " + String.join(",\n    ", data) +
                "\n  ],\n  \"timing\": [\n    " + String.join(",\n    ", timing) + "\n  ]\n}\n";
        Files.writeString(root.resolve("AndroidFixtures.json"), fixture, StandardCharsets.UTF_8);
    }

    private static Msg fromWire(String line) throws Exception {
        var stream = new ByteArrayInputStream((line + "\n").getBytes(StandardCharsets.UTF_8));
        Socket memory = new Socket() {
            @Override public void setTcpNoDelay(boolean enabled) {}
            @Override public InputStream getInputStream() { return stream; }
            @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
        };
        var message = new JsonLineLink(memory, 0).read();
        require(message != null);
        return message;
    }
    private static void check(Path root) throws Exception {
        var messages = Files.readAllLines(root.resolve("swift.frames"));
        require(messages.size()==7);
        Msg ios = fromWire(messages.get(0));
        String version = ProtocolKt.handshake("join","client","i","").getAppVersion();
        boolean compatible = ProtocolKt.compatible(ios.getVer(),ios.getAppVersion());
        if (version.equals("3.5.0")) {
            require(!compatible);
            require(ProtocolKt.joinResponse(ios, "合奏","member").getType().equals("rejected"));
            System.out.println("Legacy Android "+version+" declined protocol 12");
            return;
        }
        require(compatible && ios.getType().equals("join"));
        require(ProtocolKt.joinResponse(ios, "合奏","member").getType().equals("accepted"));
        Msg accepted = fromWire(messages.get(1));
        require(ProtocolKt.handshakeError(accepted)==null && accepted.getRoomId().equals("ios-room"));
        var list = fromWire(messages.get(2)).getMembers();
        require(list.size()==2 && list.get(0).getReady());
        var book = fromWire(messages.get(3)).getBookmarks();
        require(book.getItems().size()==2 && book.getItems().get(1).getBeat()==2);
        var share = fromWire(messages.get(4)).getShare();
        require(share.validated$app_debug()!=null);
        require(share.getData().checked().getTracks().get(0).getPoint().getBeat()==3);
        var request = share.request$app_debug(0);
        require(request.equals(Files.readString(root.resolve("swift.request")).strip()));
        var info = fromWire(messages.get(5));
        require(info.getOutputLeadMs()==900 && info.getLocated() && info.getReady() && info.getEndUs()==50000000L);
        var song = fromWire(messages.get(6)).getPlan();
        require(song.getGrid().getCountInBeats()==4 && song.getState()==PlanState.PLAYING);
        var f = new DataInputStream(Files.newInputStream(root.resolve("swift.offer")));
        require(f.readInt()==0x49424631);
        int len = f.readInt();
        require(len>0 && len<=65536);
        var offer = Json.Default.decodeFromString(Offer.Companion.serializer(),
                new String(f.readNBytes(len), StandardCharsets.UTF_8)).checked("isshoni-ios");
        require(offer.getFiles().size()==2 && offer.getBytes()==70000 && f.read()==-1);
        var pkg = Json.Default.decodeFromString(SongPackage.Companion.serializer(),
                Files.readString(root.resolve("swift.package"))).checked();
        require(share.getData().equals(pkg));
        int checked = 0;
        for (String line : Files.readAllLines(root.resolve("swift.timing"))) {
            var split = line.split("\t",2);
            long point = Long.parseLong(split[0]);
            var plan = fromWire(split[1]).getPlan();
            require(PlanMath.INSTANCE.startAt(point,plan.getGrid(),null,7000000,6,false).equals(plan));
            checked++;
        }
        require(checked==150);
        System.out.println("Android "+version+" accepted Swift handshakes, snapshots, file manifests and "+checked+" playback plans");
    }

    public static void main(String[] args) throws Exception {
        var root = Path.of(args[1]);
        if ("generate".equals(args[0])) generate(root); else check(root);
    }
}
