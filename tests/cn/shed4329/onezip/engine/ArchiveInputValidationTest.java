package cn.shed4329.onezip.engine;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

class ArchiveInputValidationTest {
    @TempDir Path temp;

    @Test
    void rootAsArchiveProducesCheckedFailureAndRollsBackOutput() {
        var engine = new ArchiveEngine();
        Path root = temp.toAbsolutePath().getRoot();
        assertThrows(
                IOException.class,
                () -> engine.listArchive(root, null, null, StandardCharsets.UTF_8));
        Path output = temp.resolve("output");
        assertThrows(
                IOException.class,
                () -> engine.extract(root, output, null, null, null, 1, StandardCharsets.UTF_8));
        assertFalse(Files.exists(output));
    }
}
