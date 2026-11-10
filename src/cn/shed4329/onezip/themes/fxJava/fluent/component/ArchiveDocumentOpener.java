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
    private static final Set<String> EXTENSIONS =
            Set.of(
                    "txt",
                    "md",
                    "log",
                    "csv",
                    "json",
                    "xml",
                    "yaml",
                    "yml",
                    "ini",
                    "properties",
                    "jpg",
                    "jpeg",
                    "png",
                    "gif",
                    "bmp",
                    "webp",
                    "tif",
                    "tiff",
                    "ico");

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

    static boolean supported(String name) {
        int dot = name.lastIndexOf('.');
        return dot >= 0 && EXTENSIONS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    void open(Path archive, ArchiveEngine.ArchiveItem item, Charset charset, char[] password) {
        if (closed || current != null) return;
        if (!supported(item.name())) {
            status.accept(t("document.unsupported"));
            return;
        }
        if (item.size() > 128L * 1024 * 1024) {
            status.accept(t("document.tooLarge"));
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
