package cn.shed4329.onezip.themes.fxJava.fluent.component;

import static cn.shed4329.onezip.i18n.I18n.t;

import cn.shed4329.onezip.engine.ArchiveEngine;
import cn.shed4329.onezip.themes.fxJava.fluent.WindowChrome;

import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

/**
 * Archive browser; background listing uses the existing pure-Java readers. ZIP reads only its
 * directory.
 */
public final class ZipEntryPreview extends VBox implements AutoCloseable {
    private final ArchiveEngine engine = new ArchiveEngine();
    private final TableView<ArchiveEngine.ArchiveItem> table = new TableView<>();
    private final Label status = new Label();
    private final Label placeholder = new Label(t("archive.dropHint"));
    private final ProgressIndicator progress = new ProgressIndicator();
    private final Button back = new Button("←"), forward = new Button("→"), up = new Button("↑");
    private final HBox breadcrumbs = new HBox(2);
    private final SplitPane browser = new SplitPane();
    private final TextArea archiveComment = new TextArea();

    private record Listing(
            ArchiveDirectory directory,
            String comment,
            java.nio.charset.Charset charset,
            ArchiveWatch watch,
            Path resolvedSource,
            String fallbackStamp) {}

    private final javafx.beans.property.ReadOnlyIntegerWrapper selectionCount =
            new javafx.beans.property.ReadOnlyIntegerWrapper();
    private java.nio.charset.Charset filenameCharset = java.nio.charset.Charset.forName("IBM437");
    private boolean manualEncoding;
    private java.nio.charset.Charset activeCharset = filenameCharset;
    private char[] sessionPassword = new char[0];
    private int passwordEpoch;
    private String restorePath = "";
    private final Label selection = new Label();
    private final Button cancelOpen = new Button(t("action.cancel"));
    private final ArchiveDocumentOpener documents;
    private final Deque<ArchiveDirectory.Folder> past = new ArrayDeque<>(),
            future = new ArrayDeque<>();
    private ArchiveDirectory directory;
    private ArchiveDirectory.Folder folder;
    private final ThreadPoolExecutor loader =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(1),
                    r -> {
                        Thread t = new Thread(r, "onezip-zip-preview");
                        t.setDaemon(true);
                        return t;
                    },
                    new ThreadPoolExecutor.DiscardOldestPolicy());
    private Task<Listing> current;
    private ArchiveWatch listingWatch;
    private Path listedSource;
    private String listedStamp;
    private Task<PreparedDrag> dragTask;
    private PreparedDrag preparedDrag;
    private boolean documentBusy, dragBusy;
    private Path selected;
    private boolean closed;

    public ZipEntryPreview() {
        this(FileManager::openDocument);
    }

    private void updateCancelVisible() {
        boolean show = documentBusy || dragBusy;
        cancelOpen.setVisible(show);
        cancelOpen.setManaged(show);
    }

    ZipEntryPreview(ArchiveDocumentOpener.DocumentLauncher launcher) {
        documents =
                new ArchiveDocumentOpener(
                        status::setText,
                        value -> {
                            documentBusy = value;
                            updateCancelVisible();
                        },
                        launcher);
        setSpacing(0);
        setPadding(Insets.EMPTY);
        setId("zip-entry-preview");
        getStyleClass().add("archive-browser");
        table.setId("zip-entry-table");
        status.setId("zip-preview-status");
        progress.setId("zip-preview-progress");
        TableColumn<ArchiveEngine.ArchiveItem, ArchiveEngine.ArchiveItem> name =
                new TableColumn<>(t("column.name"));
        name.setId("archive-name");
        name.setCellValueFactory(v -> new ReadOnlyObjectWrapper<>(v.getValue()));
        name.setComparator(
                Comparator.comparing(
                        v -> visible(ArchiveDirectory.fileName(v)), String.CASE_INSENSITIVE_ORDER));
        name.setPrefWidth(480);
        name.setMinWidth(120);
        name.setCellFactory(
                column ->
                        new TableCell<>() {
                            @Override
                            protected void updateItem(
                                    ArchiveEngine.ArchiveItem value, boolean empty) {
                                super.updateItem(value, empty);
                                setText(null);
                                setGraphic(null);
                                setTooltip(null);
                                if (empty || value == null) return;
                                String text = visible(ArchiveDirectory.fileName(value));
                                setText(text);
                                setTooltip(new Tooltip(visible(value.name())));
                                setGraphic(FileIcons.view(value.name(), value.directory()));
                                setGraphicTextGap(8);
                            }
                        });
        TableColumn<ArchiveEngine.ArchiveItem, String> type = new TableColumn<>(t("column.type"));
        type.setCellValueFactory(
                v ->
                        new ReadOnlyStringWrapper(
                                FileIcons.type(v.getValue().name(), v.getValue().directory())));
        type.setPrefWidth(110);
        type.setMinWidth(85);
        TableColumn<ArchiveEngine.ArchiveItem, ArchiveEngine.ArchiveItem> size =
                new TableColumn<>(t("column.originalSize"));
        size.setId("archive-original-size");
        size.setCellValueFactory(v -> new ReadOnlyObjectWrapper<>(v.getValue()));
        size.setComparator(Comparator.comparingLong(ArchiveEngine.ArchiveItem::size));
        size.setPrefWidth(110);
        size.setMinWidth(110);
        size.setCellFactory(
                column ->
                        new TableCell<>() {
                            @Override
                            protected void updateItem(
                                    ArchiveEngine.ArchiveItem value, boolean empty) {
                                super.updateItem(value, empty);
                                setText(
                                        empty || value == null
                                                ? null
                                                : value.directory() ? "—" : size(value.size()));
                                setTooltip(
                                        empty || value == null || value.directory()
                                                ? null
                                                : new Tooltip(value.size() + " bytes"));
                            }
                        });
        table.getColumns().add(name);
        table.getColumns().add(type);
        table.getColumns().add(size);
        TableColumn<ArchiveEngine.ArchiveItem, Number> packed =
                new TableColumn<>(t("column.compressedSize"));
        packed.setId("archive-packed-size");
        packed.setPrefWidth(110);
        packed.setMinWidth(100);
        packed.setCellValueFactory(
                v -> {
                    var d = directory == null ? null : directory.details(v.getValue());
                    return new javafx.beans.property.ReadOnlyLongWrapper(
                            d == null ? -1 : d.packedSize());
                });
        packed.setCellFactory(
                c ->
                        new TableCell<>() {
                            @Override
                            protected void updateItem(Number value, boolean empty) {
                                super.updateItem(value, empty);
                                setText(
                                        empty || value == null
                                                ? null
                                                : value.longValue() < 0
                                                        ? "—"
                                                        : size(value.longValue()));
                            }
                        });
        table.getColumns().setAll(List.of(name, packed, size, type));
        addDetailColumn(
                t("column.modified"),
                155,
                d ->
                        d.modified() == null
                                ? "—"
                                : d.modified()
                                        .format(
                                                java.time.format.DateTimeFormatter.ofPattern(
                                                        "yyyy/MM/dd HH:mm:ss")));
        addDetailColumn(t("column.method"), 95, ArchiveEngine.EntryDetails::method);
        addDetailColumn(
                t("column.encryption"),
                95,
                d -> "无".equals(d.encryption()) ? t("encryption.none") : d.encryption());
        addDetailColumn("CRC32", 105, ArchiveEngine.EntryDetails::crc);

        table.setSortPolicy(
                view -> {
                    Comparator<ArchiveEngine.ArchiveItem> order =
                            Comparator.comparing(item -> !item.directory());
                    Comparator<ArchiveEngine.ArchiveItem> selected = view.getComparator();
                    if (selected == null) selected = name.getComparator();
                    FXCollections.sort(view.getItems(), order.thenComparing(selected));
                    return true;
                });
        table.setRowFactory(
                view -> {
                    TableRow<ArchiveEngine.ArchiveItem> row = new TableRow<>();
                    row.setOnMouseClicked(
                            e -> {
                                if (e.getButton() == MouseButton.PRIMARY
                                        && e.getClickCount() == 2
                                        && !row.isEmpty()) open(row.getItem());
                            });
                    return row;
                });
        table.setOnKeyPressed(
                e -> {
                    if (e.getCode() == KeyCode.ENTER) {
                        open(table.getSelectionModel().getSelectedItem());
                        e.consume();
                    } else if (e.getCode() == KeyCode.BACK_SPACE) {
                        up.fire();
                        e.consume();
                    } else if (e.isAltDown() && e.getCode() == KeyCode.LEFT) {
                        back.fire();
                        e.consume();
                    } else if (e.isAltDown() && e.getCode() == KeyCode.RIGHT) {
                        forward.fire();
                        e.consume();
                    } else if (e.isAltDown() && e.getCode() == KeyCode.UP) {
                        up.fire();
                        e.consume();
                    } else if (e.getCode() == KeyCode.F5) {
                        reloadCurrentFolder();
                        e.consume();
                    }
                });
        table.setOnDragDetected(this::dragOut);
        name.setPrefWidth(260);
        table.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        table.setPlaceholder(placeholder);
        for (var column : table.getColumns()) {
            var measure = new javafx.scene.text.Text(column.getText());
            measure.setFont(
                    javafx.scene.text.Font.font(
                            "Microsoft YaHei", javafx.scene.text.FontWeight.BOLD, 13));
            double headerWidth = Math.ceil(measure.getLayoutBounds().getWidth()) + 64;
            column.setMinWidth(Math.max(column.getMinWidth(), headerWidth));
            column.setPrefWidth(Math.max(column.getPrefWidth(), headerWidth));
        }
        table.setFixedCellSize(32);
        table.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        table.getSelectionModel()
                .getSelectedItems()
                .addListener(
                        (javafx.collections.ListChangeListener<ArchiveEngine.ArchiveItem>)
                                change -> updateSelection());
        progress.setPrefSize(18, 18);
        progress.setMaxSize(18, 18);
        busy(false);
        status.setWrapText(true);
        status.setMaxWidth(Double.MAX_VALUE);
        cancelOpen.setId("document-open-cancel");
        cancelOpen.setVisible(false);
        cancelOpen.setManaged(false);
        cancelOpen.setOnAction(
                e -> {
                    documents.cancel();
                    cancelDrag();
                });
        HBox header = new HBox(8, progress, status, selection, cancelOpen);
        HBox.setHgrow(status, Priority.ALWAYS);
        header.getStyleClass().add("archive-statusbar");
        header.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        header.visibleProperty()
                .bind(status.textProperty().isNotEmpty().or(progress.visibleProperty()));
        header.managedProperty().bind(header.visibleProperty());
        back.setId("zip-nav-back");
        forward.setId("zip-nav-forward");
        up.setId("zip-nav-up");
        breadcrumbs.setId("zip-breadcrumbs");
        back.setTooltip(new Tooltip(t("navigation.backHint")));
        forward.setTooltip(new Tooltip(t("navigation.forwardHint")));
        up.setTooltip(new Tooltip(t("navigation.upHint")));
        back.setAccessibleText(t("navigation.back"));
        forward.setAccessibleText(t("navigation.forward"));
        up.setAccessibleText(t("navigation.up"));
        back.setOnAction(
                e -> {
                    if (!past.isEmpty()) {
                        future.push(folder);
                        display(past.pop());
                    }
                });
        forward.setOnAction(
                e -> {
                    if (!future.isEmpty()) {
                        past.push(folder);
                        display(future.pop());
                    }
                });
        up.setOnAction(
                e -> {
                    if (folder != null && folder.parent() != null) navigate(folder.parent());
                });
        ScrollPane address = new ScrollPane(breadcrumbs);
        address.setFitToHeight(true);
        address.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        address.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        address.setMinWidth(0);
        HBox navigation = new HBox(4, back, forward, up, address);
        HBox.setHgrow(address, Priority.ALWAYS);
        navigation.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        navigation.getStyleClass().add("archive-addressbar");
        browser.setId("archive-browser-split");
        browser.setOrientation(javafx.geometry.Orientation.VERTICAL);
        archiveComment.setId("archive-comment-text");
        archiveComment.setEditable(false);
        archiveComment.setWrapText(true);
        archiveComment.setPromptText(t("archive.noComment"));
        VBox commentPane = new VBox(archiveComment);
        commentPane.setId("archive-comment-pane");
        commentPane.getStyleClass().add("archive-comment-pane");
        commentPane.setMinHeight(60);
        commentPane.setPrefHeight(120);
        VBox.setVgrow(archiveComment, Priority.ALWAYS);
        browser.getItems().addAll(table, commentPane);
        browser.setDividerPositions(.78);
        browser.setMinHeight(0);
        table.setMinHeight(0);
        resetNavigation();
        getChildren().addAll(navigation, browser, header);
        VBox.setVgrow(browser, Priority.ALWAYS);
    }

    public void setArchiveActions(ContextMenu actions) {
        table.setContextMenu(actions);
    }

    public void promptPassword() {
        if (selected == null) return;
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.initOwner(getScene().getWindow());
        dialog.setTitle(t("archive.passwordTitle"));
        PasswordField field = new PasswordField();
        field.setPromptText(t("archive.passwordPrompt"));
        field.setId("archive-directory-password");
        dialog.getDialogPane().setContent(field);
        dialog.getDialogPane().getButtonTypes().setAll(ButtonType.OK, ButtonType.CANCEL);
        if (WindowChrome.showAndWait(dialog).filter(ButtonType.OK::equals).isPresent()) {
            char[] password = field.getText().toCharArray();
            field.clear();
            loadArchive(selected, password);
        } else field.clear();
    }

    private void addDetailColumn(
            String title,
            double width,
            java.util.function.Function<ArchiveEngine.EntryDetails, String> value) {
        TableColumn<ArchiveEngine.ArchiveItem, String> column = new TableColumn<>(title);
        column.setPrefWidth(width);
        column.setCellValueFactory(
                v -> {
                    var d = directory == null ? null : directory.details(v.getValue());
                    String text = d == null ? "" : value.apply(d);
                    return new ReadOnlyStringWrapper(
                            text == null || text.isEmpty() ? "—" : visible(text));
                });
        table.getColumns().add(column);
    }

    public javafx.beans.property.ReadOnlyIntegerProperty selectionCountProperty() {
        return selectionCount.getReadOnlyProperty();
    }

    public List<ArchiveEngine.ArchiveItem> selectedItems() {
        return List.copyOf(table.getSelectionModel().getSelectedItems());
    }

    public String currentPath() {
        return directory == null || folder == null ? "" : directory.path(folder);
    }

    public java.nio.charset.Charset filenameCharset() {
        return activeCharset;
    }

    /** Copy of the password that successfully listed the current archive, or empty. */
    public char[] sessionPassword() {
        return sessionPassword.clone();
    }

    /** Stores a verified password for {@code archive} when it is the open preview. */
    public void rememberPassword(Path archive, char[] password) {
        if (closed || archive == null || selected == null || !archive.equals(selected)) return;
        Arrays.fill(sessionPassword, '\0');
        sessionPassword = password == null ? new char[0] : password.clone();
        passwordEpoch++;
    }

    public void reloadCurrentFolder() {
        if (selected == null) return;
        String path = currentPath();
        loadArchive(selected, sessionPassword.clone());
        restorePath = path;
    }

    public void setFilenameEncoding(String name) {
        manualEncoding = true;
        filenameCharset = java.nio.charset.Charset.forName(name);
        reloadCurrentFolder();
    }

    private void updateRows() {
        table.getSelectionModel().clearSelection();
        table.getItems().setAll(folder.children());
        table.sort();
        long folders =
                table.getItems().stream().filter(ArchiveEngine.ArchiveItem::directory).count();
        status.setText(
                cn.shed4329.onezip.i18n.I18n.format(
                        "archive.summary",
                        table.getItems().size(),
                        table.getItems().size() - folders,
                        folders));
    }

    private void updateSelection() {
        int count = table.getSelectionModel().getSelectedItems().size();
        selectionCount.set(count);
        selection.setText(
                count == 0 ? "" : cn.shed4329.onezip.i18n.I18n.format("archive.selection", count));
    }

    /** Called on the FX thread by both the file chooser and drag/drop selection. */
    public void showArchive(Path archive) {
        manualEncoding = false;
        loadArchive(archive, new char[0]);
    }

    private void loadArchive(Path archive, char[] password) {
        if (closed) {
            Arrays.fill(password, '\0');
            return;
        }
        documents.reset();
        resetDrag();
        replaceListingWatch(null);
        listedSource = null;
        listedStamp = null;
        Arrays.fill(sessionPassword, '\0');
        sessionPassword = password.clone();
        int loadEpoch = ++passwordEpoch;
        restorePath = "";
        if (current != null) current.cancel(true);
        current = null;
        loader.getQueue().clear();
        busy(false);
        table.getItems().clear();
        resetNavigation();
        selected = archive;
        boolean readable =
                archive != null
                        && archive.getFileName() != null
                        && ArchiveEngine.readableName(archive.getFileName().toString());
        if (!readable) {
            status.setText("");
            placeholder.setText(t("archive.dropHint"));
            Arrays.fill(password, '\0');
            return;
        }
        status.setText(t("archive.readingDirectory"));
        placeholder.setText(t("archive.reading"));
        busy(true);
        Path source = archive;
        boolean automatic = !manualEncoding;
        java.nio.charset.Charset fallback = filenameCharset;
        var producedWatch = new java.util.concurrent.atomic.AtomicReference<ArchiveWatch>();
        Task<Listing> task =
                new Task<>() {
                    @Override
                    protected Listing call() throws Exception {
                        ArchiveWatch watch = null;
                        try {
                            try {
                                watch = ArchiveWatch.start(source, this::isCancelled);
                                producedWatch.set(watch);
                            } catch (java.io.IOException unwatchable) {
                                // Browsing stays functional even when directory watching is denied.
                                watch = null;
                            }
                            String fallbackStamp =
                                    watch == null
                                            ? cn.shed4329.onezip.engine.ArchiveEntryExport
                                                    .contentStamp(source, this::isCancelled)
                                            : null;
                            Path snapshot =
                                    cn.shed4329.onezip.engine.ArchiveEntryExport.resolveArchive(
                                            source, this::isCancelled);
                            java.nio.charset.Charset encoding =
                                    automatic
                                            ? cn.shed4329.onezip.engine.ZipFilenameEncoding.detect(
                                                    snapshot,
                                                    fallback,
                                                    cn.shed4329.onezip.setting.ExtractionPreferences
                                                            .macCharset(),
                                                    cn.shed4329.onezip.setting.ExtractionPreferences
                                                            .unixUtf8(),
                                                    this::isCancelled)
                                            : fallback;
                            var result =
                                    engine.listArchive(
                                            snapshot, password, this::isCancelled, encoding);
                            if (isCancelled()) {
                                closeWatch(producedWatch);
                                return null;
                            }
                            return new Listing(
                                    ArchiveDirectory.fromDetails(
                                            result.entries(), this::isCancelled),
                                    result.comment(),
                                    encoding,
                                    watch,
                                    snapshot,
                                    fallbackStamp);
                        } catch (Exception failure) {
                            closeWatch(producedWatch);
                            throw failure;
                        } finally {
                            Arrays.fill(password, '\0');
                        }
                    }

                    @Override
                    protected void cancelled() {
                        closeWatch(producedWatch);
                    }
                };
        current = task;
        task.setOnSucceeded(
                e -> {
                    if (closed || current != task) {
                        closeWatch(producedWatch);
                        return;
                    }
                    busy(false);
                    replaceListingWatch(producedWatch.getAndSet(null));
                    listedSource = task.getValue().resolvedSource();
                    listedStamp = task.getValue().fallbackStamp();
                    activeCharset = task.getValue().charset();
                    directory = task.getValue().directory();
                    archiveComment.setText(task.getValue().comment());
                    var target = directory.root();
                    if (restorePath.isEmpty()
                            && cn.shed4329.onezip.setting.ExtractionPreferences.showRootContents()
                            && target.children().size() == 1
                            && target.children().getFirst().directory())
                        target = directory.folder(target.children().getFirst());
                    for (String part : restorePath.split("/")) {
                        if (part.isEmpty()) continue;
                        ArchiveDirectory.Folder match = null;
                        for (var child : target.folders())
                            if (child.label().equals(part)) {
                                match = child;
                                break;
                            }
                        if (match == null) break;
                        target = match;
                    }
                    display(target);
                    restorePath = "";
                });
        task.setOnFailed(
                e -> {
                    closeWatch(producedWatch);
                    if (closed || current != task) return;
                    busy(false);
                    Throwable error = task.getException();
                    if (passwordEpoch == loadEpoch
                            && cn.shed4329.onezip.engine.ArchivePasswordException.find(error)
                                    != null) {
                        Arrays.fill(sessionPassword, '\0');
                        sessionPassword = new char[0];
                    }
                    String message = error.getMessage();
                    status.setText(
                            (source.toString().toLowerCase(Locale.ROOT).endsWith(".zip")
                                            ? t("archive.zipReadErrorPrefix")
                                            : t("archive.readErrorPrefix"))
                                    + visible(
                                            message == null
                                                    ? error.getClass().getSimpleName()
                                                    : message));
                    placeholder.setText(t("archive.passwordHint"));
                });
        task.setOnCancelled(e -> closeWatch(producedWatch));
        loader.execute(task);
    }

    private void replaceListingWatch(ArchiveWatch next) {
        if (listingWatch != null && listingWatch != next) listingWatch.close();
        listingWatch = next;
    }

    private static void closeWatch(java.util.concurrent.atomic.AtomicReference<ArchiveWatch> ref) {
        ArchiveWatch watch = ref.getAndSet(null);
        if (watch != null) watch.close();
    }

    private void resetNavigation() {
        directory = null;
        folder = null;
        past.clear();
        future.clear();
        breadcrumbs.getChildren().clear();
        archiveComment.clear();
        selectionCount.set(0);
        selection.setText("");
        status.setTooltip(null);
        back.setDisable(true);
        forward.setDisable(true);
        up.setDisable(true);
    }

    private static final long DRAG_LIMIT = 64L * 1024 * 1024;
    private static final int DRAG_FILES = 50;

    /**
     * Non-blocking filesystem watcher over an archive (all volume members plus their resolved
     * {@link Path#toRealPath} targets). Safe to poll on the FX Application Thread in O(1) without
     * reading archive payloads.
     */
    static final class ArchiveWatch implements AutoCloseable {
        private final List<Path> members;
        private final List<String> memberMetadata;
        private final java.nio.file.WatchService watcher;
        private final Map<java.nio.file.WatchKey, Set<String>> watchedKeys;
        private boolean invalidated;

        private ArchiveWatch(
                List<Path> members,
                List<String> memberMetadata,
                java.nio.file.WatchService watcher,
                Map<java.nio.file.WatchKey, Set<String>> watchedKeys) {
            this.members = List.copyOf(members);
            this.memberMetadata = List.copyOf(memberMetadata);
            this.watcher = watcher;
            this.watchedKeys = watchedKeys;
        }

        static ArchiveWatch start(
                Path archive, java.util.function.BooleanSupplier cancelled)
                throws java.io.IOException {
            List<Path> members =
                    cn.shed4329.onezip.engine.ArchiveEntryExport.archiveMembers(archive, cancelled);
            if (members.isEmpty()) throw new java.io.IOException("Archive file no longer exists");
            Map<Path, Set<String>> directories = new LinkedHashMap<>();
            List<Path> tracked = new ArrayList<>();
            for (Path m : members) {
                Path normalized = m.toAbsolutePath().normalize();
                addWatchTarget(directories, tracked, normalized);
                Path real = normalized.toRealPath();
                if (!real.equals(normalized)) addWatchTarget(directories, tracked, real);
            }
            java.nio.file.WatchService watcher = null;
            Map<java.nio.file.WatchKey, Set<String>> keys = new LinkedHashMap<>();
            try {
                if (!directories.isEmpty()) {
                    watcher =
                            directories
                                    .keySet()
                                    .iterator()
                                    .next()
                                    .getFileSystem()
                                    .newWatchService();
                    for (var entry : directories.entrySet()) {
                        java.nio.file.WatchKey key =
                                entry.getKey()
                                        .register(
                                                watcher,
                                                java.nio.file.StandardWatchEventKinds.ENTRY_CREATE,
                                                java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY,
                                                java.nio.file.StandardWatchEventKinds.ENTRY_DELETE);
                        // Two paths can alias the same physical directory (e.g. a directory
                        // symlink), returning the same WatchKey; merge names instead of
                        // overwriting.
                        keys.computeIfAbsent(key, k -> new HashSet<>()).addAll(entry.getValue());
                    }
                }
                List<String> metadata = snapshotMetadata(tracked);
                return new ArchiveWatch(tracked, metadata, watcher, keys);
            } catch (java.io.IOException | RuntimeException | Error failure) {
                if (watcher != null) {
                    try {
                        watcher.close();
                    } catch (java.io.IOException cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                }
                throw failure;
            }
        }

        private static void addWatchTarget(
                Map<Path, Set<String>> directories, List<Path> tracked, Path file) {
            tracked.add(file);
            Path parent = file.getParent();
            if (parent != null
                    && java.nio.file.Files.isDirectory(parent)
                    && file.getFileName() != null)
                directories
                        .computeIfAbsent(parent, k -> new HashSet<>())
                        .add(file.getFileName().toString().toLowerCase(Locale.ROOT));
        }

        private static List<String> snapshotMetadata(List<Path> members) throws java.io.IOException {
            List<String> meta = new ArrayList<>(members.size());
            for (Path m : members) {
                if (!java.nio.file.Files.isRegularFile(m))
                    throw new java.io.IOException("Archive member missing: " + m.getFileName());
                meta.add(
                        java.nio.file.Files.size(m)
                                + "|"
                                + java.nio.file.Files.getLastModifiedTime(m).toMillis());
            }
            return meta;
        }

        synchronized boolean isUnchanged() {
            if (invalidated || watcher == null || watchedKeys.isEmpty()) {
                invalidated = true;
                return false;
            }
            while (watcher.poll() != null) {}
            for (var entry : watchedKeys.entrySet()) {
                java.nio.file.WatchKey key = entry.getKey();
                Set<String> namesInDir = entry.getValue();
                if (!key.isValid()) {
                    invalidated = true;
                    return false;
                }
                for (java.nio.file.WatchEvent<?> event : key.pollEvents()) {
                    if (event.kind() == java.nio.file.StandardWatchEventKinds.OVERFLOW) {
                        invalidated = true;
                        return false;
                    }
                    if (event.context() instanceof Path changed && changed.getFileName() != null) {
                        if (namesInDir.contains(
                                changed.getFileName().toString().toLowerCase(Locale.ROOT))) {
                            invalidated = true;
                            return false;
                        }
                    }
                }
                if (!key.reset()) {
                    invalidated = true;
                    return false;
                }
            }
            try {
                if (!memberMetadata.equals(snapshotMetadata(members))) {
                    invalidated = true;
                    return false;
                }
            } catch (java.io.IOException unreadable) {
                invalidated = true;
                return false;
            }
            return true;
        }

        @Override
        public synchronized void close() {
            invalidated = true;
            if (watcher != null) {
                try {
                    watcher.close();
                } catch (java.io.IOException ignored) {
                }
            }
        }
    }

    /**
     * Prepared temporary files for drag-out, guarded by a non-blocking {@link ArchiveWatch}
     * registered before export so {@code DRAG_DETECTED} never reads archive payloads on the FX
     * thread. Undelivered batches are deleted immediately when replaced, reset or closed; delivered
     * batches close their watcher and stay alive until JVM exit so external drop targets can finish
     * copying them.
     */
    static final class PreparedDrag {
        private final Path archive;
        private final ArchiveWatch watch;
        private final List<String> names;
        private final Path root;
        private final List<java.io.File> files;
        private boolean delivered;

        private PreparedDrag(
                Path archive,
                ArchiveWatch watch,
                List<String> names,
                Path root,
                List<java.io.File> files) {
            this.archive = archive;
            this.watch = watch;
            this.names = List.copyOf(names);
            this.root = root;
            this.files = List.copyOf(files);
        }

        /** Prepares a verified drag-out batch on a background thread and watches all members. */
        static PreparedDrag prepare(
                Path archive,
                List<ArchiveEngine.ArchiveItem> items,
                Path root,
                java.nio.charset.Charset charset,
                char[] password,
                java.util.function.BooleanSupplier cancelled,
                long limit)
                throws java.io.IOException {
            return prepare(
                    archive,
                    items,
                    root,
                    charset,
                    password,
                    cancelled,
                    limit,
                    (java.util.function.BooleanSupplier) null);
        }

        static PreparedDrag prepare(
                Path archive,
                List<ArchiveEngine.ArchiveItem> items,
                Path suppliedRoot,
                java.nio.charset.Charset charset,
                char[] password,
                java.util.function.BooleanSupplier cancelled,
                long limit,
                ArchiveWatch listingWatch)
                throws java.io.IOException {
            return prepare(
                    archive,
                    items,
                    suppliedRoot,
                    charset,
                    password,
                    cancelled,
                    limit,
                    listingWatch == null ? null : listingWatch::isUnchanged);
        }

        static PreparedDrag prepare(
                Path archive,
                List<ArchiveEngine.ArchiveItem> items,
                Path suppliedRoot,
                java.nio.charset.Charset charset,
                char[] password,
                java.util.function.BooleanSupplier cancelled,
                long limit,
                java.util.function.BooleanSupplier listingUnchanged)
                throws java.io.IOException {
            if (listingUnchanged != null && !listingUnchanged.getAsBoolean())
                throw new java.io.IOException("Archive changed; reopen its file list");
            ArchiveWatch watch = ArchiveWatch.start(archive, cancelled);
            Path root = suppliedRoot;
            List<java.io.File> files = null;
            try {
                if (root == null) root = java.nio.file.Files.createTempDirectory("onezip-drag-");
                files = exportBatch(archive, items, root, charset, password, cancelled, limit);
                List<String> names = items.stream().map(ArchiveEngine.ArchiveItem::name).toList();
                PreparedDrag batch = new PreparedDrag(archive, watch, names, root, files);
                if (listingUnchanged != null && !listingUnchanged.getAsBoolean()) {
                    batch.deleteQuietly();
                    throw new java.io.IOException("Archive changed; reopen its file list");
                }
                return batch;
            } catch (java.io.IOException | RuntimeException | Error failure) {
                watch.close();
                if (root != null && files == null) {
                    try {
                        java.nio.file.Files.deleteIfExists(root);
                    } catch (java.io.IOException cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                }
                throw failure;
            }
        }

        List<java.io.File> files() {
            return files;
        }

        void markDelivered() {
            delivered = true;
            watch.close();
        }

        /** Non-blocking O(1) freshness check safe to call on the FX Application Thread. */
        boolean matches(Path currentArchive, List<String> currentNames) {
            return !delivered
                    && archive.equals(currentArchive)
                    && names.equals(currentNames)
                    && files.stream().allMatch(java.io.File::isFile)
                    && watch.isUnchanged();
        }

        void deleteIfUndelivered() {
            watch.close();
            if (!delivered) deleteQuietly();
        }

        void deleteQuietly() {
            watch.close();
            for (int i = files.size() - 1; i >= 0; i--) {
                Path file = files.get(i).toPath();
                try {
                    java.nio.file.Files.deleteIfExists(file);
                    if (file.getParent() != null && !file.getParent().equals(root))
                        java.nio.file.Files.deleteIfExists(file.getParent());
                } catch (java.io.IOException ignored) {
                }
            }
            try {
                java.nio.file.Files.deleteIfExists(root);
            } catch (java.io.IOException ignored) {
            }
        }
    }

    private void replacePreparedDrag(PreparedDrag next) {
        if (preparedDrag != null && preparedDrag != next) preparedDrag.deleteIfUndelivered();
        preparedDrag = next;
    }

    private static void dispose(java.util.concurrent.atomic.AtomicReference<PreparedDrag> holder) {
        PreparedDrag batch = holder.getAndSet(null);
        if (batch != null) batch.deleteQuietly();
    }

    /**
     * Exports a batch of archive files into numbered subdirectories of {@code root}. Volume sets
     * are resolved once for the entire batch. On any error or cancellation before the whole batch
     * completes, every file and directory created here (as well as {@code root}) is removed
     * immediately.
     */
    static List<java.io.File> exportBatch(
            Path archive,
            List<ArchiveEngine.ArchiveItem> items,
            Path root,
            java.nio.charset.Charset charset,
            char[] password,
            java.util.function.BooleanSupplier cancelled,
            long limit)
            throws java.io.IOException {
        List<Path> createdFiles = new ArrayList<>();
        List<Path> createdFolders = new ArrayList<>();
        List<java.io.File> result = new ArrayList<>();
        try {
            Path resolved =
                    cn.shed4329.onezip.engine.ArchiveEntryExport.resolveArchive(archive, cancelled);
            for (ArchiveEngine.ArchiveItem item : items) {
                if (cancelled != null && cancelled.getAsBoolean())
                    throw new java.io.IOException("已取消");
                Path folder = root.resolve(Integer.toString(result.size()));
                Path file =
                        cn.shed4329.onezip.engine.ArchiveEntryExport.export(
                                resolved, item, folder, charset, password, cancelled, limit);
                createdFolders.add(folder);
                createdFiles.add(file);
                result.add(file.toFile());
            }
            if (cancelled != null && cancelled.getAsBoolean())
                throw new java.io.IOException("已取消");
            // JVM deletes in reverse registration order: files, folders, then root.
            root.toFile().deleteOnExit();
            for (int i = 0; i < createdFolders.size(); i++) {
                createdFolders.get(i).toFile().deleteOnExit();
                createdFiles.get(i).toFile().deleteOnExit();
            }
            return List.copyOf(result);
        } catch (java.io.IOException | RuntimeException | Error failure) {
            for (int i = createdFiles.size() - 1; i >= 0; i--) {
                try {
                    java.nio.file.Files.deleteIfExists(createdFiles.get(i));
                    java.nio.file.Files.deleteIfExists(createdFolders.get(i));
                } catch (java.io.IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            try {
                java.nio.file.Files.deleteIfExists(root);
            } catch (java.io.IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /**
     * Dragging selected files out of the table: if the selection has already been prepared in the
     * background for the current archive content, hand the temporary copies to the Dragboard
     * immediately; otherwise start a cancellable background export so the FX thread never blocks on
     * solid archives.
     */
    private void dragOut(javafx.scene.input.MouseEvent event) {
        if (closed || selected == null || directory == null || !event.isPrimaryButtonDown()) return;
        List<ArchiveEngine.ArchiveItem> items = selectedItems();
        if (items.isEmpty()) return;
        long total = 0;
        for (ArchiveEngine.ArchiveItem item : items) {
            total += Math.max(0, item.size());
            if (item.directory() || items.size() > DRAG_FILES || total > DRAG_LIMIT) {
                status.setText(t("archive.dragUnsupported"));
                event.consume();
                return;
            }
        }
        if (listingWatch != null && !listingWatch.isUnchanged()) {
            resetDrag();
            reloadCurrentFolder();
            event.consume();
            return;
        }
        List<String> names = items.stream().map(ArchiveEngine.ArchiveItem::name).toList();
        if (preparedDrag != null && preparedDrag.matches(selected, names)) {
            javafx.scene.input.Dragboard board =
                    table.startDragAndDrop(javafx.scene.input.TransferMode.COPY);
            javafx.scene.input.ClipboardContent content =
                    new javafx.scene.input.ClipboardContent();
            content.putFiles(preparedDrag.files());
            board.setContent(content);
            preparedDrag.markDelivered();
            replacePreparedDrag(null);
            event.consume();
            return;
        }
        if (dragTask != null) {
            event.consume();
            return;
        }
        Path archive = selected;
        java.util.function.BooleanSupplier listingCheck =
                listingFreshness(archive, listingWatch, listedStamp);
        java.nio.charset.Charset charset = activeCharset;
        char[] owned = sessionPassword.clone();
        var produced = new java.util.concurrent.atomic.AtomicReference<PreparedDrag>();
        Task<PreparedDrag> task =
                new Task<>() {
                    @Override
                    protected PreparedDrag call() throws Exception {
                        char[] secret;
                        synchronized (owned) {
                            secret = owned.clone();
                            Arrays.fill(owned, '\0');
                        }
                        try {
                            PreparedDrag batch =
                                    PreparedDrag.prepare(
                                            archive,
                                            items,
                                            null,
                                            charset,
                                            secret,
                                            this::isCancelled,
                                            DRAG_LIMIT,
                                            listingCheck);
                            produced.set(batch);
                            if (isCancelled()) {
                                dispose(produced);
                                return null;
                            }
                            return batch;
                        } finally {
                            Arrays.fill(secret, '\0');
                        }
                    }

                    @Override
                    protected void cancelled() {
                        synchronized (owned) {
                            Arrays.fill(owned, '\0');
                        }
                        dispose(produced);
                    }
                };
        dragTask = task;
        dragBusy = true;
        updateCancelVisible();
        status.setText(t("archive.dragPreparing"));
        task.setOnSucceeded(
                e -> {
                    if (dragTask != task || closed) {
                        dispose(produced);
                        return;
                    }
                    dragTask = null;
                    dragBusy = false;
                    updateCancelVisible();
                    replacePreparedDrag(produced.getAndSet(null));
                    if (preparedDrag != null) status.setText(t("archive.dragReady"));
                });
        task.setOnFailed(
                e -> {
                    dispose(produced);
                    if (dragTask != task || closed) return;
                    dragTask = null;
                    dragBusy = false;
                    updateCancelVisible();
                    status.setText(
                            t("document.failed")
                                    + Objects.toString(task.getException().getMessage(), ""));
                });
        task.setOnCancelled(
                e -> {
                    dispose(produced);
                    if (dragTask != task || closed) return;
                    dragTask = null;
                    dragBusy = false;
                    updateCancelVisible();
                    status.setText(t("document.cancelled"));
                });
        Thread.ofPlatform().daemon().name("onezip-drag-export").start(task);
        event.consume();
    }

    private void cancelDrag() {
        if (dragTask != null) dragTask.cancel(true);
    }

    private void resetDrag() {
        cancelDrag();
        dragTask = null;
        dragBusy = false;
        updateCancelVisible();
        replacePreparedDrag(null);
    }

    /**
     * Background-safe freshness predicate for a listed archive: uses the {@link ArchiveWatch} when
     * available, or falls back to verifying the full content stamp recorded during listing (never
     * returning an unconditional {@code true}).
     */
    static java.util.function.BooleanSupplier listingFreshness(
            Path originalArchive, ArchiveWatch watch, String fallbackStamp) {
        if (watch != null) return watch::isUnchanged;
        if (fallbackStamp == null || fallbackStamp.isEmpty()) return () -> false;
        return () -> {
            try {
                return fallbackStamp.equals(
                        cn.shed4329.onezip.engine.ArchiveEntryExport.contentStamp(
                                originalArchive, null));
            } catch (java.io.IOException unreadable) {
                return false;
            }
        };
    }

    private void open(ArchiveEngine.ArchiveItem item) {
        if (directory != null && item != null) {
            var next = directory.folder(item);
            if (next != null) navigate(next);
            else if (!item.directory() && selected != null) {
                if (listingWatch != null && !listingWatch.isUnchanged()) {
                    reloadCurrentFolder();
                    return;
                }
                Path source = listedSource != null ? listedSource : selected;
                documents.open(
                        source,
                        item,
                        activeCharset,
                        sessionPassword,
                        listingFreshness(selected, listingWatch, listedStamp));
            }
        }
    }

    private void navigate(ArchiveDirectory.Folder next) {
        if (next == folder) return;
        if (folder != null) past.push(folder);
        future.clear();
        display(next);
    }

    private void display(ArchiveDirectory.Folder next) {
        folder = next;
        updateRows();
        table.scrollTo(0);

        placeholder.setText(t("archive.emptyFolder"));
        status.setTooltip(
                new Tooltip(
                        t("archive.recordsPrefix")
                                + directory.entryCount()
                                + t("archive.recordsSuffix")));
        back.setDisable(past.isEmpty());
        forward.setDisable(future.isEmpty());
        up.setDisable(next.parent() == null);
        breadcrumbs.getChildren().clear();
        Deque<ArchiveDirectory.Folder> chain = new ArrayDeque<>();
        for (var node = next; node != null; node = node.parent()) chain.push(node);
        while (!chain.isEmpty()) {
            var node = chain.pop();
            Button link =
                    new Button(
                            node.parent() == null ? t("navigation.root") : visible(node.label()));
            link.setOnAction(e -> navigate(node));
            link.setDisable(node == next);
            breadcrumbs.getChildren().add(link);
            if (!chain.isEmpty()) breadcrumbs.getChildren().add(new Label("›"));
        }
    }

    private void busy(boolean value) {
        progress.setVisible(value);
        progress.setManaged(value);
    }

    private static String size(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KiB", "MiB", "GiB", "TiB", "PiB", "EiB"};
        double n = bytes / 1024.0;
        int i = 0;
        while (n >= 1024 && i < units.length - 1) {
            n /= 1024;
            i++;
        }
        return String.format(Locale.ROOT, "%.1f %s", n, units[i]);
    }

    private static String visible(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (Character.isISOControl(c))
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.toString();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        documents.close();
        resetDrag();
        replaceListingWatch(null);
        if (current != null) current.cancel(true);
        current = null;
        loader.shutdownNow();
        Arrays.fill(sessionPassword, '\0');
    }
}
