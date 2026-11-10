package cn.shed4329.onezip.engine;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

class SourceMutationTest {
    @TempDir Path temp;

    @Test
    void changedSourceSizesAreRejectedByEveryFormatWithoutPublishing() throws Exception {
        var engine = new ArchiveEngine();
        Path source = temp.resolve("source.txt");
        for (var format : ArchiveEngine.Format.values()) {
            for (String replacement : List.of("short", "a much longer replacement than planned")) {
                Files.writeString(source, "planned contents");
                Path output = temp.resolve("result-" + format);
                var progress =
                        new ArchiveEngine.Progress() {
                            public void files(List<String> names) {
                                try {
                                    Files.writeString(source, replacement);
                                } catch (IOException error) {
                                    throw new UncheckedIOException(error);
                                }
                            }

                            public void update(long done, long total, String name) {}
                        };
                assertThrows(
                        IOException.class,
                        () ->
                                engine.compress(
                                        List.of(source),
                                        output,
                                        format,
                                        1,
                                        null,
                                        null,
                                        progress,
                                        1),
                        format + ": " + replacement);
                assertFalse(Files.exists(output), format.toString());
                try (var files = Files.list(temp)) {
                    assertFalse(
                            files.anyMatch(
                                    path -> path.getFileName().toString().startsWith(".onezip-")),
                            format.toString());
                }
            }
        }
    }
}
