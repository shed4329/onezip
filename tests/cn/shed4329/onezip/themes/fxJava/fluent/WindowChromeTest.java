package cn.shed4329.onezip.themes.fxJava.fluent;

import static org.junit.jupiter.api.Assertions.*;

import javafx.application.Platform;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Desktop check that macOS keeps native decorations and other platforms keep Fluent chrome. */
class WindowChromeTest {
    private static <T> T fx(Callable<T> operation) throws Exception {
        FutureTask<T> future = new FutureTask<>(operation);
        Platform.runLater(future);
        return future.get(20, TimeUnit.SECONDS);
    }

    private static boolean mac() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    }

    private static void assertChrome(Stage stage, boolean dialog) {
        stage.getScene().getRoot().applyCss();
        stage.getScene().getRoot().layout();
        if (mac()) {
            assertEquals(StageStyle.DECORATED, stage.getStyle());
            assertNull(stage.getScene().lookup("#window-controls"));
            assertNull(stage.getScene().lookup("#window-close"));
            assertNull(stage.getScene().lookup("#window-resize"));
            assertFalse(stage.getScene().getRoot().getStyleClass().contains("onezip-chrome"));
        } else {
            assertEquals(StageStyle.UNDECORATED, stage.getStyle());
            assertNotNull(stage.getScene().lookup("#window-controls"));
            assertNotNull(stage.getScene().lookup("#window-close"));
            if (!dialog) assertNotNull(stage.getScene().lookup("#window-resize"));
        }
    }

    private static Stage ownedWindow(Stage main, String lookupId) {
        return (Stage)
                Window.getWindows().stream()
                        .filter(
                                w ->
                                        w instanceof Stage other
                                                && other != main
                                                && other.getScene() != null
                                                && other.getScene().lookup(lookupId) != null)
                        .findFirst()
                        .orElseThrow();
    }

    @Test
    void windowsUsePlatformChrome() throws Exception {
        Path root = Path.of("target/window-chrome").toAbsolutePath();
        Files.createDirectories(root);
        Path input = Files.writeString(root.resolve("chrome.txt"), "chrome\n");
        if (System.getProperty("onezip.settings.dir") == null)
            System.setProperty("onezip.settings.dir", root.resolve("settings").toString());
        if (System.getProperty("onezip.settings.legacy-dir") == null)
            System.setProperty(
                    "onezip.settings.legacy-dir", root.resolve("empty-legacy").toString());
        CountDownLatch started = new CountDownLatch(1);
        Platform.startup(
                () -> {
                    Platform.setImplicitExit(false);
                    started.countDown();
                });
        assertTrue(started.await(15, TimeUnit.SECONDS));
        try {
            Stage main =
                    fx(
                            () -> {
                                MainApplication app = new MainApplication();
                                Stage stage = new Stage();
                                app.start(stage);
                                assertChrome(stage, false);
                                ((Button) stage.getScene().lookup("#home-settings")).fire();
                                Stage settings = ownedWindow(stage, "#settings-personalize");
                                assertChrome(settings, false);
                                var settingsCaption =
                                        (Region) settings.getScene().lookup(".settings-caption");
                                assertNotNull(settingsCaption);
                                assertEquals(
                                        mac() ? 0 : 138,
                                        settingsCaption.getPadding().getRight(),
                                        0.01);
                                settings.hide();
                                ((Button) stage.getScene().lookup("#home-about")).fire();
                                Stage about = ownedWindow(stage, "#settings-about-onezip");
                                assertChrome(about, false);
                                about.hide();
                                cn.shed4329.onezip.themes.fxJava.fluent.component.ArchiveDialogs
                                        .showCompression(stage, List.of(input), ThemeManager.isDark());
                                Stage compression = ownedWindow(stage, "#archive-start");
                                assertChrome(compression, false);
                                compression.hide();
                                return stage;
                            });
            fx(
                    () -> {
                        Alert alert = new Alert(Alert.AlertType.INFORMATION, "chrome");
                        alert.initOwner(main);
                        alert.getButtonTypes().setAll(ButtonType.OK);
                        WindowChrome.prepare(alert);
                        Stage dialog = (Stage) alert.getDialogPane().getScene().getWindow();
                        assertChrome(dialog, true);
                        if (mac()) assertNotNull(alert.getDialogPane().getContentText());
                        else assertNull(alert.getDialogPane().getHeaderText());
                        alert.close();
                        return null;
                    });
            fx(
                    () -> {
                        Stage progress =
                                cn.shed4329.onezip.themes.fxJava.fluent.component.ArchiveDialogs
                                        .showProgress(
                                                main,
                                                new javafx.concurrent.Task<Path>() {
                                                    @Override
                                                    protected Path call() {
                                                        return root;
                                                    }
                                                },
                                                "chrome-progress",
                                                false);
                        assertChrome(progress, false);
                        progress.hide();
                        return null;
                    });
        } finally {
            fx(
                    () -> {
                        new ArrayList<>(Window.getWindows()).forEach(Window::hide);
                        return null;
                    });
            Platform.exit();
        }
    }
}
