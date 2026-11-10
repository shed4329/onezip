package cn.shed4329.onezip.themes.fxJava.fluent.component;

import static cn.shed4329.onezip.i18n.I18n.t;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.*;
import java.util.Locale;

/** UI-only shell integration; archive decoding remains in the Java engine. */
public final class FileManager {
    private FileManager() {}

    public static void reveal(Path target) throws IOException {
        Path path = target.toAbsolutePath().normalize();
        if (!Files.exists(path)) throw new IOException(t("reveal.missingPrefix") + path);
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            String systemRoot = System.getenv("SystemRoot");
            if (systemRoot == null) throw new IOException(t("reveal.windowsMissing"));
            Path explorer = Path.of(systemRoot, "explorer.exe");
            // Separate arguments: no shell command concatenation, even for spaces or Unicode.
            new ProcessBuilder(explorerArguments(explorer, path, Files.isDirectory(path))).start();
        } else if (Files.isDirectory(path)
                && Desktop.isDesktopSupported()
                && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
            Desktop.getDesktop().open(path.toFile());
        } else if (Desktop.isDesktopSupported()
                && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE_FILE_DIR)) {
            Desktop.getDesktop().browseFileDirectory(path.toFile());
        } else throw new IOException(t("reveal.unsupported"));
    }

    /** Directories open their contents; files remain selected inside their parent directory. */
    static java.util.List<String> explorerArguments(Path explorer, Path target, boolean directory) {
        return directory
                ? java.util.List.of(explorer.toString(), target.toString())
                : java.util.List.of(explorer.toString(), "/select,", target.toString());
    }

    /** Opens an explicitly requested document in its registered application. */
    public static void openDocument(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
            throw new IOException(t("reveal.missingPrefix") + file);
        if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN))
            throw new IOException(t("reveal.unsupported"));
        Desktop.getDesktop().open(file.toFile());
    }
}
