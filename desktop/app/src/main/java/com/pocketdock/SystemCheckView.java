package com.pocketdock;

import java.util.List;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

/** Cửa sổ "Kiểm tra hệ thống": chạy SystemCheck ở luồng nền rồi hiện báo cáo. */
public final class SystemCheckView {
    private final Stage stage = new Stage();
    private final TextArea output = new TextArea();
    private final Label summary = new Label();
    private final Button runButton = new Button("Chạy lại");
    private final Button copyButton = new Button("Sao chép báo cáo");
    private final Button exportButton = new Button("Xuất báo cáo lỗi");
    private final Supplier<SystemCheck.Context> contextSupplier;
    private String lastReport = "";
    private boolean running;

    public SystemCheckView(Stage owner, Supplier<SystemCheck.Context> contextSupplier) {
        this.contextSupplier = contextSupplier;
        stage.initOwner(owner);
        AppTheme.applyIcon(stage);
        stage.setTitle("Kiểm tra hệ thống");

        output.setEditable(false);
        summary.setWrapText(true);
        summary.getStyleClass().add("pill-badge");
        output.setWrapText(true);
        output.getStyleClass().add("mono-box");
        VBox.setVgrow(output, Priority.ALWAYS);

        runButton.getStyleClass().add("primary");
        runButton.setOnAction(e -> run());
        copyButton.setOnAction(e -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(lastReport);
            Clipboard.getSystemClipboard().setContent(content);
            summary.setText("Đã sao chép báo cáo vào bộ nhớ tạm");
        });
        exportButton.setOnAction(e -> {
            if (lastReport.isEmpty()) {
                summary.setText("Chưa có báo cáo để xuất, hãy chạy kiểm tra trước");
                return;
            }
            try {
                java.nio.file.Path file = ErrorReport.write(lastReport);
                summary.setText("Đã lưu báo cáo lỗi: " + file);
                EventLog.add("Xuat bao cao loi: " + file);
            } catch (Exception ex) {
                summary.setText("Không lưu được báo cáo lỗi: " + ex.getMessage());
            }
        });
        Button closeButton = new Button("Đóng");
        closeButton.getStyleClass().add("subtle");
        closeButton.setOnAction(e -> stage.hide());

        javafx.scene.layout.Region spacer = new javafx.scene.layout.Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox buttons = new HBox(10, runButton, copyButton, exportButton, spacer, closeButton);
        if (SystemCheck.isMac()) {
            Button permissions = new Button("Cấp quyền macOS");
            permissions.getStyleClass().add("subtle");
            permissions.setOnAction(e -> {
                permissions.setDisable(true);
                Thread t = new Thread(() -> {
                    String text = MacChecks.requestPermissions();
                    Platform.runLater(() -> {
                        summary.setText(text);
                        permissions.setDisable(false);
                    });
                }, "mac-permissions");
                t.setDaemon(true);
                t.start();
            });
            buttons.getChildren().add(3, permissions);
        }
        Label heading = AppTheme.label("Kiểm tra hệ thống", "page-title");
        Label intro = AppTheme.label("Báo cáo cho biết máy còn thiếu gì để PocketDock chạy ổn định.", "muted");
        VBox root = new VBox(12, heading, intro, summary, output, buttons);
        root.setPadding(new Insets(22));
        stage.setScene(AppTheme.apply(new Scene(root, 760, 620)));
    }

    public void show() {
        stage.show();
        stage.toFront();
        run();
    }

    private void run() {
        if (running) return;
        running = true;
        runButton.setDisable(true);
        summary.setText("Đang kiểm tra...");
        output.clear();
        SystemCheck.Context context = contextSupplier.get(); // lấy thông tin màn hình ở luồng giao diện
        Thread worker = new Thread(() -> {
            List<SystemCheck.Result> results = SystemCheck.runAll(context);
            String report = SystemCheck.toText(results);
            Platform.runLater(() -> {
                lastReport = report;
                output.setText(report);
                summary.setText("Kết quả: " + SystemCheck.summaryLine(results));
                EventLog.add("Kiem tra he thong: "
                        + SystemCheck.count(results, SystemCheck.Status.OK) + " dat, "
                        + SystemCheck.count(results, SystemCheck.Status.WARN) + " canh bao, "
                        + SystemCheck.count(results, SystemCheck.Status.FAIL) + " loi");
                runButton.setDisable(false);
                running = false;
            });
        }, "system-check");
        worker.setDaemon(true);
        worker.start();
    }
}
