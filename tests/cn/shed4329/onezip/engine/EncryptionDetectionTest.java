package cn.shed4329.onezip.engine;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.EncryptionMethod;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EncryptionDetectionTest {
    @TempDir Path temp;
    private final ArchiveEngine engine = new ArchiveEngine();
    private static final Path RAR = Path.of("tests/fixtures/rar");

    @Test
    void unencryptedFormatsReportNone() throws Exception {
        Path input = Files.writeString(temp.resolve("plain.txt"), "plain");
        for (ArchiveEngine.Format format :
                List.of(
                        ArchiveEngine.Format.ZIP,
                        ArchiveEngine.Format.SEVEN_Z,
                        ArchiveEngine.Format.TAR,
                        ArchiveEngine.Format.GZIP,
                        ArchiveEngine.Format.TAR_GZIP,
                        ArchiveEngine.Format.TAR_LZ4,
                        ArchiveEngine.Format.LZ4,
                        ArchiveEngine.Format.TAR_XZ,
                        ArchiveEngine.Format.XZ,
                        ArchiveEngine.Format.TAR_BZIP2,
                        ArchiveEngine.Format.BZIP2)) {
            Path archive =
                    temp.resolve(
                            "plain"
                                    + switch (format) {
                                        case ZIP -> ".zip";
                                        case SEVEN_Z -> ".7z";
                                        case TAR -> ".tar";
                                        case GZIP -> ".gz";
                                        case TAR_GZIP -> ".tar.gz";
                                        case TAR_LZ4 -> ".tar.lz4";
                                        case LZ4 -> ".lz4";
                                        case TAR_XZ -> ".tar.xz";
                                        case XZ -> ".xz";
                                        case TAR_BZIP2 -> ".tar.bz2";
                                        case BZIP2 -> ".bz2";
                                        default -> throw new AssertionError(format);
                                    });
            engine.compress(List.of(input), archive, format, 5, null, null, null);
            assertEquals(
                    ArchiveEngine.EncryptionStatus.NONE,
                    engine.detectEncryption(archive, null),
                    format.name());
        }
        assertEquals(
                ArchiveEngine.EncryptionStatus.NONE,
                engine.detectEncryption(RAR.resolve("test_read_format_rar.safe.rar"), null));
        assertEquals(
                ArchiveEngine.EncryptionStatus.NONE,
                engine.detectEncryption(RAR.resolve("test_read_format_rar5_compressed.rar"), null));
    }

    @Test
    void zipAesZipCryptoAndMixedEntriesAreContentEncrypted() throws Exception {
        Path source = Files.writeString(temp.resolve("secret.txt"), "secret");
        Path aes = temp.resolve("aes.zip");
        engine.compress(
                List.of(source), aes, ArchiveEngine.Format.ZIP, 5, "密碼".toCharArray(), null, null);
        assertEquals(ArchiveEngine.EncryptionStatus.CONTENT, engine.detectEncryption(aes, null));

        Path zipCrypto = temp.resolve("zipcrypto.zip");
        ZipParameters parameters = new ZipParameters();
        parameters.setEncryptFiles(true);
        parameters.setEncryptionMethod(EncryptionMethod.ZIP_STANDARD);
        try (var writer = new net.lingala.zip4j.ZipFile(zipCrypto.toFile(), "pw".toCharArray())) {
            writer.addFile(source.toFile(), parameters);
        }
        assertEquals(
                ArchiveEngine.EncryptionStatus.CONTENT, engine.detectEncryption(zipCrypto, null));

        Path mixed = temp.resolve("mixed.zip");
        try (var writer = new net.lingala.zip4j.ZipFile(mixed.toFile(), "pw".toCharArray())) {
            writer.addFile(source.toFile());
            writer.addFile(source.toFile(), parameters);
        }
        assertEquals(ArchiveEngine.EncryptionStatus.CONTENT, engine.detectEncryption(mixed, null));
    }

    @Test
    void sevenZHeaderAndContentEncryptionAreDistinguished() throws Exception {
        Path source = Files.writeString(temp.resolve("data.txt"), "seven");
        Path header = temp.resolve("header.7z");
        engine.compress(
                List.of(source),
                header,
                ArchiveEngine.Format.SEVEN_Z,
                5,
                "pw".toCharArray(),
                null,
                null);
        assertEquals(ArchiveEngine.EncryptionStatus.HEADER, engine.detectEncryption(header, null));

        Path content = temp.resolve("content.7z");
        try (SevenZOutputFile out = new SevenZOutputFile(content.toFile(), "pw".toCharArray())) {
            SevenZArchiveEntry entry = new SevenZArchiveEntry();
            entry.setName("data.txt");
            out.putArchiveEntry(entry);
            out.write("seven".getBytes());
            out.closeArchiveEntry();
        }
        ArchiveEngine.EncryptionStatus status = engine.detectEncryption(content, null);
        assertTrue(
                status == ArchiveEngine.EncryptionStatus.CONTENT
                        || status == ArchiveEngine.EncryptionStatus.HEADER,
                status.name());
        if (status == ArchiveEngine.EncryptionStatus.CONTENT)
            assertEquals(1, engine.list(content, null, null).size());
    }

    @Test
    void rarHeaderAndContentEncryptionAreDistinguished() throws Exception {
        assertEquals(
                ArchiveEngine.EncryptionStatus.HEADER,
                engine.detectEncryption(
                        RAR.resolve("junrar-password-rar4-encrypted-junrar.rar"), null));
        assertEquals(
                ArchiveEngine.EncryptionStatus.HEADER,
                engine.detectEncryption(
                        RAR.resolve("junrar-password-rar5-encrypted-junrar.rar"), null));
        assertEquals(
                ArchiveEngine.EncryptionStatus.CONTENT,
                engine.detectEncryption(
                        RAR.resolve("junrar-password-rar4-password-junrar.rar"), null));
        assertEquals(
                ArchiveEngine.EncryptionStatus.CONTENT,
                engine.detectEncryption(
                        RAR.resolve("junrar-password-rar5-password-junrar.rar"), null));
        assertEquals(
                ArchiveEngine.EncryptionStatus.HEADER,
                engine.detectEncryption(RAR.resolve("junrar-rar5unpack-m3-enc-hp.rar"), null));
        assertEquals(
                ArchiveEngine.EncryptionStatus.CONTENT,
                engine.detectEncryption(RAR.resolve("junrar-rar5unpack-m3-enc-p.rar"), null));
    }

    @Test
    void missingAndWrongPasswordsAreDistinctFromCorruption() throws Exception {
        Path source = Files.writeString(temp.resolve("secret.txt"), "secret");
        Path zip = temp.resolve("need.zip");
        engine.compress(
                List.of(source), zip, ArchiveEngine.Format.ZIP, 5, "pw".toCharArray(), null, null);
        Path missing = temp.resolve("missing");
        ArchivePasswordException needed =
                assertThrows(
                        ArchivePasswordException.class,
                        () -> engine.extract(zip, missing, null, null, null));
        assertFalse(needed.wrongPassword());
        assertFalse(Files.exists(missing));

        Path wrong = temp.resolve("wrong");
        ArchivePasswordException rejected =
                assertThrows(
                        ArchivePasswordException.class,
                        () -> engine.extract(zip, wrong, "bad".toCharArray(), null, null));
        assertTrue(rejected.wrongPassword());
        assertFalse(Files.exists(wrong));

        Path corrupt = temp.resolve("corrupt.zip");
        Files.writeString(corrupt, "not a zip");
        IOException error =
                assertThrows(IOException.class, () -> engine.detectEncryption(corrupt, null));
        assertFalse(error instanceof ArchivePasswordException);

        Path aes = temp.resolve("aes-need.zip");
        engine.compress(
                List.of(source), aes, ArchiveEngine.Format.ZIP, 5, "pw".toCharArray(), null, null);
        ArchivePasswordException aesWrong =
                assertThrows(
                        ArchivePasswordException.class,
                        () ->
                                engine.extract(
                                        aes, temp.resolve("aes-wrong"), "bad".toCharArray(), null, null));
        assertTrue(aesWrong.wrongPassword());

        byte[] tampered = Files.readAllBytes(aes);
        int central = -1;
        for (int i = 0; i < tampered.length - 4; i++)
            if (tampered[i] == 0x50
                    && tampered[i + 1] == 0x4b
                    && tampered[i + 2] == 1
                    && tampered[i + 3] == 2) {
                central = i;
                break;
            }
        assertTrue(central > 30);
        tampered[central - 17] ^= 1;
        Path damaged = temp.resolve("aes-tampered.zip");
        Files.write(damaged, tampered);
        IOException checksum =
                assertThrows(
                        IOException.class,
                        () ->
                                engine.extract(
                                        damaged,
                                        temp.resolve("aes-tampered"),
                                        "pw".toCharArray(),
                                        null,
                                        null));
        assertNull(ArchivePasswordException.find(checksum));

        Path seven = temp.resolve("need.7z");
        engine.compress(
                List.of(source),
                seven,
                ArchiveEngine.Format.SEVEN_Z,
                5,
                "pw".toCharArray(),
                null,
                null);
        ArchivePasswordException sevenMissing =
                assertThrows(
                        ArchivePasswordException.class,
                        () -> engine.extract(seven, temp.resolve("seven-missing"), null, null, null));
        assertFalse(sevenMissing.wrongPassword());
        ArchivePasswordException sevenWrong =
                assertThrows(
                        ArchivePasswordException.class,
                        () ->
                                engine.extract(
                                        seven,
                                        temp.resolve("seven-wrong"),
                                        "bad".toCharArray(),
                                        null,
                                        null));
        assertTrue(sevenWrong.wrongPassword());

        Path rar = RAR.resolve("junrar-password-rar5-password-junrar.rar");
        ArchivePasswordException rarMissing =
                assertThrows(
                        ArchivePasswordException.class,
                        () -> engine.extract(rar, temp.resolve("rar-missing"), null, null, null));
        assertFalse(rarMissing.wrongPassword());
        ArchivePasswordException rarWrong =
                assertThrows(
                        ArchivePasswordException.class,
                        () ->
                                engine.extract(
                                        rar,
                                        temp.resolve("rar-wrong"),
                                        "bad".toCharArray(),
                                        null,
                                        null));
        assertTrue(rarWrong.wrongPassword());
    }

    @Test
    void encryptedSevenZVolumesAreDetectedFromAnyPart() throws Exception {
        Path source = Files.write(temp.resolve("blob.bin"), new byte[80_000]);
        Path first =
                engine.compress(
                        List.of(source),
                        temp.resolve("vol.7z"),
                        ArchiveEngine.Format.SEVEN_Z,
                        0,
                        "pw".toCharArray(),
                        null,
                        null,
                        1,
                        "",
                        64 * 1024);
        assertTrue(first.getFileName().toString().endsWith(".001"));
        assertEquals(ArchiveEngine.EncryptionStatus.HEADER, engine.detectEncryption(first, null));
    }
}
