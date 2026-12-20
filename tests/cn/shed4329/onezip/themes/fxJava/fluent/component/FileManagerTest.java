package cn.shed4329.onezip.themes.fxJava.fluent.component;

import static org.junit.jupiter.api.Assertions.*;

import cn.shed4329.onezip.engine.ArchiveEngine;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileManagerTest {
    @TempDir Path temp;
    @Test void foldersOpenInsideButFilesAreSelectedWithoutShellConcatenation() {
        Path explorer = Path.of("explorer.exe");
        Path folder = Path.of("test data", "資料 1");
        Path file = folder.resolve("file, one.txt");
        assertEquals(List.of("explorer.exe", folder.toString()),
                FileManager.explorerArguments(explorer, folder, true));
        assertEquals(List.of("explorer.exe", "/select,", file.toString()),
                FileManager.explorerArguments(explorer, file, false));
    }

    @Test void quickOpenAcceptsDocumentsButDoesNotLaunchExecutableNames() {
        for (String name : List.of("notes.TXT", "image.JpG", "folder/readme.md", "image.webp", "doc.pdf", "sheet.xlsx", "a.zip", "song.mp3"))
            assertTrue(ArchiveDocumentOpener.supported(name));
        for (String name : List.of("photo.jpg.exe", "run.bat", "run.bat. ", "launch.lnk", "script.ps1", "payload.py", "app.pyw", "mod.pyc", "noext", "dir/.hidden", "x."))
            assertFalse(ArchiveDocumentOpener.supported(name));
    }

    @Test void dragBatchFailureCleansUpPreviouslyExportedFilesAndRoot() throws Exception {
        Path src = Files.createDirectory(temp.resolve("src"));
        Files.writeString(src.resolve("a.txt"), "good-content-aaaa");
        Files.writeString(src.resolve("b.txt"), "bad-content-bbbbb");
        Path zip = temp.resolve("sample.zip");
        new ArchiveEngine()
                .compress(List.of(src), zip, ArchiveEngine.Format.ZIP, 0, null, null, null, 1);
        // Corrupt a payload byte of b.txt in the stored ZIP so its CRC fails during export.
        byte[] bytes = Files.readAllBytes(zip);
        byte[] marker = "bad-content-bbbbb".getBytes(StandardCharsets.UTF_8);
        int pos = -1;
        for (int i = 0; i <= bytes.length - marker.length; i++) {
            boolean match = true;
            for (int j = 0; j < marker.length; j++)
                if (bytes[i + j] != marker[j]) {
                    match = false;
                    break;
                }
            if (match) {
                pos = i;
                break;
            }
        }
        assertTrue(pos >= 0);
        bytes[pos] ^= 0x55;
        Files.write(zip, bytes);

        List<ArchiveEngine.ArchiveItem> items =
                new ArchiveEngine()
                        .list(zip, null, null).stream().filter(i -> !i.directory()).toList();
        assertEquals(2, items.size());
        Path dragRoot = Files.createTempDirectory(temp, "drag-root-");
        assertThrows(
                IOException.class,
                () ->
                        ZipEntryPreview.exportBatch(
                                zip,
                                items,
                                dragRoot,
                                StandardCharsets.UTF_8,
                                new char[0],
                                null,
                                64L * 1024 * 1024));
        assertFalse(Files.exists(dragRoot), "Temporary drag root must be removed on batch failure");
    }

    private static boolean waitUntilInvalid(
            ZipEntryPreview.PreparedDrag prepared, Path archive, List<String> names)
            throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            if (!prepared.matches(archive, names)) return true;
            Thread.sleep(20);
        }
        return !prepared.matches(archive, names);
    }

    @Test void preparedDragInvalidatesWhenArchiveIsReplacedWithSameSizeEntry() throws Exception {
        Path src1 = Files.createDirectory(temp.resolve("dsrc1"));
        Path src2 = Files.createDirectory(temp.resolve("dsrc2"));
        Files.writeString(src1.resolve("same.txt"), "version-one-1111");
        Files.writeString(src2.resolve("same.txt"), "version-two-2222");
        Path zip = temp.resolve("live.zip");
        Path replacement = temp.resolve("replacement.zip");
        new ArchiveEngine()
                .compress(List.of(src1.resolve("same.txt")), zip, ArchiveEngine.Format.ZIP, 0, null, null, null, 1);
        new ArchiveEngine()
                .compress(List.of(src2.resolve("same.txt")), replacement, ArchiveEngine.Format.ZIP, 0, null, null, null, 1);

        List<ArchiveEngine.ArchiveItem> items = new ArchiveEngine().list(zip, null, null);
        List<String> names = items.stream().map(ArchiveEngine.ArchiveItem::name).toList();
        Path root = Files.createTempDirectory(temp, "drag-live-");
        var prepared =
                ZipEntryPreview.PreparedDrag.prepare(
                        zip, items, root, StandardCharsets.UTF_8, new char[0], null, 64L * 1024 * 1024);
        assertTrue(prepared.matches(zip, names));

        // Replace live.zip with same-size archive and preserved timestamp.
        var mtime = Files.getLastModifiedTime(zip);
        byte[] nextBytes = Files.readAllBytes(replacement);
        assertEquals(Files.size(zip), nextBytes.length);
        Files.write(zip, nextBytes);
        Files.setLastModifiedTime(zip, mtime);
        assertTrue(waitUntilInvalid(prepared, zip, names));

        prepared.deleteQuietly();
        assertFalse(Files.exists(root));
    }

    @Test void preparedDragInvalidatesWhenContinuationVolumeChanges() throws Exception {
        Path src = Files.createDirectory(temp.resolve("vsrc"));
        byte[] payload = new byte[160_000];
        java.util.Arrays.fill(payload, (byte) 'X');
        Files.write(src.resolve("f.bin"), payload);
        Path dir = Files.createDirectory(temp.resolve("vtar"));
        Path first =
                new ArchiveEngine()
                        .compress(
                                List.of(src.resolve("f.bin")),
                                dir.resolve("s.tar"),
                                ArchiveEngine.Format.TAR,
                                0,
                                null,
                                null,
                                null,
                                1,
                                "",
                                80_000);
        assertEquals("s.tar.001", first.getFileName().toString());
        Path second = dir.resolve("s.tar.002");
        assertTrue(Files.isRegularFile(second));

        List<ArchiveEngine.ArchiveItem> items = new ArchiveEngine().list(first, null, null);
        List<String> names = items.stream().map(ArchiveEngine.ArchiveItem::name).toList();
        Path root = Files.createTempDirectory(temp, "drag-vol-");
        var prepared =
                ZipEntryPreview.PreparedDrag.prepare(
                        first, items, root, StandardCharsets.UTF_8, new char[0], null, 64L * 1024 * 1024);
        assertTrue(prepared.matches(first, names));

        // Leave .001 untouched; mutate only a payload byte in .002 with preserved size and mtime.
        var mtime = Files.getLastModifiedTime(second);
        byte[] part2 = Files.readAllBytes(second);
        part2[100] = 'Y';
        Files.write(second, part2);
        Files.setLastModifiedTime(second, mtime);
        assertTrue(waitUntilInvalid(prepared, first, names));

        prepared.deleteIfUndelivered();
        assertFalse(Files.exists(root));
    }

    @Test void preparedDragInvalidatesWhenLargeTarChangesAtUnsampledOffset() throws Exception {
        Path src = Files.createDirectory(temp.resolve("lsrc"));
        byte[] payload = new byte[40 * 1024 * 1024];
        Files.write(src.resolve("big.bin"), payload);
        Path tar = temp.resolve("large.tar");
        new ArchiveEngine()
                .compress(List.of(src.resolve("big.bin")), tar, ArchiveEngine.Format.TAR, 0, null, null, null, 1);

        List<ArchiveEngine.ArchiveItem> items = new ArchiveEngine().list(tar, null, null);
        List<String> names = items.stream().map(ArchiveEngine.ArchiveItem::name).toList();
        Path root = Files.createTempDirectory(temp, "drag-large-");
        var prepared =
                ZipEntryPreview.PreparedDrag.prepare(
                        tar, items, root, StandardCharsets.UTF_8, new char[0], null, 64L * 1024 * 1024);
        assertTrue(prepared.matches(tar, names));

        // Mutate one byte at ~1 MiB while preserving size and mtime; WatchService invalidates
        // without scanning the 40 MiB archive on the FX thread.
        var mtime = Files.getLastModifiedTime(tar);
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(tar.toFile(), "rw")) {
            raf.seek(1024 * 1024 + 512);
            raf.write(0x42);
        }
        Files.setLastModifiedTime(tar, mtime);
        assertTrue(waitUntilInvalid(prepared, tar, names));

        // Undelivered batch is cleaned up; a delivered batch is kept for the external drop target.
        prepared.deleteIfUndelivered();
        assertFalse(Files.exists(root));

        Path root2 = Files.createTempDirectory(temp, "drag-delivered-");
        var delivered =
                ZipEntryPreview.PreparedDrag.prepare(
                        tar, items, root2, StandardCharsets.UTF_8, new char[0], null, 64L * 1024 * 1024);
        delivered.markDelivered();
        delivered.deleteIfUndelivered();
        assertTrue(Files.exists(root2));
        delivered.deleteQuietly();
        assertFalse(Files.exists(root2));
    }

    @Test void preparedDragInvalidatesWhenCrossDirectorySymlinkTargetChanges() throws Exception {
        Path realDir = Files.createDirectory(temp.resolve("real"));
        Path linkDir = Files.createDirectory(temp.resolve("links"));
        Path src1 = Files.createDirectory(temp.resolve("s1"));
        Path src2 = Files.createDirectory(temp.resolve("s2"));
        Files.writeString(src1.resolve("a.txt"), "symlink-one-1111");
        Files.writeString(src2.resolve("a.txt"), "symlink-two-2222");
        Path realZip = realDir.resolve("source.zip");
        Path replacement = temp.resolve("sym-replacement.zip");
        new ArchiveEngine()
                .compress(List.of(src1.resolve("a.txt")), realZip, ArchiveEngine.Format.ZIP, 0, null, null, null, 1);
        new ArchiveEngine()
                .compress(List.of(src2.resolve("a.txt")), replacement, ArchiveEngine.Format.ZIP, 0, null, null, null, 1);
        Path linkZip = linkDir.resolve("live.zip");
        try {
            Files.createSymbolicLink(linkZip, realZip);
        } catch (UnsupportedOperationException | IOException noSymlinkPrivilege) {
            org.junit.jupiter.api.Assumptions.assumeTrue(
                    false, "Symbolic links unavailable: " + noSymlinkPrivilege.getMessage());
        }

        List<ArchiveEngine.ArchiveItem> items = new ArchiveEngine().list(linkZip, null, null);
        List<String> names = items.stream().map(ArchiveEngine.ArchiveItem::name).toList();
        Path root = Files.createTempDirectory(temp, "drag-symlink-");
        var prepared =
                ZipEntryPreview.PreparedDrag.prepare(
                        linkZip, items, root, StandardCharsets.UTF_8, new char[0], null, 64L * 1024 * 1024);
        assertTrue(prepared.matches(linkZip, names));

        // Update the real target in realDir with same size and mtime; links/ stays untouched.
        var mtime = Files.getLastModifiedTime(realZip);
        byte[] nextBytes = Files.readAllBytes(replacement);
        assertEquals(Files.size(realZip), nextBytes.length);
        Files.write(realZip, nextBytes);
        Files.setLastModifiedTime(realZip, mtime);
        assertTrue(waitUntilInvalid(prepared, linkZip, names));

        prepared.deleteIfUndelivered();
        assertFalse(Files.exists(root));
    }

    @Test void preparedDragInvalidatesWhenDirectoryAliasAndFileSymlinkRetargets() throws Exception {
        Path realDir = Files.createDirectory(temp.resolve("alias-real"));
        Path aliasDir = temp.resolve("alias-link");
        Path src1 = Files.createDirectory(temp.resolve("as1"));
        Path src2 = Files.createDirectory(temp.resolve("as2"));
        Files.writeString(src1.resolve("a.txt"), "alias-one-111111");
        Files.writeString(src2.resolve("a.txt"), "alias-two-222222");
        Path sourceZip = realDir.resolve("source.zip");
        Path otherZip = realDir.resolve("other.zip");
        new ArchiveEngine()
                .compress(List.of(src1.resolve("a.txt")), sourceZip, ArchiveEngine.Format.ZIP, 0, null, null, null, 1);
        new ArchiveEngine()
                .compress(List.of(src2.resolve("a.txt")), otherZip, ArchiveEngine.Format.ZIP, 0, null, null, null, 1);
        var mtime = Files.getLastModifiedTime(sourceZip);
        assertEquals(Files.size(sourceZip), Files.size(otherZip));
        Files.setLastModifiedTime(otherZip, mtime);
        Path liveLink = realDir.resolve("live.zip");
        try {
            Files.createSymbolicLink(aliasDir, realDir);
            Files.createSymbolicLink(liveLink, sourceZip);
        } catch (UnsupportedOperationException | IOException noSymlinkPrivilege) {
            org.junit.jupiter.api.Assumptions.assumeTrue(
                    false, "Symbolic links unavailable: " + noSymlinkPrivilege.getMessage());
        }
        Path aliasArchive = aliasDir.resolve("live.zip");
        List<ArchiveEngine.ArchiveItem> items = new ArchiveEngine().list(aliasArchive, null, null);
        List<String> names = items.stream().map(ArchiveEngine.ArchiveItem::name).toList();
        Path root = Files.createTempDirectory(temp, "drag-alias-");
        var prepared =
                ZipEntryPreview.PreparedDrag.prepare(
                        aliasArchive, items, root, StandardCharsets.UTF_8, new char[0], null, 64L * 1024 * 1024);
        assertTrue(prepared.matches(aliasArchive, names));

        // Retarget live.zip to other.zip (same size and mtime); WatchKey must still track live.zip.
        Files.delete(liveLink);
        Files.createSymbolicLink(liveLink, otherZip);
        assertTrue(waitUntilInvalid(prepared, aliasArchive, names));

        prepared.deleteIfUndelivered();
        assertFalse(Files.exists(root));
    }

    @Test void preparedDragRejectsArchiveReplacedBetweenListingAndDragPreparation() throws Exception {
        Path src1 = Files.createDirectory(temp.resolve("ls1"));
        Path src2 = Files.createDirectory(temp.resolve("ls2"));
        Files.writeString(src1.resolve("doc.txt"), "listed-v1-111111");
        Files.writeString(src2.resolve("doc.txt"), "listed-v2-222222");
        Path zip = temp.resolve("listed.zip");
        Path replacement = temp.resolve("listed-new.zip");
        new ArchiveEngine()
                .compress(List.of(src1.resolve("doc.txt")), zip, ArchiveEngine.Format.ZIP, 0, null, null, null, 1);
        new ArchiveEngine()
                .compress(List.of(src2.resolve("doc.txt")), replacement, ArchiveEngine.Format.ZIP, 0, null, null, null, 1);

        try (var listingWatch = ZipEntryPreview.ArchiveWatch.start(zip, null)) {
            List<ArchiveEngine.ArchiveItem> items = new ArchiveEngine().list(zip, null, null);
            var mtime = Files.getLastModifiedTime(zip);
            byte[] next = Files.readAllBytes(replacement);
            assertEquals(Files.size(zip), next.length);
            Files.write(zip, next);
            Files.setLastModifiedTime(zip, mtime);
            // Wait until the WatchService records the replacement before drag preparation starts.
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
            while (System.nanoTime() < deadline && listingWatch.isUnchanged()) Thread.sleep(20);
            assertFalse(listingWatch.isUnchanged());

            Path root = Files.createTempDirectory(temp, "drag-stale-");
            assertThrows(
                    IOException.class,
                    () ->
                            ZipEntryPreview.PreparedDrag.prepare(
                                    zip,
                                    items,
                                    root,
                                    StandardCharsets.UTF_8,
                                    new char[0],
                                    null,
                                    64L * 1024 * 1024,
                                    listingWatch));
            Files.deleteIfExists(root);
        }
    }

    @Test void watchFallbackStampStillRejectsStaleListingWhenSourceChanges() throws Exception {
        Path src1 = Files.createDirectory(temp.resolve("wf1"));
        Path src2 = Files.createDirectory(temp.resolve("wf2"));
        Files.writeString(src1.resolve("doc.txt"), "watchless-v1-111");
        Files.writeString(src2.resolve("doc.txt"), "watchless-v2-222");
        Path zip = temp.resolve("watchless.zip");
        Path replacement = temp.resolve("watchless-new.zip");
        new ArchiveEngine()
                .compress(List.of(src1.resolve("doc.txt")), zip, ArchiveEngine.Format.ZIP, 0, null, null, null, 1);
        new ArchiveEngine()
                .compress(List.of(src2.resolve("doc.txt")), replacement, ArchiveEngine.Format.ZIP, 0, null, null, null, 1);

        // Missing both watcher and fallback stamp is never treated as valid.
        assertFalse(ZipEntryPreview.listingFreshness(zip, null, null).getAsBoolean());

        String stamp = cn.shed4329.onezip.engine.ArchiveEntryExport.contentStamp(zip, null);
        var freshness = ZipEntryPreview.listingFreshness(zip, null, stamp);
        assertTrue(freshness.getAsBoolean());

        // Replace with same size and preserved mtime; fallback stamp must reject stale listing.
        var mtime = Files.getLastModifiedTime(zip);
        byte[] next = Files.readAllBytes(replacement);
        assertEquals(Files.size(zip), next.length);
        Files.write(zip, next);
        Files.setLastModifiedTime(zip, mtime);
        assertFalse(freshness.getAsBoolean());

        List<ArchiveEngine.ArchiveItem> items = new ArchiveEngine().list(zip, null, null);
        Path root = Files.createTempDirectory(temp, "drag-wf-");
        assertThrows(
                IOException.class,
                () ->
                        ZipEntryPreview.PreparedDrag.prepare(
                                zip,
                                items,
                                root,
                                StandardCharsets.UTF_8,
                                new char[0],
                                null,
                                64L * 1024 * 1024,
                                freshness));
        Files.deleteIfExists(root);
    }
}
