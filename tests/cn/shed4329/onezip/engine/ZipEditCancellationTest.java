package cn.shed4329.onezip.engine;

import static org.junit.jupiter.api.Assertions.*;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ZipEditCancellationTest {
    @TempDir Path temp;

    @Test void directoryScanningHonorsCancellationBeforeAnyEdits() throws Exception {
        Path archive = temp.resolve("many.zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(archive))) {
            for (int i = 0; i < 100; i++) {
                out.putNextEntry(new ZipEntry("entry-" + i));
                out.write(i);
                out.closeEntry();
            }
        }
        byte[] original = Files.readAllBytes(archive);
        var checks = new AtomicInteger();
        assertThrows(InterruptedIOException.class, () -> ZipEditor.update(archive,
                List.of(), "", List.of(), StandardCharsets.UTF_8,
                () -> checks.incrementAndGet() >= 3));
        assertArrayEquals(original, Files.readAllBytes(archive));
        try (var files = Files.list(temp)) {
            assertEquals(List.of(archive), files.toList());
        }
    }
}
