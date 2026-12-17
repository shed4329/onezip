package cn.shed4329.onezip.engine;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VolumeSetTest {
    @TempDir Path temp;

    private static byte[] data(int size, long seed) {
        byte[] bytes = new byte[size];
        new Random(seed).nextBytes(bytes);
        return bytes;
    }

    // ---------- raw numbered volumes ----------

    private Path sourceTree() throws IOException {
        Path root = Files.createDirectory(temp.resolve("tree"));
        Files.write(root.resolve("a.bin"), data(300_000, 1));
        Files.write(root.resolve("b.bin"), data(200_000, 2));
        return root;
    }

    @Test
    void splitSevenZipAndReadItBackFromAnyVolume() throws Exception {
        Path root = sourceTree();
        Path first =
                new ArchiveEngine()
                        .compress(
                                List.of(root),
                                temp.resolve("data.7z"),
                                ArchiveEngine.Format.SEVEN_Z,
                                0,
                                null,
                                null,
                                null,
                                1,
                                "",
                                150_000);
        assertEquals("data.7z.001", first.getFileName().toString());
        assertFalse(Files.exists(temp.resolve("data.7z")));
        assertTrue(Files.exists(temp.resolve("data.7z.004")));
        for (String start : List.of("data.7z.001", "data.7z.003")) {
            Path out = temp.resolve("out-" + start);
            new ArchiveEngine().extract(temp.resolve(start), out, null, null, null);
            assertArrayEquals(
                    Files.readAllBytes(root.resolve("a.bin")),
                    Files.readAllBytes(out.resolve("tree/a.bin")));
            assertArrayEquals(
                    Files.readAllBytes(root.resolve("b.bin")),
                    Files.readAllBytes(out.resolve("tree/b.bin")));
        }
        assertEquals(2, new ArchiveEngine().list(temp.resolve("data.7z.002"), null, null).size() - 1);
    }

    @Test
    void splitZipWithEncryptionAndMissingVolumeIsRejected() throws Exception {
        Path root = sourceTree();
        new ArchiveEngine()
                .compress(
                        List.of(root),
                        temp.resolve("data.zip"),
                        ArchiveEngine.Format.ZIP,
                        0,
                        "pw".toCharArray(),
                        null,
                        null,
                        1,
                        "",
                        200_000);
        Path out = temp.resolve("out");
        new ArchiveEngine().extract(temp.resolve("data.zip.001"), out, "pw".toCharArray(), null, null);
        assertArrayEquals(
                Files.readAllBytes(root.resolve("b.bin")), Files.readAllBytes(out.resolve("tree/b.bin")));
        Files.delete(temp.resolve("data.zip.002"));
        assertThrows(
                IOException.class,
                () ->
                        new ArchiveEngine()
                                .extract(
                                        temp.resolve("data.zip.001"),
                                        temp.resolve("out2"),
                                        "pw".toCharArray(),
                                        null,
                                        null));
    }

    @Test
    void volumeSizeAndExistingVolumesAreValidated() throws Exception {
        Path root = sourceTree();
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ArchiveEngine()
                                .compress(
                                        List.of(root),
                                        temp.resolve("x.zip"),
                                        ArchiveEngine.Format.ZIP,
                                        5,
                                        null,
                                        null,
                                        null,
                                        1,
                                        "",
                                        100));
        Files.write(temp.resolve("y.zip.001"), new byte[1]);
        assertThrows(
                FileAlreadyExistsException.class,
                () ->
                        new ArchiveEngine()
                                .compress(
                                        List.of(root),
                                        temp.resolve("y.zip"),
                                        ArchiveEngine.Format.ZIP,
                                        5,
                                        null,
                                        null,
                                        null,
                                        1,
                                        "",
                                        100_000));
        assertFalse(Files.exists(temp.resolve("y.zip")));
    }

    @Test
    void readableNamesIncludeVolumes() {
        assertTrue(ArchiveEngine.readableName("a.7z.001"));
        assertTrue(ArchiveEngine.readableName("a.part2.rar"));
        assertTrue(ArchiveEngine.readableName("a.r00"));
        assertFalse(ArchiveEngine.readableName("a.txt.001"));
    }

    // ---------- synthesized RAR volumes (stored files) ----------

    private static void le(ByteArrayOutputStream out, long value, int bytes) {
        for (int i = 0; i < bytes; i++) out.write((int) (value >>> (8 * i)));
    }

    private static byte[] vint(long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (value >= 128) {
            out.write((int) (value & 127) | 128);
            value >>>= 7;
        }
        out.write((int) value);
        return out.toByteArray();
    }

    private static final byte[] RAR4 = {0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x00};
    private static final byte[] RAR5 = {0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x01, 0x00};

    private record Part(String name, byte[] bytes, boolean before, boolean after, long total, long crc) {}

    private static byte[] block4(int type, int flags, byte[] body) {
        ByteArrayOutputStream h = new ByteArrayOutputStream();
        h.write(type);
        le(h, flags, 2);
        le(h, 7 + body.length, 2);
        h.writeBytes(body);
        byte[] header = h.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        le(out, Crc32.of(header) & 0xffff, 2);
        out.writeBytes(header);
        return out.toByteArray();
    }

    private static byte[] volume4(List<Part> parts, boolean last) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(RAR4);
        ByteArrayOutputStream main = new ByteArrayOutputStream();
        le(main, 0, 6);
        out.writeBytes(block4(0x73, 0x0001, main.toByteArray()));
        for (Part p : parts) {
            byte[] name = p.name.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            le(body, p.bytes.length, 4); // PACK_SIZE
            le(body, p.total, 4); // UNP_SIZE
            body.write(2); // host OS
            le(body, p.crc, 4);
            le(body, 0, 4); // time
            body.write(29);
            body.write(0x30); // stored
            le(body, name.length, 2);
            le(body, 0x20, 4);
            body.writeBytes(name);
            int flags = 0x8000 | (p.before ? 1 : 0) | (p.after ? 2 : 0);
            out.writeBytes(block4(0x74, flags, body.toByteArray()));
            out.writeBytes(p.bytes);
        }
        out.writeBytes(block4(0x7b, last ? 0 : 1, new byte[0]));
        return out.toByteArray();
    }

    private static byte[] block5(int type, long flags, byte[] body, long dataSize) {
        ByteArrayOutputStream h = new ByteArrayOutputStream();
        h.writeBytes(vint(type));
        long actual = flags | (dataSize >= 0 ? 2 : 0);
        h.writeBytes(vint(actual));
        if (dataSize >= 0) h.writeBytes(vint(dataSize));
        h.writeBytes(body);
        byte[] header = h.toByteArray();
        byte[] size = vint(header.length);
        Crc32 crc = new Crc32();
        crc.update(size, 0, size.length);
        crc.update(header, 0, header.length);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        le(out, crc.value(), 4);
        out.writeBytes(size);
        out.writeBytes(header);
        return out.toByteArray();
    }

    private static byte[] volume5(List<Part> parts, boolean last) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(RAR5);
        out.writeBytes(block5(1, 0, vint(1), -1));
        for (Part p : parts) {
            byte[] name = p.name.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            body.writeBytes(vint(0x04)); // CRC32 present
            body.writeBytes(vint(p.total));
            body.writeBytes(vint(0x20));
            le(body, p.crc, 4);
            body.writeBytes(vint(0)); // stored, version 0
            body.writeBytes(vint(0)); // Windows
            body.writeBytes(vint(name.length));
            body.writeBytes(name);
            long flags = (p.before ? 8 : 0) | (p.after ? 16 : 0);
            out.writeBytes(block5(2, flags, body.toByteArray(), p.bytes.length));
            out.writeBytes(p.bytes);
        }
        out.writeBytes(block5(5, 0, vint(last ? 0 : 1), -1));
        return out.toByteArray();
    }

    private static long crc(byte[] bytes) {
        return Crc32.of(bytes);
    }

    private List<byte[]> rarVolumes(boolean five, byte[] a, byte[] b, byte[] c) {
        byte[] a1 = Arrays.copyOfRange(a, 0, 6000), a2 = Arrays.copyOfRange(a, 6000, a.length);
        int cut1 = c.length / 3, cut2 = 2 * c.length / 3;
        byte[] c1 = Arrays.copyOfRange(c, 0, cut1),
                c2 = Arrays.copyOfRange(c, cut1, cut2),
                c3 = Arrays.copyOfRange(c, cut2, c.length);
        // Earlier parts carry only their own partial size and no checksum; the last part is exact.
        List<List<Part>> parts =
                List.of(
                        List.of(new Part("a.bin", a1, false, true, a1.length, 0)),
                        List.of(
                                new Part("a.bin", a2, true, false, a.length, crc(a)),
                                new Part("dir/b.bin", b, false, false, b.length, crc(b)),
                                new Part("c.bin", c1, false, true, c1.length, 0)),
                        List.of(new Part("c.bin", c2, true, true, c2.length, 0)),
                        List.of(new Part("c.bin", c3, true, false, c.length, crc(c))));
        List<byte[]> result = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++)
            result.add(
                    five
                            ? volume5(parts.get(i), i == parts.size() - 1)
                            : volume4(parts.get(i), i == parts.size() - 1));
        return result;
    }

    private void verifyRar(Path first, byte[] a, byte[] b, byte[] c) throws Exception {
        Path out = temp.resolve("rar-out-" + System.nanoTime());
        new ArchiveEngine().extract(first, out, null, null, null);
        assertArrayEquals(a, Files.readAllBytes(out.resolve("a.bin")));
        assertArrayEquals(b, Files.readAllBytes(out.resolve("dir/b.bin")));
        assertArrayEquals(c, Files.readAllBytes(out.resolve("c.bin")));
    }

    @Test
    void rarVolumesPartNamingBothFormats() throws Exception {
        byte[] a = data(10_000, 11), b = data(777, 12), c = data(9_000, 13);
        for (boolean five : new boolean[] {false, true}) {
            Path dir = Files.createDirectory(temp.resolve(five ? "r5" : "r4"));
            List<byte[]> volumes = rarVolumes(five, a, b, c);
            for (int i = 0; i < volumes.size(); i++)
                Files.write(dir.resolve("set.part" + (i + 1) + ".rar"), volumes.get(i));
            verifyRar(dir.resolve("set.part1.rar"), a, b, c);
            verifyRar(dir.resolve("set.part3.rar"), a, b, c);
            assertEquals(3, new ArchiveEngine().list(dir.resolve("set.part2.rar"), null, null).size());
        }
    }

    @Test
    void rarVolumesOldNamingAndMissingVolume() throws Exception {
        byte[] a = data(10_000, 21), b = data(100, 22), c = data(5_000, 23);
        Path dir = Files.createDirectory(temp.resolve("old"));
        List<byte[]> volumes = rarVolumes(false, a, b, c);
        Files.write(dir.resolve("set.rar"), volumes.get(0));
        for (int i = 1; i < volumes.size(); i++)
            Files.write(dir.resolve(String.format("set.r%02d", i - 1)), volumes.get(i));
        verifyRar(dir.resolve("set.rar"), a, b, c);
        verifyRar(dir.resolve("set.r01"), a, b, c);
        Files.delete(dir.resolve("set.r02"));
        assertThrows(
                IOException.class,
                () -> new ArchiveEngine().extract(dir.resolve("set.rar"), temp.resolve("o3"), null, null, null));
    }

    @Test
    void truncatedRarVolumeSetFails() throws Exception {
        byte[] a = data(10_000, 31), b = data(100, 32), c = data(5_000, 33);
        for (boolean five : new boolean[] {false, true}) {
            Path dir = Files.createDirectory(temp.resolve(five ? "t5" : "t4"));
            List<byte[]> volumes = rarVolumes(five, a, b, c);
            for (int i = 0; i < 3; i++) Files.write(dir.resolve("s.part" + (i + 1) + ".rar"), volumes.get(i));
            assertThrows(
                    IOException.class,
                    () ->
                            new ArchiveEngine()
                                    .list(dir.resolve("s.part1.rar"), null, null));
        }
    }
}
