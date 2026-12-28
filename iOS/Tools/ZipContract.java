import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.*;

// JVM side of the two-way container check. Same Java streams and flags used by SongArchive.
public class ZipContract {
    private static byte[] body(int n) {
        byte[] data = new byte[n];
        for (int i = 0; i < n; i++) data[i] = (byte) (i * 13);
        return data;
    }
    public static void main(String[] args) throws Exception {
        if ("write".equals(args[0])) {
            try (ZipOutputStream file = new ZipOutputStream(new FileOutputStream(args[1]))) {
                file.putNextEntry(new ZipEntry("isshoni.json"));
                String json = "{\"format\":1,\"song\":{\"name\":\"合奏\",\"anchorUs\":0,\"bpm\":118,"
                    + "\"beatsPerBar\":4,\"audioVolume\":100,\"countInBars\":1,\"bookmarks\":[],"
                    + "\"autoBpmCenti\":11825,\"clickEnabled\":true,\"countOnly\":false,\"countInBeats\":4},"
                    + "\"tracks\":[{\"name\":\"clip.bin\",\"bytes\":200123}],\"chosen\":0,\"loop\":[]}";
                file.write(json.getBytes(StandardCharsets.UTF_8));
                file.closeEntry();
                file.setLevel(0);
                file.putNextEntry(new ZipEntry("media/0"));
                file.write(body(200123));
                file.closeEntry();
            }
        } else {
            try (ZipInputStream zip = new ZipInputStream(new FileInputStream(args[1]))) {
                if (!"isshoni.json".equals(zip.getNextEntry().getName())) throw new IOException("index");
                if (!new String(zip.readAllBytes(), StandardCharsets.UTF_8).contains("合奏")) throw new IOException("title");
                if (!"media/0".equals(zip.getNextEntry().getName())) throw new IOException("media entry");
                if (!java.util.Arrays.equals(zip.readAllBytes(), body(200123))) throw new IOException("bytes");
                if (zip.getNextEntry() != null) throw new IOException("trailing entry");
            }
            System.out.println("Swift -> java.util.zip verified");
        }
    }
}
