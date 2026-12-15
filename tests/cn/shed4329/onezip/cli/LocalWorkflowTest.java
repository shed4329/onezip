package cn.shed4329.onezip.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises the CLI as a separate process and checks ZIP compatibility with the JDK. */
class LocalWorkflowTest {
    @TempDir Path temp;

    @Test void createdZipCanBeReadByAnotherImplementation() throws Exception {
        Path input = Files.createDirectories(temp.resolve("來源 with spaces"));
        byte[] content = "OneZip local workflow 中文\n".repeat(100).getBytes(StandardCharsets.UTF_8);
        Files.write(input.resolve("內容.txt"), content);
        Files.createDirectories(input.resolve("empty"));
        Path archive = temp.resolve("result.zip");

        Result result = run("c", archive.toString(), input.toString(), "--threads", "2", "-q");
        assertEquals(0, result.exitCode(), result.output());
        try (ZipFile zip = new ZipFile(archive.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry entry = zip.getEntry("來源 with spaces/內容.txt");
            assertNotNull(entry);
            try (var stream = zip.getInputStream(entry)) {
                assertArrayEquals(content, stream.readAllBytes());
            }
            assertNotNull(zip.getEntry("來源 with spaces/empty/"));
        }
    }

    @Test void extractsJdkZipAndRejectsCorruptedPayload() throws Exception {
        Path archive = temp.resolve("jdk.zip");
        byte[] content = "created independently".getBytes(StandardCharsets.UTF_8);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(content);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            ZipEntry entry = new ZipEntry("資料/hello.txt");
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(content.length);
            entry.setCrc(crc.getValue());
            zip.putNextEntry(entry);
            zip.write(content);
            zip.closeEntry();
        }
        Path output = temp.resolve("output");
        Result extraction = run("x", archive.toString(), "-o", output.toString(), "-q");
        assertEquals(0, extraction.exitCode(), extraction.output());
        assertArrayEquals(content, Files.readAllBytes(output.resolve("資料/hello.txt")));

        byte[] bytes = Files.readAllBytes(archive);
        int dataOffset = 30 + "資料/hello.txt".getBytes(StandardCharsets.UTF_8).length;
        bytes[dataOffset] ^= 1;
        Files.write(archive, bytes);
        Result integrity = run("t", archive.toString(), "-q");
        assertNotEquals(0, integrity.exitCode(), "Corrupted data must not pass integrity test");
        Path badOutput = temp.resolve("corrupt-output");
        Result failedExtraction = run("x", archive.toString(), "-o", badOutput.toString(), "-q");
        assertNotEquals(0, failedExtraction.exitCode(), "Corrupted data must not extract successfully");
        assertFalse(Files.exists(badOutput.resolve("資料/hello.txt")));
    }

    private Result run(String... args) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        List<String> command = new ArrayList<>(List.of(java.toString(), "-Djava.awt.headless=true",
                "-cp", Path.of("target/classes").toAbsolutePath() + File.pathSeparator
                        + Path.of(com.sun.jna.Native.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
                "cn.shed4329.onezip.CliLauncher"));
        command.addAll(List.of(args));
        Path log = Files.createTempFile(temp, "onezip-process-", ".log");
        Process process = new ProcessBuilder(command).directory(temp.toFile())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "CLI process timed out");
            return new Result(process.exitValue(), Files.readString(log, StandardCharsets.UTF_8));
        } finally {
            process.destroyForcibly();
        }
    }

    private record Result(int exitCode, String output) { }
}
