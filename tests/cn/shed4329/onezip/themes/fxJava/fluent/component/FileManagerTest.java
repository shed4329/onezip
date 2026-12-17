package cn.shed4329.onezip.themes.fxJava.fluent.component;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class FileManagerTest {
    @Test void foldersOpenInsideButFilesAreSelectedWithoutShellConcatenation() {
        Path explorer = Path.of("explorer.exe");
        Path folder = Path.of("test data", "資料 1");
        Path file = folder.resolve("file, one.txt");
        assertEquals(List.of("explorer.exe", folder.toString()),
                FileManager.explorerArguments(explorer, folder, true));
        assertEquals(List.of("explorer.exe", "/select,", file.toString()),
                FileManager.explorerArguments(explorer, file, false));
    }

    @Test void quickOpenAcceptsDocumentsButDoesNotLaunchExecutableNames() {
        for (String name : List.of("notes.TXT", "image.JpG", "folder/readme.md", "image.webp", "doc.pdf", "sheet.xlsx", "a.zip", "song.mp3"))
            assertTrue(ArchiveDocumentOpener.supported(name));
        for (String name : List.of("photo.jpg.exe", "run.bat", "run.bat. ", "launch.lnk", "script.ps1", "noext", "dir/.hidden", "x."))
            assertFalse(ArchiveDocumentOpener.supported(name));
    }
}
