import cn.shed4329.onezip.i18n.I18n;
import cn.shed4329.onezip.themes.fxJava.fluent.component.CompressionSourceTable;

import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.scene.Scene;
import javafx.scene.control.TableColumn;
import javafx.stage.Stage;

import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.concurrent.*;

import javax.imageio.ImageIO;

/** Isolated desktop regression for root paths in the compression source table. */
public final class MaintenanceProbe {
    public static void main(String[] args) throws Exception {
        Path output = Path.of(args[0]).toAbsolutePath();
        Files.createDirectories(output);
        I18n.initialize();
        var ready = new CountDownLatch(1);
        Platform.startup(ready::countDown);
        if (!ready.await(10, TimeUnit.SECONDS)) throw new AssertionError("Toolkit timeout");
        var task =
                new FutureTask<Void>(
                        () -> {
                            try (var table = new CompressionSourceTable()) {
                                Path root = output.getRoot();
                                table.setSources(FXCollections.observableArrayList(root));
                                @SuppressWarnings("unchecked")
                                var name = (TableColumn<Path, Path>) table.getColumns().getFirst();
                                if (name.getComparator().compare(root, root) != 0)
                                    throw new AssertionError("Root comparator");
                                var stage = new Stage();
                                try {
                                    stage.setTitle("OneZip regression");
                                    stage.setScene(new Scene(table, 900, 250));
                                    stage.show();
                                    table.applyCss();
                                    table.layout();
                                    var image = stage.getScene().snapshot(null);
                                    int width = (int) image.getWidth(),
                                            height = (int) image.getHeight();
                                    int[] pixels = new int[width * height];
                                    image.getPixelReader()
                                            .getPixels(
                                                    0,
                                                    0,
                                                    width,
                                                    height,
                                                    javafx.scene.image.PixelFormat
                                                            .getIntArgbInstance(),
                                                    pixels,
                                                    0,
                                                    width);
                                    var bitmap =
                                            new BufferedImage(
                                                    width, height, BufferedImage.TYPE_INT_ARGB);
                                    bitmap.setRGB(0, 0, width, height, pixels, 0, width);
                                    ImageIO.write(
                                            bitmap,
                                            "png",
                                            output.resolve("root-source-table.png").toFile());
                                } finally {
                                    stage.close();
                                }
                            }
                            return null;
                        });
        try {
            Platform.runLater(task);
            task.get(20, TimeUnit.SECONDS);
            System.out.println("PASS root source sorting and actual JavaFX rendering");
        } finally {
            Platform.exit();
        }
    }
}
