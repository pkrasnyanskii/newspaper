package ru.nsu.newspaper.client.ui;

import javafx.concurrent.Task;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.VBox;
import ru.nsu.newspaper.client.export.PdfExporter;
import ru.nsu.newspaper.model.Issue;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.Executors;
import java.util.List;

final class PagePreview extends VBox {
    private final ImageView image = new ImageView();
    private final Label status = new Label();
    private final PdfExporter exporter = new PdfExporter();
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor(job -> {
        Thread thread = new Thread(job, "page-preview");
        thread.setDaemon(true);
        return thread;
    });
    private record Preview(byte[] image, List<String> warnings) {}
    private Task<Preview> pending;

    PagePreview() {
        super(8);
        image.setPreserveRatio(true);
        image.fitWidthProperty().bind(widthProperty().subtract(6).map(width -> Math.clamp(width.doubleValue(), 0, 650)));
        status.managedProperty().bind(status.textProperty().isNotEmpty());
        status.setWrapText(true);
        getChildren().addAll(status, image);
    }

    void show(Issue issue, int pageIndex) {
        if (pending != null) pending.cancel();
        image.setImage(null);
        if (pageIndex < 0) {
            status.setText("");
            return;
        }
        status.setText("Rendering page preview…");
        Task<Preview> task = new Task<>() {
            @Override protected Preview call() throws Exception {
                var output = new ByteArrayOutputStream();
                var result = exporter.previewPage(issue, pageIndex);
                ImageIO.write(result.image(), "png", output);
                return new Preview(output.toByteArray(), result.warnings());
            }
        };
        task.setOnSucceeded(event -> {
            image.setImage(new Image(new ByteArrayInputStream(task.getValue().image())));
            status.setText(String.join("\n", task.getValue().warnings()));
        });
        task.setOnFailed(event -> status.setText("Page preview unavailable: " + task.getException().getMessage()));
        pending = task;
        worker.execute(task);
    }

    void close() {
        if (pending != null) pending.cancel();
        worker.shutdownNow();
    }
}
