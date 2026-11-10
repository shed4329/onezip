package cn.shed4329.onezip.engine;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.*;

class ArchiveEntryExportTest {
    @TempDir Path temp;
    private static final Charset UTF8 = StandardCharsets.UTF_8;
    private final ArchiveEngine engine = new ArchiveEngine();

    @Test
    void folderOnlySevenZChecksumIsVerifiedEvenWhenOpeningFirstFile() throws Exception {
        byte[] payload = {1, 2, 3, 4, 5, 6};
        BinaryWriter header = new BinaryWriter();
        header.append(new byte[] {1, 4, 6, 0, 1, 9}); // Header, PackInfo
        header.uint64(payload.length);
        header.append(new byte[] {0, 7, 11, 1, 0, 1, 1, 0, 12}); // One Copy coder
        header.uint64(payload.length);
        header.append(new byte[] {10, 1});
        header.le(Crc32.of(payload), 4); // Only the shared folder has a checksum.
        header.append(new byte[] {0, 8, 13, 2, 9, 3, 0, 0, 5, 2, 17});
        byte[] names = "\0first.txt\0second.txt\0".getBytes(StandardCharsets.UTF_16LE);
        // Names property starts with one external-data byte, not a UTF-16 character.
        header.uint64(names.length - 1);
        header.append(Arrays.copyOfRange(names, 1, names.length));
        header.append(new byte[] {0, 0});
        byte[] metadata = header.toByteArray();
        BinaryWriter start = new BinaryWriter();
        start.le(payload.length, 8);
        start.le(metadata.length, 8);
        start.le(Crc32.of(metadata), 4);
        BinaryWriter archiveBytes = new BinaryWriter();
        archiveBytes.append(new byte[] {0x37, 0x7a, (byte) 0xbc, (byte) 0xaf, 0x27, 0x1c, 0, 4});
        archiveBytes.le(Crc32.of(start.toByteArray()), 4);
        archiveBytes.append(start.toByteArray());
        archiveBytes.append(payload);
        archiveBytes.append(metadata);
        Path archive = Files.write(temp.resolve("folder-only.7z"), archiveBytes.toByteArray());
        try (var oracle =
                org.apache.commons.compress.archivers.sevenz.SevenZFile.builder()
                        .setPath(archive)
                        .get()) {
            assertEquals("first.txt", oracle.getNextEntry().getName());
            byte[] first = new byte[3];
            assertEquals(3, oracle.read(first));
            assertArrayEquals(new byte[] {1, 2, 3}, first);
            assertEquals("second.txt", oracle.getNextEntry().getName());
            assertEquals(3, oracle.read(first));
            assertArrayEquals(new byte[] {4, 5, 6}, first);
        }
        Path opened =
                ArchiveEntryExport.export(
                        archive,
                        item("first.txt", 3),
                        temp.resolve("good-folder"),
                        UTF8,
                        null,
                        null,
                        3);
        assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(opened));
        byte[] corrupt = Files.readAllBytes(archive);
        corrupt[32 + payload.length - 1] ^= 1;
        Files.write(archive, corrupt);
        assertThrows(
                IOException.class,
                () ->
                        ArchiveEntryExport.export(
                                archive,
                                item("first.txt", 3),
                                temp.resolve("bad-folder"),
                                UTF8,
                                null,
                                null,
                                3));
        assertFalse(Files.exists(temp.resolve("bad-folder")));
    }

    private Path zip(String name, byte[] data) throws Exception {
        Path archive = temp.resolve("sample.zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(archive))) {
            out.putNextEntry(new ZipEntry("other/ignored.txt"));
            out.write(new byte[1024 * 1024]);
            out.closeEntry();
            out.putNextEntry(new ZipEntry(name));
            out.write(data);
            out.closeEntry();
        }
        return archive;
    }

    private ArchiveEngine.ArchiveItem item(String name, long size) {
        return new ArchiveEngine.ArchiveItem(name, false, size);
    }

    @Test
    void exportsOnlySelectedUnicodeBasenameAndPreservesSource() throws Exception {
        byte[] contents = "文字及圖像".getBytes(UTF8);
        Path archive = zip("nested/資料.txt", contents);
        byte[] original = Files.readAllBytes(archive);
        Path output =
                ArchiveEntryExport.export(
                        archive,
                        item("nested/資料.txt", contents.length),
                        temp.resolve("open"),
                        UTF8,
                        null,
                        null,
                        contents.length);
        assertEquals("資料.txt", output.getFileName().toString());
        assertArrayEquals(contents, Files.readAllBytes(output));
        assertArrayEquals(original, Files.readAllBytes(archive));
        try (var paths = Files.list(output.getParent())) {
            assertEquals(List.of(output), paths.toList());
        }
        assertFalse(Files.exists(temp.resolve("open/other")));
    }

    @Test
    void validatesSelectionAndDoesNotOverwriteExistingDirectory() throws Exception {
        Path archive = zip("file.txt", new byte[3]);
        Path existing = Files.createDirectory(temp.resolve("existing"));
        Path keep = Files.writeString(existing.resolve("file.txt"), "keep");
        assertThrows(
                FileAlreadyExistsException.class,
                () ->
                        ArchiveEntryExport.export(
                                archive, item("file.txt", 3), existing, UTF8, null, null));
        assertEquals("keep", Files.readString(keep));
        for (var invalid :
                List.of(
                        item("missing.txt", 3),
                        item("file.txt", 2),
                        new ArchiveEngine.ArchiveItem("file.txt", true, 3))) {
            assertThrows(
                    IOException.class,
                    () ->
                            ArchiveEntryExport.export(
                                    archive, invalid, temp.resolve("invalid"), UTF8, null, null));
            assertFalse(Files.exists(temp.resolve("invalid")));
        }
        assertThrows(
                IOException.class,
                () ->
                        ArchiveEntryExport.export(
                                archive,
                                item("file.txt", 3),
                                temp.resolve("limited"),
                                UTF8,
                                null,
                                null,
                                2));
        assertFalse(Files.exists(temp.resolve("limited")));
    }

    @Test
    void unsafeNamesAreRejectedBeforeWriting() throws Exception {
        for (String name :
                List.of(
                        "../escape.txt",
                        "/absolute.txt",
                        "C:/file.txt",
                        "folder/../file.txt",
                        "file:stream",
                        "folder\\..\\file.txt")) {
            Path archive = zip(name, new byte[1]);
            assertThrows(
                    IOException.class,
                    () ->
                            ArchiveEntryExport.export(
                                    archive,
                                    item(name, 1),
                                    temp.resolve("unsafe"),
                                    UTF8,
                                    null,
                                    null));
            assertFalse(Files.exists(temp.resolve("unsafe")));
        }
    }

    @Test
    void cancellationAfterCreatingOutputRollsBackOnlyItsOwnFiles() throws Exception {
        Path archive = zip("file.txt", new byte[200000]);
        Path destination = temp.resolve("cancelled");
        var observed = new AtomicBoolean();
        assertThrows(
                InterruptedIOException.class,
                () ->
                        ArchiveEntryExport.export(
                                archive,
                                item("file.txt", 200000),
                                destination,
                                UTF8,
                                null,
                                () -> {
                                    if (Files.exists(destination.resolve("file.txt"))) {
                                        observed.set(true);
                                        return true;
                                    }
                                    return false;
                                }));
        assertTrue(observed.get());
        assertFalse(Files.exists(destination));
        assertTrue(Files.exists(archive));
    }

    @Test
    void encryptedZipRequiresCorrectPassword() throws Exception {
        Path input = Files.writeString(temp.resolve("secret.txt"), "secret text");
        Path archive = temp.resolve("encrypted.zip");
        engine.compress(
                List.of(input),
                archive,
                ArchiveEngine.Format.ZIP,
                1,
                "correct".toCharArray(),
                null,
                null,
                1);
        var selected = item("secret.txt", Files.size(input));
        assertThrows(
                IOException.class,
                () ->
                        ArchiveEntryExport.export(
                                archive,
                                selected,
                                temp.resolve("wrong"),
                                UTF8,
                                "wrong".toCharArray(),
                                null));
        assertFalse(Files.exists(temp.resolve("wrong")));
        Path opened =
                ArchiveEntryExport.export(
                        archive,
                        selected,
                        temp.resolve("correct"),
                        UTF8,
                        "correct".toCharArray(),
                        null);
        assertEquals("secret text", Files.readString(opened));
    }

    @Test
    void solidSevenZCanOpenLaterFileWithoutWritingEarlierFiles() throws Exception {
        Path first =
                Files.writeString(temp.resolve("first.txt"), "shared dictionary ".repeat(1000));
        Path second =
                Files.writeString(
                        temp.resolve("second.txt"), "shared dictionary second ".repeat(1000));
        Path archive = temp.resolve("solid.7z");
        engine.compress(
                List.of(first, second),
                archive,
                ArchiveEngine.Format.SEVEN_Z,
                1,
                null,
                null,
                null,
                1);
        Path opened =
                ArchiveEntryExport.export(
                        archive,
                        item("second.txt", Files.size(second)),
                        temp.resolve("solid-open"),
                        UTF8,
                        null,
                        null);
        assertEquals(-1, Files.mismatch(second, opened));
        assertFalse(Files.exists(opened.getParent().resolve("first.txt")));
    }

    @Test
    void framedSpoolIsBoundedWithoutChangingRegularExtraction() throws Exception {
        Path archive = temp.resolve("oversized.gz");
        try (var out = new GZIPOutputStream(Files.newOutputStream(archive))) {
            out.write(new byte[4096]);
        }
        assertThrows(
                IOException.class,
                () ->
                        new FramedArchiveReader(
                                archive, false, ArchiveEngine.Format.GZIP, null, 100));
        // The regular extraction reader remains unlimited and accepts the same valid stream.
        assertEquals(4096, engine.list(archive, null, null).getFirst().size());
    }

    @Test
    void legacyZipNamesUseTheSelectedCharset() throws Exception {
        Path archive = temp.resolve("legacy.zip");
        Charset charset = Charset.forName("GB18030");
        try (var out = new ZipOutputStream(Files.newOutputStream(archive), charset)) {
            out.putNextEntry(new ZipEntry("资料.txt"));
            out.write(42);
            out.closeEntry();
        }
        Path opened =
                ArchiveEntryExport.export(
                        archive, item("资料.txt", 1), temp.resolve("legacy"), charset, null, null);
        assertArrayEquals(new byte[] {42}, Files.readAllBytes(opened));
    }

    @Test
    void ambiguousDuplicatesAndCorruptPayloadNeverReachTheViewer() throws Exception {
        Path duplicate = temp.resolve("duplicates.zip");
        try (var out =
                new org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream(duplicate)) {
            for (int i = 0; i < 2; i++) {
                out.putArchiveEntry(
                        new org.apache.commons.compress.archivers.zip.ZipArchiveEntry("same.txt"));
                out.write(i);
                out.closeArchiveEntry();
            }
        }
        assertThrows(
                IOException.class,
                () ->
                        ArchiveEntryExport.export(
                                duplicate,
                                item("same.txt", 1),
                                temp.resolve("duplicate-open"),
                                UTF8,
                                null,
                                null));
        assertFalse(Files.exists(temp.resolve("duplicate-open")));

        Path corrupt = temp.resolve("corrupt.zip");
        byte[] data = {1, 2, 3};
        var crc = new CRC32();
        crc.update(data);
        try (var out = new ZipOutputStream(Files.newOutputStream(corrupt))) {
            var entry = new ZipEntry("file.txt");
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(data.length);
            entry.setCrc(crc.getValue());
            out.putNextEntry(entry);
            out.write(data);
            out.closeEntry();
        }
        byte[] bytes = Files.readAllBytes(corrupt);
        int nameLength = (bytes[26] & 255) | (bytes[27] & 255) << 8;
        int extraLength = (bytes[28] & 255) | (bytes[29] & 255) << 8;
        bytes[30 + nameLength + extraLength] ^= 1;
        Files.write(corrupt, bytes);
        assertThrows(
                IOException.class,
                () ->
                        ArchiveEntryExport.export(
                                corrupt,
                                item("file.txt", 3),
                                temp.resolve("corrupt-open"),
                                UTF8,
                                null,
                                null));
        assertFalse(Files.exists(temp.resolve("corrupt-open")));
    }
}
