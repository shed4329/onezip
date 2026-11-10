package cn.shed4329.onezip.themes.fxJava.fluent;

import cn.shed4329.onezip.i18n.I18n;

import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.Stage;

import jfxtras.styles.jmetro.*;

import java.util.concurrent.*;

/** Hidden-stage CSS/layout regression. No windows are shown and no images are captured. */
public final class ChromeLayoutProbe {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void captions(Stage stage) {
        var root = (Region) stage.getScene().getRoot();
        root.resize(1180, 760);
        root.applyCss();
        root.layout();
        for (String action : new String[] {"minimize", "maximize", "close"}) {
            var button = (Button) root.lookup("#window-" + action);
            require(
                    button.getWidth() == 46 && button.getHeight() == 38,
                    "Caption bounds changed: "
                            + action
                            + " "
                            + button.getWidth()
                            + "x"
                            + button.getHeight());
            require(button.getLayoutBounds().getHeight() <= 38, "Caption overlaps content");
            button.pseudoClassStateChanged(PseudoClass.getPseudoClass("pressed"), true);
            root.applyCss();
            require(button.getBackground().getFills().getFirst().getFill() instanceof Color,
                    "Caption pressed paint unresolved: " + action);
            button.pseudoClassStateChanged(PseudoClass.getPseudoClass("pressed"), false);
        }
        require(!stage.isShowing(), "A test window became visible");
    }

    public static void main(String[] args) throws Exception {
        I18n.initialize();
        var ready = new CountDownLatch(1);
        Platform.startup(
                () -> {
                    Platform.setImplicitExit(false);
                    ready.countDown();
                });
        require(ready.await(10, TimeUnit.SECONDS), "Toolkit timeout");
        var test =
                new FutureTask<Void>(
                        () -> {
                            Stage stage = new Stage();
                            FXMLLoader loader =
                                    new FXMLLoader(
                                            MainApplication.class.getResource("main-window.fxml"),
                                            I18n.bundle());
                            BorderPane root = loader.load();
                            MainWindowController controller = loader.getController();
                            try {
                                Scene scene = new Scene(root);
                                ThemeManager.register(
                                        scene, new JMetro(Style.LIGHT), controller::setDarkMode);
                                root.getStylesheets()
                                        .add(
                                                MainApplication.class
                                                        .getResource("main-window.css")
                                                        .toExternalForm());
                                BackgroundAppearance.install(root);
                                stage.setScene(scene);
                                controller.model().pageProperty().set(MainWindowModel.Page.EXTRACT);
                                for (boolean dark : new boolean[] {false, true}) {
                                    ThemeManager.setDark(dark);
                                    controller.setDarkMode(dark);
                                    root.getStyleClass().removeAll("dark", "light");
                                    root.getStyleClass().add(dark ? "dark" : "light");
                                    for (boolean wallpaper : new boolean[] {false, true}) {
                                        root.pseudoClassStateChanged(
                                                PseudoClass.getPseudoClass("wallpaper"), wallpaper);
                                        captions(stage);
                                        var scroll =
                                                (ScrollPane) root.lookup(".archive-command-scroll");
                                        var bar = (HBox) root.lookup(".archive-commandbar");
                                        require(
                                                !scroll.getBackground().getFills().isEmpty(),
                                                "Caption reservation is unpainted");
                                        var paint =
                                                (Color)
                                                        scroll.getBackground()
                                                                .getFills()
                                                                .getFirst()
                                                                .getFill();
                                        require(
                                                paint.getOpacity() > 0,
                                                "Header has no common surface");
                                        require(
                                                bar.getBackground().getFills().stream()
                                                        .allMatch(
                                                                fill ->
                                                                        fill.getFill()
                                                                                        instanceof
                                                                                        Color c
                                                                                && c.getOpacity()
                                                                                        == 0),
                                                "Toolbar double-tints the common header surface");
                                    }
                                }
                                System.out.println(
                                        "PASS caption bounds and continuous toolbar surface:"
                                            + " light/dark, wallpaper on/off");
                            } finally {
                                controller.close();
                                stage.close();
                            }
                            Stage settings = new Stage();
                            try {
                                new SettingsWindow().configure(settings);
                                captions(settings);
                                var heading = settings.getScene().lookup(".settings-caption");
                                require(
                                        heading.localToScene(heading.getBoundsInLocal()).getMaxY()
                                                <= 38,
                                        "Settings caption not integrated into top row");
                                require(!settings.isShowing(), "Settings test activated a window");
                                System.out.println(
                                        "PASS settings caption integrated without showing a"
                                            + " window");
                            } finally {
                                settings.close();
                            }
                            return null;
                        });
        try {
            Platform.runLater(test);
            test.get(30, TimeUnit.SECONDS);
        } finally {
            Platform.exit();
        }
    }
}
