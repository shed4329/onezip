package cn.shed4329.onezip.themes.fxJava.fluent.component;

import cn.shed4329.onezip.engine.ArchiveEngine;
import cn.shed4329.onezip.i18n.I18n;
import javafx.application.Platform;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.zip.*;

/** Exercises async document opening without showing windows or launching external applications. */
public final class DocumentInteractionProbe {
    private static <T> T fx(Callable<T> body) throws Exception {
        var task = new FutureTask<T>(body);
        Platform.runLater(task);
        return task.get(10, TimeUnit.SECONDS);
    }
    private static void waitFor(java.util.function.BooleanSupplier condition) throws Exception {
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > limit) throw new AssertionError("Operation timed out");
            Thread.sleep(20);
        }
    }
    public static void main(String[] args) throws Exception {
        Path output = Files.createDirectories(Path.of(args[0]).toAbsolutePath());
        Path zip = output.resolve("documents.zip");
        byte[] text = "Preview 中文 日本語".getBytes(StandardCharsets.UTF_8);
        var imageBytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2, 2,
                java.awt.image.BufferedImage.TYPE_INT_RGB), "jpg", imageBytes);
        byte[] jpg = imageBytes.toByteArray();
        try (var writer = new ZipOutputStream(Files.newOutputStream(zip))) {
            writer.putNextEntry(new ZipEntry("folder/notes.txt"));
            writer.write(text); writer.closeEntry();
            writer.putNextEntry(new ZipEntry("picture.jpg"));
            writer.write(jpg); writer.closeEntry();
        }
        I18n.initialize();
        var started = new CountDownLatch(1);
        Platform.startup(() -> { Platform.setImplicitExit(false); started.countDown(); });
        if (!started.await(10, TimeUnit.SECONDS)) throw new AssertionError("FX startup");
        var busy = new AtomicBoolean();
        var launched = new AtomicReference<Path>();
        var status = new AtomicReference<String>();
        ArchiveDocumentOpener opener = fx(() -> new ArchiveDocumentOpener(status::set, busy::set, launched::set));
        try {
            var item = new ArchiveEngine.ArchiveItem("folder/notes.txt", false, text.length);
            fx(() -> { opener.open(zip, item, StandardCharsets.UTF_8, new char[0]); return null; });
            waitFor(() -> !busy.get());
            if (launched.get() == null || !Arrays.equals(text, Files.readAllBytes(launched.get())))
                throw new AssertionError("Temporary copy contents / default-opener dispatch");
            if (!status.get().equals(I18n.t("document.temporary"))) throw new AssertionError(status.get());
            fx(() -> { opener.open(zip, new ArchiveEngine.ArchiveItem("picture.jpg", false, jpg.length),
                    StandardCharsets.UTF_8, new char[0]); return null; });
            waitFor(() -> !busy.get());
            if (!Arrays.equals(jpg, Files.readAllBytes(launched.get())) ||
                    javax.imageio.ImageIO.read(launched.get().toFile()) == null)
                throw new AssertionError("JPEG export and viewer dispatch");
            Path first = launched.get();
            fx(() -> { opener.open(zip, new ArchiveEngine.ArchiveItem("run.exe", false, 0),
                    StandardCharsets.UTF_8, new char[0]); return null; });
            if (launched.get() != first || !status.get().equals(I18n.t("document.unsupported")))
                throw new AssertionError("Unsupported executable was dispatched");
            fx(() -> { opener.open(zip, new ArchiveEngine.ArchiveItem("missing.txt", false, 0),
                    StandardCharsets.UTF_8, new char[0]); return null; });
            waitFor(() -> !busy.get());
            if (!status.get().startsWith(I18n.t("document.failed"))) throw new AssertionError(status.get());
            fx(() -> { opener.close(); opener.open(zip, item, StandardCharsets.UTF_8, new char[0]); return null; });
            if (busy.get() || launched.get() != first) throw new AssertionError("Closed browser reopened document");
            var browserLaunch = new AtomicReference<Path>();
            ZipEntryPreview browser = fx(() -> {
                var view = new ZipEntryPreview(browserLaunch::set);
                new javafx.scene.Scene(view, 900, 600);
                view.applyCss();
                view.layout();
                view.showArchive(zip);
                return view;
            });
            try {
                waitFor(() -> {
                    try { return fx(() -> !browser.lookup("#zip-preview-progress").isVisible()); }
                    catch (Exception e) { throw new RuntimeException(e); }
                });
                fx(() -> {
                    @SuppressWarnings("unchecked") var table = (javafx.scene.control.TableView<ArchiveEngine.ArchiveItem>) browser.lookup("#zip-entry-table");
                    table.getSelectionModel().selectFirst();
                    table.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,
                            "", "", javafx.scene.input.KeyCode.ENTER, false, false, false, false));
                    if (!browser.currentPath().equals("folder/")) throw new AssertionError("Folder navigation");
                    table.getSelectionModel().selectFirst();
                    table.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,
                            "", "", javafx.scene.input.KeyCode.ENTER, false, false, false, false));
                    return null;
                });
                waitFor(() -> browserLaunch.get() != null);
                if (!Arrays.equals(text, Files.readAllBytes(browserLaunch.get()))) throw new AssertionError("Browser file dispatch");
                Path single = output.resolve("single-root.zip");
                try (var writer = new ZipOutputStream(Files.newOutputStream(single))) {
                    writer.putNextEntry(new ZipEntry("single/one.txt")); writer.write(1); writer.closeEntry();
                }
                cn.shed4329.onezip.setting.ExtractionPreferences.setOption("showRootContents", false);
                fx(() -> { browser.showArchive(single); return null; });
                waitFor(() -> { try { return fx(() -> !browser.lookup("#zip-preview-progress").isVisible()); }
                    catch (Exception error) { throw new RuntimeException(error); } });
                if (!fx(browser::currentPath).isEmpty()) throw new AssertionError("Root hiding ignored disabled setting");
                cn.shed4329.onezip.setting.ExtractionPreferences.setOption("showRootContents", true);
                fx(() -> { browser.reloadCurrentFolder(); return null; });
                waitFor(() -> { try { return fx(() -> !browser.lookup("#zip-preview-progress").isVisible()); }
                    catch (Exception error) { throw new RuntimeException(error); } });
                if (!fx(browser::currentPath).equals("single/")) throw new AssertionError("Single root was not entered");
                System.out.println("PASS single-root contents preference on/off in real archive browser");
            } finally { fx(() -> { browser.close(); return null; }); }
            System.out.println("PASS temporary text copy, async dispatch, unsupported extension, failure feedback, closed lifecycle; no windows or external apps opened");
        } finally {
            fx(() -> { opener.close(); return null; });
            Platform.exit();
        }
    }
}
