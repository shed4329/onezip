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

    private record Part(
            String name, byte[] bytes, boolean before, boolean after, long total, Long crc, int method) {
        Part(String name, byte[] bytes, boolean before, boolean after, long total, Long crc) {
            this(name, bytes, before, after, total, crc, 0);
        }
    }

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
        return volume4(parts, last, true);
    }

    private static byte[] volume4(List<Part> parts, boolean last, boolean withEndArc) {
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
            le(body, p.crc == null ? 0 : p.crc, 4);
            le(body, 0, 4); // time
            body.write(29);
            body.write(0x30 + p.method);
            le(body, name.length, 2);
            le(body, 0x20, 4);
            body.writeBytes(name);
            int flags = 0x8000 | (p.before ? 1 : 0) | (p.after ? 2 : 0);
            out.writeBytes(block4(0x74, flags, body.toByteArray()));
            out.writeBytes(p.bytes);
        }
        if (withEndArc) out.writeBytes(block4(0x7b, last ? 0 : 1, new byte[0]));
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

    private static byte[] volume5(List<Part> parts, int volumeIndex, boolean last) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(RAR5);
        ByteArrayOutputStream mainBody = new ByteArrayOutputStream();
        if (volumeIndex == 0) {
            mainBody.writeBytes(vint(1)); // ARCHIVE_FLAG_VOLUME; first volume omits volume number
        } else {
            mainBody.writeBytes(vint(3)); // ARCHIVE_FLAG_VOLUME | ARCHIVE_FLAG_VOLUME_NUMBER
            mainBody.writeBytes(vint(volumeIndex));
        }
        out.writeBytes(block5(1, 0, mainBody.toByteArray(), -1));
        for (Part p : parts) {
            byte[] name = p.name.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            body.writeBytes(vint(p.crc != null ? 0x04 : 0)); // optional CRC32
            body.writeBytes(vint(p.total));
            body.writeBytes(vint(0x20));
            if (p.crc != null) le(body, p.crc, 4);
            body.writeBytes(vint((long) p.method << 7)); // method, version 0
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
        // RAR5 non-final parts carry the packed CRC of that part; the final part carries full CRC.
        List<List<Part>> parts =
                List.of(
                        List.of(new Part("a.bin", a1, false, true, a1.length, five ? crc(a1) : 0L)),
                        List.of(
                                new Part("a.bin", a2, true, false, a.length, crc(a)),
                                new Part("dir/b.bin", b, false, false, b.length, crc(b)),
                                new Part("c.bin", c1, false, true, c1.length, five ? crc(c1) : 0L)),
                        List.of(new Part("c.bin", c2, true, true, c2.length, five ? crc(c2) : 0L)),
                        List.of(new Part("c.bin", c3, true, false, c.length, crc(c))));
        List<byte[]> result = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++)
            result.add(
                    five
                            ? volume5(parts.get(i), i, i == parts.size() - 1)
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

    @Test
    void rar5FirstPartCrcAndFinalPartWithoutCrcSucceedsAndBadPartCrcFails() throws Exception {
        byte[] a = data(8_000, 41);
        byte[] a1 = Arrays.copyOfRange(a, 0, 4000), a2 = Arrays.copyOfRange(a, 4000, a.length);
        Path dir = Files.createDirectory(temp.resolve("r5-nocrc"));
        Files.write(
                dir.resolve("ok.part1.rar"),
                volume5(List.of(new Part("a.bin", a1, false, true, a1.length, crc(a1))), 0, false));
        Files.write(
                dir.resolve("ok.part2.rar"),
                volume5(List.of(new Part("a.bin", a2, true, false, a.length, null)), 1, true));
        Path out = temp.resolve("r5-nocrc-out");
        new ArchiveEngine().extract(dir.resolve("ok.part1.rar"), out, null, null, null);
        assertArrayEquals(a, Files.readAllBytes(out.resolve("a.bin")));

        Path badDir = Files.createDirectory(temp.resolve("r5-badpartcrc"));
        Files.write(
                badDir.resolve("bad.part1.rar"),
                volume5(
                        List.of(new Part("a.bin", a1, false, true, a1.length, crc(a1) ^ 1L)),
                        0,
                        false));
        Files.write(
                badDir.resolve("bad.part2.rar"),
                volume5(List.of(new Part("a.bin", a2, true, false, a.length, null)), 1, true));
        assertThrows(
                IOException.class,
                () ->
                        new ArchiveEngine()
                                .extract(
                                        badDir.resolve("bad.part1.rar"),
                                        temp.resolve("r5-bad-out"),
                                        null,
                                        null,
                                        null));
    }

    @Test
    void rar5NonSequentialVolumeNumberIsRejected() throws Exception {
        byte[] a = data(1000, 51), b = data(1000, 52);
        Path dir = Files.createDirectory(temp.resolve("r5-skip"));
        Files.write(
                dir.resolve("s.part1.rar"),
                volume5(List.of(new Part("a.bin", a, false, false, a.length, crc(a))), 0, false));
        // Volume 3 misnamed as part2.rar (volumeIndex = 2 instead of 1).
        Files.write(
                dir.resolve("s.part2.rar"),
                volume5(List.of(new Part("b.bin", b, false, false, b.length, crc(b))), 2, true));
        assertThrows(
                IOException.class,
                () -> new ArchiveEngine().list(dir.resolve("s.part1.rar"), null, null));
    }

    @Test
    void rarMismatchedContinuationMethodIsRejected() throws Exception {
        byte[] a = data(4000, 61);
        byte[] a1 = Arrays.copyOfRange(a, 0, 2000), a2 = Arrays.copyOfRange(a, 2000, a.length);
        for (boolean five : new boolean[] {false, true}) {
            Path dir = Files.createDirectory(temp.resolve(five ? "m5" : "m4"));
            byte[] v1 =
                    five
                            ? volume5(
                                    List.of(
                                            new Part(
                                                    "a.bin", a1, false, true, a1.length, crc(a1), 0)),
                                    0,
                                    false)
                            : volume4(
                                    List.of(new Part("a.bin", a1, false, true, a1.length, 0L, 0)),
                                    false);
            byte[] v2 =
                    five
                            ? volume5(
                                    List.of(
                                            new Part("a.bin", a2, true, false, a.length, crc(a), 3)),
                                    1,
                                    true)
                            : volume4(
                                    List.of(new Part("a.bin", a2, true, false, a.length, crc(a), 3)),
                                    true);
            Files.write(dir.resolve("m.part1.rar"), v1);
            Files.write(dir.resolve("m.part2.rar"), v2);
            assertThrows(
                    IOException.class,
                    () -> new ArchiveEngine().list(dir.resolve("m.part1.rar"), null, null));
        }
    }

    @Test
    void rar4LastVolumeTruncatedBeforeEndArcFails() throws Exception {
        byte[] a = data(1000, 71), b = data(1000, 72);
        Path dir = Files.createDirectory(temp.resolve("r4-noend"));
        Files.write(
                dir.resolve("s.part1.rar"),
                volume4(List.of(new Part("a.bin", a, false, false, a.length, crc(a))), false, true));
        Files.write(
                dir.resolve("s.part2.rar"),
                volume4(List.of(new Part("b.bin", b, false, false, b.length, crc(b))), true, false));
        assertThrows(
                IOException.class,
                () -> new ArchiveEngine().list(dir.resolve("s.part1.rar"), null, null));
    }

    @Test
    void staleHigherNumberedVolumeRejectsSplitWithoutLeavingSingleFileOrCompletionEvent()
            throws Exception {
        Path root = sourceTree();
        Path output = temp.resolve("retry.zip");
        Path stale = temp.resolve("retry.zip.003");
        Files.write(stale, new byte[] {1, 2, 3});
        List<String> labels = new ArrayList<>();
        assertThrows(
                FileAlreadyExistsException.class,
                () ->
                        new ArchiveEngine()
                                .compress(
                                        List.of(root),
                                        output,
                                        ArchiveEngine.Format.ZIP,
                                        0,
                                        null,
                                        null,
                                        (done, total, label) -> labels.add(label),
                                        1,
                                        "",
                                        260_000));
        assertFalse(Files.exists(output), "Failed split must not leave a single output file");
        assertFalse(Files.exists(temp.resolve("retry.zip.001")));
        assertFalse(labels.contains("完成"));
        // After removing the stale volume, retrying with the same output name succeeds.
        Files.delete(stale);
        Path first =
                new ArchiveEngine()
                        .compress(
                                List.of(root),
                                output,
                                ArchiveEngine.Format.ZIP,
                                0,
                                null,
                                null,
                                (done, total, label) -> labels.add(label),
                                1,
                                "",
                                260_000);
        assertEquals("retry.zip.001", first.getFileName().toString());
        assertTrue(labels.contains("完成"));
    }

    @Test
    void volumeCacheDetectsSameSizeSameTimestampContentReplacement() throws Exception {
        Path dir1 = Files.createDirectory(temp.resolve("v1"));
        Path dir2 = Files.createDirectory(temp.resolve("v2"));
        byte[] content1 = new byte[120_000];
        byte[] content2 = new byte[120_000];
        Arrays.fill(content1, (byte) 'A');
        Arrays.fill(content2, (byte) 'A');
        content2[60_000] = 'Z'; // Change only a middle byte; size stays identical.
        Files.write(dir1.resolve("f.bin"), content1);
        Files.write(dir2.resolve("f.bin"), content2);

        Path setDir = Files.createDirectory(temp.resolve("replace"));
        Path otherDir = Files.createDirectory(temp.resolve("replace-new"));
        Path first1 =
                new ArchiveEngine()
                        .compress(
                                List.of(dir1.resolve("f.bin")),
                                setDir.resolve("s.zip"),
                                ArchiveEngine.Format.ZIP,
                                0,
                                null,
                                null,
                                null,
                                1,
                                "",
                                70_000);
        new ArchiveEngine()
                .compress(
                        List.of(dir2.resolve("f.bin")),
                        otherDir.resolve("s.zip"),
                        ArchiveEngine.Format.ZIP,
                        0,
                        null,
                        null,
                        null,
                        1,
                        "",
                        70_000);

        Path out1 = temp.resolve("rep-out1");
        new ArchiveEngine().extract(first1, out1, null, null, null);
        assertArrayEquals(content1, Files.readAllBytes(out1.resolve("f.bin")));

        // Replace volumes in place, preserving exact size and last-modified timestamp.
        for (String name : List.of("s.zip.001", "s.zip.002")) {
            Path target = setDir.resolve(name);
            var mtime = Files.getLastModifiedTime(target);
            byte[] replacement = Files.readAllBytes(otherDir.resolve(name));
            assertEquals(Files.size(target), replacement.length);
            Files.write(target, replacement);
            Files.setLastModifiedTime(target, mtime);
        }

        Path out2 = temp.resolve("rep-out2");
        new ArchiveEngine().extract(first1, out2, null, null, null);
        assertArrayEquals(content2, Files.readAllBytes(out2.resolve("f.bin")));
    }

    @Test
    void openingVolumeAcrossDigitBoundaryFindsFirstVolume() throws Exception {
        // 10 RAR5 volumes: part1.rar ... part9.rar (width 1), part10.rar (width 2).
        Path dir = Files.createDirectory(temp.resolve("digit-boundary"));
        Map<String, byte[]> expected = new LinkedHashMap<>();
        for (int i = 0; i < 10; i++) {
            String name = "f" + i + ".bin";
            byte[] payload = data(500 + i, 200 + i);
            expected.put(name, payload);
            Files.write(
                    dir.resolve("ten.part" + (i + 1) + ".rar"),
                    volume5(
                            List.of(new Part(name, payload, false, false, payload.length, crc(payload))),
                            i,
                            i == 9));
        }
        Path out = temp.resolve("digit-boundary-out");
        new ArchiveEngine().extract(dir.resolve("ten.part10.rar"), out, null, null, null);
        for (var e : expected.entrySet())
            assertArrayEquals(e.getValue(), Files.readAllBytes(out.resolve(e.getKey())));
    }

    @Test
    void splitLockIsCaseFoldedBoundedLengthAndRecoversFromStaleLockFile() throws Exception {
        Path root = sourceTree();
        // Case variants map to the exact same bounded-length lock file.
        Path lowerLock = VolumeSet.splitLockPath(temp.resolve("set.zip"));
        Path upperLock = VolumeSet.splitLockPath(temp.resolve("SET.zip"));
        assertEquals(lowerLock, upperLock);

        // Long basename (230 ASCII chars) still gets a 51-char lock filename.
        String longBase = "a".repeat(226) + ".zip";
        Path longLock = VolumeSet.splitLockPath(temp.resolve(longBase));
        assertTrue(longLock.getFileName().toString().length() <= 64);

        // A stale lock file left behind after an abnormal process exit (unlocked) does not block
        // retrying with the same output name.
        Path output = temp.resolve("recover.zip");
        Path staleLock = VolumeSet.splitLockPath(output);
        Files.createFile(staleLock);
        Path first =
                new ArchiveEngine()
                        .compress(
                                List.of(root),
                                output,
                                ArchiveEngine.Format.ZIP,
                                0,
                                null,
                                null,
                                null,
                                1,
                                "",
                                200_000);
        assertEquals("recover.zip.001", first.getFileName().toString());
        assertTrue(Files.isRegularFile(first));

        // Compound TAR volume names still report their underlying compound format.
        assertEquals(ArchiveEngine.Format.TAR_GZIP, ArchiveEngine.readableFormat("backup.tar.gz.001"));
    }

    @Test
    void splitCancellingAfterFirstVolumePublishedRollsBackAllVolumesAndKeepsSource()
            throws Exception {
        Path source = temp.resolve("source.zip");
        Files.write(source, data(250_000, 99));
        Path volumeBase = temp.resolve("cancel.zip");
        Path first = temp.resolve("cancel.zip.001");
        assertThrows(
                IOException.class,
                () -> VolumeSet.split(source, volumeBase, 100_000, () -> Files.exists(first)));
        assertFalse(Files.exists(first), "Published .001 must be rolled back on cancellation");
        assertFalse(Files.exists(temp.resolve("cancel.zip.002")));
        assertTrue(Files.exists(source), "Source archive must remain intact on cancellation");
    }
}
