package cn.shed4329.onezip.themes.fxJava.fluent;

import cn.shed4329.onezip.setting.*;
import javafx.application.Platform;
import javafx.stage.Stage;
import org.controlsfx.control.ToggleSwitch;
import java.util.concurrent.*;

/** Verifies real settings controls and a fresh-process reload without showing a window. */
public final class ExtractionSettingsProbe {
    private static final String[] KEYS = {"showRootContents", "openFolder", "keepProgress", "expandTar", "parallel", "macCharset", "unixUtf8"};
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("verify")) {
            for (String key : KEYS) {
                if (!SettingsStore.shared().get("extraction." + key, "missing").equals("false"))
                    throw new AssertionError("Fresh JVM did not reload " + key);
            }
            System.out.println("PASS fresh JVM reloaded seven extraction preferences");
            return;
        }
        var ready = new CountDownLatch(1);
        Platform.startup(() -> {Platform.setImplicitExit(false); ready.countDown();});
        ready.await(10, TimeUnit.SECONDS);
        var test = new FutureTask<Void>(() -> {
            Stage stage = new Stage();
            try {
                new SettingsWindow().configure(stage);
                stage.getScene().getRoot().resize(780, 630);
                stage.getScene().getRoot().applyCss();
                stage.getScene().getRoot().layout();
                for (String key : KEYS) {
                    var toggle = (ToggleSwitch)stage.getScene().lookup("#settings-extract-" + key);
                    if (toggle == null || toggle.getTooltip() == null) throw new AssertionError("Missing control/help " + key);
                    toggle.setSelected(true);
                    toggle.setSelected(false);
                    if (!SettingsStore.shared().get("extraction." + key, "missing").equals("false"))
                        throw new AssertionError("Control did not save " + key);
                }
                if (stage.isShowing()) throw new AssertionError("Window was shown");
                var loader = new javafx.fxml.FXMLLoader(MainApplication.class.getResource("main-window.fxml"));
                loader.setResources(cn.shed4329.onezip.i18n.I18n.bundle());
                loader.load();
                @SuppressWarnings("unchecked") var format = (javafx.scene.control.ChoiceBox<String>)loader.getNamespace().get("compressionFormat");
                format.setValue("GZIP");
                var extension = (javafx.scene.control.Label)loader.getNamespace().get("compressionExtension");
                if (!extension.getText().equals(".gz")) throw new AssertionError("GZIP default extension");
                ((MainWindowController)loader.getController()).close();
                System.out.println("PASS GZIP default extension is .gz in actual FXML controls");
                System.out.println("PASS seven real settings controls, hints and persistence; no shown windows");
            } finally { stage.close(); }
            return null;
        });
        try { Platform.runLater(test); test.get(20, TimeUnit.SECONDS); }
        finally { Platform.exit(); }
    }
}
