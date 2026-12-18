package cn.shed4329.onezip.engine;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SevenZEncryptedWriteTest {
    @TempDir Path temp;

    private static byte[] data(int size, long seed) {
        byte[] bytes = new byte[size];
        new Random(seed).nextBytes(bytes);
        for (int i = 8; i < size; i++) if (i % 3 != 0) bytes[i] = bytes[i - 5];
        return bytes;
    }

    private Path sources(Map<String, byte[]> files) throws IOException {
        Path root = Files.createDirectory(temp.resolve("src" + System.nanoTime()));
        for (var e : files.entrySet()) {
            Path p = root.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.write(p, e.getValue());
        }
        return root;
    }

    private Map<String, byte[]> independentRead(Path archive, char[] password) throws IOException {
        Map<String, byte[]> result = new TreeMap<>();
        try (SevenZFile file = SevenZFile.builder().setPath(archive).setPassword(password).get()) {
            SevenZArchiveEntry entry;
            while ((entry = file.getNextEntry()) != null)
                if (!entry.isDirectory()) result.put(entry.getName(), file.getInputStream(entry).readAllBytes());
        }
        return result;
    }

    private void roundTrip(Map<String, byte[]> files, int level, int threads) throws Exception {
        Path root = sources(files);
        Path archive = temp.resolve("enc" + System.nanoTime() + ".7z");
        char[] password = "p\u00e4ss w\u00f6rd \u4e2d\u6587".toCharArray();
        new ArchiveEngine()
                .compress(
                        List.of(root),
                        archive,
                        ArchiveEngine.Format.SEVEN_Z,
                        level,
                        password.clone(),
                        null,
                        null,
                        threads);
        Map<String, byte[]> expected = new TreeMap<>();
        String prefix = root.getFileName() + "/";
        for (var e : files.entrySet()) expected.put(prefix + e.getKey(), e.getValue());
        Map<String, byte[]> actual = independentRead(archive, password);
        assertEquals(expected.keySet(), actual.keySet());
        for (var e : expected.entrySet()) assertArrayEquals(e.getValue(), actual.get(e.getKey()), e.getKey());

        Path out = temp.resolve("out" + System.nanoTime());
        new ArchiveEngine().extract(archive, out, password.clone(), null, null);
        for (var e : expected.entrySet())
            assertArrayEquals(e.getValue(), Files.readAllBytes(out.resolve(e.getKey())), e.getKey());

        // The header is encrypted too: names are unreadable and a wrong password is rejected.
        assertThrows(IOException.class, () -> new ArchiveEngine().list(archive, null, null));
        assertThrows(
                IOException.class,
                () -> new ArchiveEngine().list(archive, "wrong".toCharArray(), null));
    }

    @Test
    void smallSolidFolderWithEncryptedHeader() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (int i = 0; i < 20; i++) files.put("a/f" + i + ".txt", data(1000 + i * 37, i));
        files.put("empty.txt", new byte[0]);
        roundTrip(files, 5, 1);
    }

    @Test
    void largeStreamingFolderAndManyFoldersWithWorkers() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("big.bin", data(5 * 1024 * 1024 + 123, 99));
        for (int i = 0; i < 12; i++) files.put("m/f" + i, data(900_000, 100 + i));
        roundTrip(files, 5, 4);
        roundTrip(files, 1, 1);
    }

    @Test
    void storeLevelAlsoEncrypts() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("x.bin", data(300_000, 7));
        roundTrip(files, 0, 1);
    }

    @Test
    void unencryptedArchivesAreUnchanged() throws Exception {
        Path root = sources(Map.of("a.txt", data(5000, 1)));
        Path archive = temp.resolve("plain.7z");
        new ArchiveEngine()
                .compress(List.of(root), archive, ArchiveEngine.Format.SEVEN_Z, 5, null, null, null, 1);
        assertEquals(1, independentRead(archive, null).size());
    }
}
