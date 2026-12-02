package com.pocketdock;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.nio.file.Files;
import java.nio.file.Path;

/** One address replaces the manual server URL, HTTPS URL and callback environment variables. */
final class StartupView {
    static void show(Stage stage, Consumer<ConnectionProfile> connected) {
        Label title = AppTheme.label("Kết nối máy chủ", "page-title");
        Label note = new Label("Chạy ./chay-server.sh trên Linux rồi nhập địa chỉ server hiển thị ở đó.");
        note.setWrapText(true);
        note.getStyleClass().add("muted");
        TextField address = new TextField(ConnectionProfile.loadAddress(ConnectionProfile.savedFile()));
        address.setPromptText("Ví dụ: 192.168.1.12");
        address.setId("server-address");
        Button connect = new Button("Kết nối");
        connect.setDefaultButton(true);
        connect.getStyleClass().add("primary");
        connect.setMaxWidth(Double.MAX_VALUE);
        ProgressIndicator progress = new ProgressIndicator();
        progress.setMaxSize(28, 28);
        progress.setVisible(false);
        progress.setManaged(false);
        Label status = new Label("PocketDock tự lấy cấu hình và địa chỉ cho điện thoại. Lần sau chỉ cần bấm Kết nối.");
        status.setWrapText(true);
        AtomicBoolean closed = new AtomicBoolean();
        stage.setOnCloseRequest(event -> closed.set(true));
        connect.setOnAction(event -> {
            String value = address.getText();
            try { ConnectionProfile.serverUri(value); }
            catch (IllegalArgumentException error) { status.setText(error.getMessage()); return; }
            address.setDisable(true);
            connect.setDisable(true);
            progress.setVisible(true);
            progress.setManaged(true);
            status.setText("Đang lấy cấu hình từ máy Linux và chờ HTTPS sẵn sàng. Lần đầu có thể mất 1–2 phút...");
            CompletableFuture.supplyAsync(() -> {
                try { return ConnectionProfile.discover(value, System.getenv(), closed::get); }
                catch (Exception error) { throw new java.util.concurrent.CompletionException(error); }
            }).whenComplete((profile, error) -> Platform.runLater(() -> {
                if (closed.get()) return;
                if (error != null) {
                    Throwable cause = error;
                    while (cause.getCause() != null) cause = cause.getCause();
                    status.setText("Không kết nối được: " + (cause.getMessage() == null
                            ? "kiểm tra IP, server Linux và mạng Wi-Fi." : cause.getMessage()));
                    address.setDisable(false);
                    connect.setDisable(false);
                    progress.setVisible(false);
                    progress.setManaged(false);
                    return;
                }
                try { profile.save(ConnectionProfile.savedFile()); }
                catch (java.io.IOException ignored) { /* Connecting does not depend on saving the address. */ }
                stage.setOnCloseRequest(null);
                connected.accept(profile);
            }));
        });
        VBox root = new VBox(16, AppTheme.label("PocketDock", "brand"), AppTheme.label("BẮT ĐẦU", "eyebrow"), title, note, new Label("Địa chỉ IP máy chủ"), address, connect, progress, status);
        if (SystemCheck.isWindows()) {
            Button network = new Button("Cho phép kết nối trong mạng nội bộ");
            network.setOnAction(event -> {
                Path bundle = Path.of(System.getProperty("java.home")).getParent();
                Path script = bundle == null ? null : bundle.resolve("Cau-Hinh-Mang.ps1");
                if (script == null || !Files.isRegularFile(script)) {
                    status.setText("Nút này dùng trong bản Windows đã đóng gói. Khi chạy mã nguồn, cho phép Java qua tường lửa Windows.");
                    return;
                }
                try {
                    new ProcessBuilder("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script.toString()).start();
                    status.setText("Chấp nhận yêu cầu Windows để cho phép kết nối LAN, rồi bấm Kết nối.");
                } catch (java.io.IOException error) { status.setText("Không mở được cấu hình mạng: " + error.getMessage()); }
            });
            root.getChildren().add(network);
        }
        root.setPadding(new Insets(32));
        status.getStyleClass().add("muted");
        address.setAccessibleText("Địa chỉ IP máy chủ");
        ScrollPane pane = new ScrollPane(root);
        pane.setFitToWidth(true);
        stage.setTitle("PocketDock — Kết nối server");
        stage.setMinWidth(480);
        stage.setMinHeight(500);
        stage.setScene(AppTheme.apply(new Scene(pane, 540, 580)));
        stage.show();
    }
}
