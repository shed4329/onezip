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
        Path encryptedCopy = Files.writeString(temp.resolve("secret-encrypted.txt"), "secret");
        try (var writer = new net.lingala.zip4j.ZipFile(mixed.toFile(), "pw".toCharArray())) {
            writer.addFile(source.toFile());
            writer.addFile(encryptedCopy.toFile(), parameters);
        }
        assertEquals(2, engine.list(mixed, "pw".toCharArray(), null).size());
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
        assertEquals(
                ArchiveEngine.EncryptionStatus.CONTENT, engine.detectEncryption(content, null));
        assertEquals(1, engine.list(content, null, null).size());
        ArchivePasswordException contentWrong =
                assertThrows(
                        ArchivePasswordException.class,
                        () ->
                                engine.extract(
                                        content,
                                        temp.resolve("content-wrong"),
                                        "bad".toCharArray(),
                                        null,
                                        null));
        assertTrue(contentWrong.wrongPassword());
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

        for (String name :
                List.of(
                        "junrar-password-rar4-password-junrar.rar",
                        "junrar-rar5unpack-m3-enc-p.rar")) {
            ArchivePasswordException compressedWrong =
                    assertThrows(
                            ArchivePasswordException.class,
                            () ->
                                    engine.extract(
                                            RAR.resolve(name),
                                            temp.resolve(name + "-wrong"),
                                            "bad".toCharArray(),
                                            null,
                                            null));
            assertTrue(compressedWrong.wrongPassword(), name);
        }
    }

    @Test
    void damagedRarHeadersAreCorruptionRatherThanEncryption() throws Exception {
        byte[] rar4 = Files.readAllBytes(RAR.resolve("test_read_format_rar.safe.rar"));
        rar4[10] ^= (byte) 0x80;
        Path damaged4 = temp.resolve("damaged-rar4.rar");
        Files.write(damaged4, rar4);
        IOException rar4Error =
                assertThrows(IOException.class, () -> engine.detectEncryption(damaged4, null));
        assertFalse(rar4Error instanceof ArchivePasswordException);

        byte[] rar5 = Files.readAllBytes(RAR.resolve("test_read_format_rar5_compressed.rar"));
        int header = 13;
        assertEquals(1, rar5[header] & 255);
        rar5[header] = 4;
        Path damaged5 = temp.resolve("damaged-rar5.rar");
        Files.write(damaged5, rar5);
        IOException rar5Error =
                assertThrows(IOException.class, () -> engine.detectEncryption(damaged5, null));
        assertFalse(rar5Error instanceof ArchivePasswordException);
    }

    @Test
    void verifiedRar5PasswordKeepsDamagedEncryptedHeaderAsCorruption() throws Exception {
        Path source = RAR.resolve("junrar-password-rar5-encrypted-junrar.rar");
        byte[] damaged = Files.readAllBytes(source);
        assertTrue(damaged.length > 50);
        damaged[50] ^= 1;
        Path archive = temp.resolve("verified-header-damaged.rar");
        Files.write(archive, damaged);

        ArchivePasswordException wrong =
                assertThrows(
                        ArchivePasswordException.class,
                        () ->
                                engine.extract(
                                        source,
                                        temp.resolve("rar5-header-wrong"),
                                        "bad".toCharArray(),
                                        null,
                                        null));
        assertTrue(wrong.wrongPassword());

        IOException corruption =
                assertThrows(
                        IOException.class,
                        () ->
                                engine.extract(
                                        archive,
                                        temp.resolve("rar5-header-damaged"),
                                        "junrar".toCharArray(),
                                        null,
                                        null));
        assertNull(ArchivePasswordException.find(corruption));
    }

    @Test
    void oversizedEncryptedSevenZDictionaryIsNotAPasswordFailure() throws Exception {
        Path archive = temp.resolve("dict-limit.7z");
        try (SevenZOutputFile out = new SevenZOutputFile(archive.toFile(), "pw".toCharArray())) {
            SevenZArchiveEntry entry = new SevenZArchiveEntry();
            entry.setName("data.txt");
            out.putArchiveEntry(entry);
            out.write("seven".getBytes());
            out.closeArchiveEntry();
        }
        byte[] bytes = Files.readAllBytes(archive);
        int header = 32 + (int) little(bytes, 12);
        int headerSize = (int) little(bytes, 20);
        int property = -1;
        for (int i = header; i < header + headerSize - 3; i++)
            if ((bytes[i] & 255) == 0x21
                    && (bytes[i + 1] & 255) == 0x21
                    && (bytes[i + 2] & 255) == 1
                    && (bytes[i + 3] & 255) <= 40) {
                property = i + 3;
                break;
            }
        assertTrue(property > header);
        bytes[property] = 38; // LZMA2 dictionary property for 2 GiB.
        writeLittle(
                bytes,
                28,
                Crc32.of(java.util.Arrays.copyOfRange(bytes, header, header + headerSize)));
        writeLittle(bytes, 8, Crc32.of(java.util.Arrays.copyOfRange(bytes, 12, 32)));
        Files.write(archive, bytes);
        assertEquals(ArchiveEngine.EncryptionStatus.CONTENT, engine.detectEncryption(archive, null));
        IOException limit =
                assertThrows(
                        IOException.class,
                        () ->
                                engine.extract(
                                        archive,
                                        temp.resolve("dict-limit"),
                                        "pw".toCharArray(),
                                        null,
                                        null));
        assertNull(ArchivePasswordException.find(limit));
        assertTrue(limit.getMessage().contains("256 MiB"));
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

    private static long little(byte[] bytes, int offset) {
        long value = 0;
        for (int i = 0; i < 8; i++) value |= (long) (bytes[offset + i] & 255) << (8 * i);
        return value;
    }

    private static void writeLittle(byte[] bytes, int offset, long value) {
        for (int i = 0; i < 4; i++) bytes[offset + i] = (byte) (value >>> (8 * i));
    }
}
