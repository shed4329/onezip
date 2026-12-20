package cn.shed4329.onezip.engine;

import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Zip64WriterTest {
    @TempDir Path temp;

    private static byte[] data(int size, long seed) {
        byte[] bytes = new byte[size];
        new Random(seed).nextBytes(bytes);
        for (int i = 8; i < size; i++) if (i % 5 != 0) bytes[i] = bytes[i - 7];
        return bytes;
    }

    @Test
    void zip64LocalHeadersAreReadableByJdkAndOurReader() throws Exception {
        Path zip = temp.resolve("z64.zip");
        byte[] big = data(300_000, 1), small = data(50, 2);
        try (ZipWriter writer = new ZipWriter(zip, 5, null).zip64Threshold(1000)) {
            try (OutputStream out = writer.begin("big.bin", false, big.length)) {
                out.write(big);
            }
            try (OutputStream out = writer.begin("small.bin", false, small.length)) {
                out.write(small);
            }
            writer.finish();
        }
        try (ZipFile jdk = new ZipFile(zip.toFile())) {
            assertArrayEquals(big, jdk.getInputStream(jdk.getEntry("big.bin")).readAllBytes());
            assertArrayEquals(small, jdk.getInputStream(jdk.getEntry("small.bin")).readAllBytes());
        }
        Path out = temp.resolve("out");
        new ArchiveEngine().extract(zip, out, null, null, null);
        assertArrayEquals(big, Files.readAllBytes(out.resolve("big.bin")));
        assertArrayEquals(small, Files.readAllBytes(out.resolve("small.bin")));
    }

    @Test
    void standardEntriesRemainStreamableByJdkZipInputStream() throws Exception {
        Path zip = temp.resolve("streamable.zip");
        byte[] a = data(200_000, 10), b = data(50, 11);
        try (ZipWriter writer = new ZipWriter(zip, 5, null)) {
            try (OutputStream out = writer.begin("a.bin", false, a.length)) {
                out.write(a);
            }
            try (OutputStream out = writer.begin("b.bin", false, b.length)) {
                out.write(b);
            }
            writer.finish();
        }
        try (ZipInputStream stream = new ZipInputStream(Files.newInputStream(zip))) {
            ZipEntry first = stream.getNextEntry();
            assertEquals("a.bin", first.getName());
            assertArrayEquals(a, stream.readAllBytes());
            ZipEntry second = stream.getNextEntry();
            assertEquals("b.bin", second.getName());
            assertArrayEquals(b, stream.readAllBytes());
            assertNull(stream.getNextEntry());
        }
    }

    @Test
    void zip64EncryptedEntryRoundTrips() throws Exception {
        Path zip = temp.resolve("z64aes.zip");
        byte[] big = data(100_000, 3);
        try (ZipWriter writer = new ZipWriter(zip, 5, "secret".toCharArray()).zip64Threshold(10)) {
            try (OutputStream out = writer.begin("e.bin", false, big.length)) {
                out.write(big);
            }
            writer.finish();
        }
        Path out = temp.resolve("outaes");
        new ArchiveEngine().extract(zip, out, "secret".toCharArray(), null, null);
        assertArrayEquals(big, Files.readAllBytes(out.resolve("e.bin")));
    }

    @Test
    void moreThan65535EntriesUseZip64Directory() throws Exception {
        Path zip = temp.resolve("many.zip");
        int count = 70_000;
        try (ZipWriter writer = new ZipWriter(zip, 5, null)) {
            for (int i = 0; i < count; i++) writer.begin("d/f" + i, false, 0).close();
            writer.finish();
        }
        try (ZipFile jdk = new ZipFile(zip.toFile())) {
            assertEquals(count, jdk.size());
            assertNotNull(jdk.getEntry("d/f69999"));
        }
        // Listing exercises our ZIP64 directory reader without creating 70,000 files.
        assertEquals(count, new ArchiveEngine().list(zip, null, null).size());
    }
}
