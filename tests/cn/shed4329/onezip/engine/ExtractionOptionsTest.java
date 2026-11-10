package cn.shed4329.onezip.engine;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExtractionOptionsTest {
    @TempDir Path temp;
    @Test void compoundAliasesCanProduceTarOrContentsAndPlainGzipAliasesWork() throws Exception {
        var engine = new ArchiveEngine();
        Path source = Files.writeString(temp.resolve("hello.txt"), "payload 中文");
        for (String suffix : List.of("tar.gz", "tar.gzip", "tgz", "tar.bz2", "tbz", "tbz2")) {
            Path archive = temp.resolve("sample." + suffix);
            var format = ArchiveEngine.outputFormat(archive.toString());
            engine.compress(List.of(source), archive, format, 1, null, null, null, 1);
            Path outer = temp.resolve("outer-" + suffix);
            engine.extract(archive, outer, null, null, null, 1, StandardCharsets.UTF_8, false);
            Path tar = outer.resolve("sample.tar");
            assertTrue(Files.isRegularFile(tar));
            try (var files = Files.list(outer)) {
                assertEquals(List.of("sample.tar"), files.map(p -> p.getFileName().toString()).toList());
            }
            Path staged = temp.resolve("staged-" + suffix);
            engine.extract(tar, staged, null, null, null);
            Path direct = temp.resolve("direct-" + suffix);
            engine.extract(archive, direct, null, null, null, 1, StandardCharsets.UTF_8, true);
            assertEquals(-1L, Files.mismatch(staged.resolve("hello.txt"), direct.resolve("hello.txt")));
        }
        for (String suffix : List.of("gz", "gzip")) {
            Path archive = temp.resolve("single." + suffix);
            engine.compress(List.of(source), archive, ArchiveEngine.Format.GZIP, 1, null, null, null);
            Path out = temp.resolve(suffix);
            engine.extract(archive, out, null, null, null, 1, StandardCharsets.UTF_8, false);
            assertEquals(-1L, Files.mismatch(source, out.resolve("hello.txt")));
        }
    }

    private Path legacy(String file, Charset charset, int host, boolean clearUtf8) throws Exception {
        Path path = temp.resolve(file);
        try (var out = new ZipOutputStream(Files.newOutputStream(path), charset)) {
            out.putNextEntry(new ZipEntry("中文é.txt")); out.write(42); out.closeEntry();
        }
        byte[] bytes = Files.readAllBytes(path);
        var data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < bytes.length - 46; i++) {
            if (data.getInt(i) == 0x02014b50) {
                bytes[i + 5] = (byte) host;
                if (clearUtf8) data.putShort(i + 8, (short)(Short.toUnsignedInt(data.getShort(i + 8)) & ~2048));
            }
        }
        if (clearUtf8) data.putShort(6, (short)(Short.toUnsignedInt(data.getShort(6)) & ~2048));
        Files.write(path, bytes); return path;
    }

    @Test void unixUtf8AndManualFallbackAreHonored() throws Exception {
        Charset fallback = Charset.forName("IBM437");
        Path zip = legacy("unix.zip", StandardCharsets.UTF_8, 3, true);
        assertEquals(StandardCharsets.UTF_8, ZipFilenameEncoding.detect(zip, fallback, true, true, null));
        assertEquals(fallback, ZipFilenameEncoding.detect(zip, fallback, true, false, null));
        Path out = temp.resolve("unix");
        new ArchiveEngine().extract(zip, out, null, null, null, 1,
                ZipFilenameEncoding.detect(zip, fallback, true, true, null));
        assertEquals(42, Files.readAllBytes(out.resolve("中文é.txt"))[0]);
    }

    @Test void macEncodingUsesCreatorHintWhileUtf8FlagStillWins() throws Exception {
        Charset fallback = Charset.forName("IBM437");
        Charset mac = Charset.forName("x-MacRoman");
        Path path = temp.resolve("mac.zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(path), mac)) {
            out.putNextEntry(new ZipEntry("café.txt")); out.write(1); out.closeEntry();
        }
        byte[] bytes = Files.readAllBytes(path);
        var data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int i=0; i<bytes.length-46; i++) if(data.getInt(i)==0x02014b50) bytes[i+5]=7;
        Files.write(path, bytes);
        assertEquals(mac, ZipFilenameEncoding.detect(path, fallback, true, false, null));
        assertEquals(fallback, ZipFilenameEncoding.detect(path, fallback, false, false, null));
        assertEquals("café.txt", new ArchiveEngine().listArchive(path, null, null, mac).entries().getFirst().item().name());
        Path utf8 = legacy("marked.zip", StandardCharsets.UTF_8, 7, false);
        assertEquals("中文é.txt", new ArchiveEngine().listArchive(utf8, null, null,
                ZipFilenameEncoding.detect(utf8, fallback, true, true, null)).entries().getFirst().item().name());
    }
}
