package cn.shed4329.onezip.engine;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

class ZipEditPathConflictTest {
    @TempDir Path temp;

    @Test
    void aliasesCannotIntroduceDuplicateFileTargets() throws Exception {
        Path source = Files.writeString(temp.resolve("child.txt"), "new");
        for (String name : List.of("./child.txt", "folder//child.txt", "folder\\child.txt")) {
            rejected(archive(name), List.of(source), name.startsWith(".") ? "" : "folder/");
        }
    }

    private Path archive(String entry) throws IOException {
        Path zip = temp.resolve("archive.zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry(entry));
            out.write(1);
            out.closeEntry();
        }
        return zip;
    }

    private void rejected(Path zip, List<Path> sources, String prefix) throws Exception {
        byte[] original = Files.readAllBytes(zip);
        assertThrows(
                IOException.class,
                () ->
                        ZipEditor.update(
                                zip,
                                sources,
                                prefix,
                                List.of(),
                                StandardCharsets.UTF_8,
                                () -> false));
        assertArrayEquals(original, Files.readAllBytes(zip));
        try (var files = Files.list(temp)) {
            assertFalse(files.anyMatch(p -> p.getFileName().toString().startsWith(".onezip-")));
        }
    }

    @Test
    void fileCannotReplaceAnImplicitFolder() throws Exception {
        Path zip = archive("folder/child.txt");
        rejected(zip, List.of(Files.writeString(temp.resolve("folder"), "new")), "");
    }

    @Test
    void implicitFolderAliasesAreAlsoProtected() throws Exception {
        Path source = Files.writeString(temp.resolve("folder"), "new");
        for (String name : List.of("./folder/child.txt", "folder//child.txt", "folder\\child.txt"))
            rejected(archive(name), List.of(source), "");
    }

    @Test
    void absoluteOrAlternateStreamPrefixIsRejected() throws Exception {
        Path zip = archive("keep.txt");
        Path source = Files.writeString(temp.resolve("child.txt"), "new");
        for (String prefix : List.of("C:/", "folder:stream/", "bad\u0000/"))
            rejected(zip, List.of(source), prefix);
    }

    @Test
    void parentFileCollisionIsCaseInsensitive() throws Exception {
        Path zip = archive("FOLDER");
        rejected(zip, List.of(Files.writeString(temp.resolve("child.txt"), "new")), "folder/");
    }

    @Test
    void directoryCannotShadowCaseVariantFile() throws Exception {
        Path zip = archive("FOLDER");
        rejected(zip, List.of(Files.createDirectory(temp.resolve("folder"))), "");
    }

    @Test
    void additionsAreCheckedAgainstEachOther() throws Exception {
        Path zip = archive("keep.txt");
        Path first = Files.createDirectories(temp.resolve("first/FOLDER"));
        Path second = Files.createDirectories(temp.resolve("second"));
        Path file = Files.writeString(second.resolve("folder"), "new");
        rejected(zip, List.of(first, file), "");
        rejected(zip, List.of(file, first), "");
    }
}
