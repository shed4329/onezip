package cn.shed4329.onezip.themes.fxJava.fluent.component;

import static cn.shed4329.onezip.i18n.I18n.t;

import cn.shed4329.onezip.engine.ArchiveEngine;
import cn.shed4329.onezip.engine.ArchiveEntryExport;

import javafx.concurrent.Task;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/**
 * Opens bounded, temporary document copies. Edits never replace archive contents. FX-thread owner.
 */
final class ArchiveDocumentOpener implements AutoCloseable {
    /** Types that run code when opened by the shell; these must be extracted deliberately. */
    private static final Set<String> BLOCKED_EXTENSIONS =
            Set.of(
                    "exe", "com", "scr", "pif", "bat", "cmd", "ps1", "psm1", "psd1", "vbs", "vbe",
                    "js", "jse", "wsf", "wsh", "hta", "lnk", "url", "scf", "msi", "msp", "msix",
                    "appx", "reg", "inf", "cpl", "dll", "sys", "jar", "application", "gadget",
                    "sh", "command", "app", "py", "pyw", "pyc");

    @FunctionalInterface
    interface DocumentLauncher {
        void open(Path path) throws IOException;
    }

    private final Consumer<String> status;
    private final Consumer<Boolean> busy;
    private final DocumentLauncher launcher;
    private Task<Path> current;
    private boolean closed;

    ArchiveDocumentOpener(Consumer<String> status, Consumer<Boolean> busy) {
        this(status, busy, FileManager::openDocument);
    }

    ArchiveDocumentOpener(
            Consumer<String> status, Consumer<Boolean> busy, DocumentLauncher launcher) {
        this.status = status;
        this.busy = busy;
        this.launcher = launcher;
    }

    /** Any file with a non-executable extension opens in the system default application. */
    static boolean supported(String name) {
        String leaf = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        // Windows ignores trailing dots and spaces, so "run.bat. " still launches a batch file.
        int end = leaf.length();
        while (end > 0 && (leaf.charAt(end - 1) == '.' || leaf.charAt(end - 1) == ' ')) end--;
        leaf = leaf.substring(0, end);
        int dot = leaf.lastIndexOf('.');
        if (dot <= 0 || dot == leaf.length() - 1) return false;
        return !BLOCKED_EXTENSIONS.contains(leaf.substring(dot + 1).toLowerCase(Locale.ROOT));
    }
    void open(Path archive, ArchiveEngine.ArchiveItem item, Charset charset, char[] password) {
        open(archive, item, charset, password, () -> true);
    }

    void open(
            Path archive,
            ArchiveEngine.ArchiveItem item,
            Charset charset,
            char[] password,
            java.util.function.BooleanSupplier unchanged) {
        if (closed || current != null) return;
        if (!supported(item.name())) {
            status.accept(t("document.unsupported"));
            return;
        }
        if (item.size() > 128L * 1024 * 1024) {
            status.accept(t("document.tooLarge"));
            return;
        }
        if (unchanged != null && !unchanged.getAsBoolean()) {
            status.accept(t("document.failed") + "Archive changed; reopen its file list");
            return;
        }
        char[] owned = password.clone();
        Task<Path> task =
                new Task<>() {
                    @Override
                    protected Path call() throws Exception {
                        char[] secret;
                        synchronized (owned) {
                            secret = owned.clone();
                            Arrays.fill(owned, '\0');
                        }
                        Path file = null;
                        try {
                            if (unchanged != null && !unchanged.getAsBoolean())
                                throw new IOException("Archive changed; reopen its file list");
                            Path target =
                                    Path.of(System.getProperty("java.io.tmpdir"))
                                            .resolve("onezip-open-" + UUID.randomUUID());
                            file =
                                    ArchiveEntryExport.export(
                                            archive,
                                            item,
                                            target,
                                            charset,
                                            secret,
                                            this::isCancelled,
                                            128L * 1024 * 1024);
                            if (unchanged != null && !unchanged.getAsBoolean())
                                throw new IOException("Archive changed; reopen its file list");
                            // JVM deletes in reverse registration order. Register only our own two
                            // paths.
                            target.toFile().deleteOnExit();
                            file.toFile().deleteOnExit();
                            if (isCancelled()) {
                                Files.deleteIfExists(file);
                                Files.deleteIfExists(target);
                                return null;
                            }
                            launcher.open(file);
                            return file;
                        } catch (Exception failure) {
                            if (file != null) {
                                try {
                                    Files.deleteIfExists(file);
                                    Files.deleteIfExists(file.getParent());
                                } catch (IOException cleanup) {
                                    failure.addSuppressed(cleanup);
                                }
                            }
                            throw failure;
                        } finally {
                            Arrays.fill(secret, '\0');
                        }
                    }

                    @Override
                    protected void cancelled() {
                        synchronized (owned) {
                            Arrays.fill(owned, '\0');
                        }
                    }
                };
        current = task;
        busy.accept(true);
        status.accept(t("document.opening"));
        task.setOnSucceeded(e -> finish(task, t("document.temporary")));
        task.setOnFailed(
                e ->
                        finish(
                                task,
                                t("document.failed")
                                        + Objects.toString(task.getException().getMessage(), "")));
        task.setOnCancelled(e -> finish(task, t("document.cancelled")));
        Thread.ofPlatform().daemon().name("onezip-open-document").start(task);
    }

    private void finish(Task<Path> task, String message) {
        if (current != task || closed) return;
        current = null;
        busy.accept(false);
        status.accept(message);
    }

    void cancel() {
        if (current != null) current.cancel(true);
    }

    /** Cancels a request whose archive has changed; queued callbacks cannot update the new view. */
    void reset() {
        cancel();
        current = null;
        busy.accept(false);
    }

    @Override
    public void close() {
        reset();
        closed = true;
    }
}
