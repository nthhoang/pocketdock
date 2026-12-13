package com.pocketdock;

import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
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
        show(stage, connected, null);
    }

    /**
     * localMode: chạy khi người dùng chọn "Chạy trên máy này" (macOS) sau khi AutoStack đã bật máy chủ và đường hầm.
     * Có thể là null (khi đó không hiện nút).
     */
    static void show(Stage stage, Consumer<ConnectionProfile> connected, Runnable localMode) {
        boolean localAvailable = SystemCheck.isMac() && localMode != null;
        Label note = AppTheme.label("Nhập địa chỉ hiển thị trên máy đang chạy ./chay-server.sh.", "muted");
        TextField address = new TextField(ConnectionProfile.loadAddress(ConnectionProfile.savedFile()));
        address.setPromptText("Ví dụ: 192.168.1.12");
        address.setId("server-address");
        Button connect = new Button("Kết nối");
        connect.setDefaultButton(!localAvailable);
        connect.getStyleClass().add("primary");
        connect.setMaxWidth(Double.MAX_VALUE);
        ProgressIndicator progress = new ProgressIndicator();
        progress.setMaxSize(28, 28);
        progress.setVisible(false);
        progress.setManaged(false);
        Label status = new Label();
        status.setWrapText(true);
        status.visibleProperty().bind(status.textProperty().isNotEmpty());
        status.managedProperty().bind(status.visibleProperty());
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
            status.setText("Đang kết nối máy chủ. Chờ tối đa vài phút để chuẩn bị mã QR…");
            CompletableFuture.supplyAsync(() -> {
                try { return ConnectionProfile.discover(value, System.getenv(), closed::get); }
                catch (Exception error) { throw new java.util.concurrent.CompletionException(error); }
            }).whenComplete((profile, error) -> Platform.runLater(() -> {
                if (closed.get()) return;
                if (error != null) {
                    Throwable cause = error;
                    while (cause.getCause() != null) cause = cause.getCause();
                    status.setText("Không kết nối được: " + (cause.getMessage() == null
                            ? "kiểm tra địa chỉ máy chủ và mạng Wi-Fi." : cause.getMessage()));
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
        VBox brandText = new VBox(2,
                AppTheme.label("PocketDock", "brand"),
                AppTheme.label("Biến điện thoại thành màn hình phụ & webcam", "brand-sub"));
        HBox brandRow = new HBox(12, AppTheme.brandMark(true), brandText);
        brandRow.setAlignment(Pos.CENTER_LEFT);

        VBox root = new VBox(12, brandRow);
        root.setId("startup-view");
        root.setPrefWidth(460);
        root.setMaxWidth(480);
        Label addressLabel = AppTheme.label("Địa chỉ IP máy chủ", "section-title");
        addressLabel.setLabelFor(address);
        BooleanProperty scanning = new SimpleBooleanProperty(false);
        Button scanLan = new Button("Quét LAN (UDP)");
        scanLan.setId("scan-lan");
        scanLan.getStyleClass().add("subtle");
        scanLan.setGraphic(AppTheme.icon(AppTheme.ICON_RADAR));
        scanLan.setGraphicTextGap(7);
        scanLan.setMinWidth(Region.USE_PREF_SIZE);
        scanLan.disableProperty().bind(progress.visibleProperty().or(scanning));
        scanLan.setOnAction(event -> {
            scanning.set(true);
            status.setText("Đang quét máy chủ PocketDock trong mạng LAN qua UDP…");
            CompletableFuture.supplyAsync(() -> {
                try { return LanDiscoveryClient.scan(LanDiscoveryClient.DEFAULT_PORT, 1200); }
                catch (Exception error) { throw new java.util.concurrent.CompletionException(error); }
            }).whenComplete((found, error) -> Platform.runLater(() -> {
                scanning.set(false);
                if (closed.get() || progress.isVisible()) return;
                if (error != null) {
                    status.setText("Không quét được mạng LAN: " + error.getMessage());
                    return;
                }
                if (!found.isEmpty()) address.setText(found.getFirst().addressText());
                status.setText(LanDiscoveryClient.formatFound(found));
            }));
        });
        HBox.setHgrow(address, Priority.ALWAYS);
        HBox addressRow = new HBox(8, address, scanLan);
        addressRow.setAlignment(Pos.CENTER_LEFT);
        VBox serverForm = new VBox(10, note, addressLabel, addressRow, connect);
        TitledPane remote = null;
        if (localAvailable) {
            Button local = new Button("Tạo mã QR trên máy Mac này");
            local.setId("local-mode");
            local.setMaxWidth(Double.MAX_VALUE);
            local.getStyleClass().add("primary");
            connect.getStyleClass().remove("primary");
            local.disableProperty().bind(progress.visibleProperty());
            local.setOnAction(event -> {
                address.setDisable(true);
                connect.setDisable(true);
                progress.setVisible(true);
                progress.setManaged(true);
                status.setText("Đang chuẩn bị mã QR. Lần đầu có thể mất 1–2 phút…");
                CompletableFuture.runAsync(() -> {
                    try { AutoStack.start(); }
                    catch (Exception error) { throw new java.util.concurrent.CompletionException(error); }
                }).whenComplete((ignored, error) -> Platform.runLater(() -> {
                    if (closed.get()) { AutoStack.stop(); return; }
                    if (error != null) {
                        AutoStack.stop();
                        Throwable cause = error;
                        while (cause.getCause() != null) cause = cause.getCause();
                        status.setText("Không tự bật được máy chủ: " + cause.getMessage());
                        address.setDisable(false);
                        connect.setDisable(false);
                        progress.setVisible(false);
                        progress.setManaged(false);
                        return;
                    }
                    stage.setOnCloseRequest(null);
                    localMode.run();
                }));
            });
            Button permissions = new Button("Cấp quyền macOS cho màn hình và chuột");
            permissions.setMaxWidth(Double.MAX_VALUE);
            permissions.getStyleClass().add("subtle");
            permissions.setOnAction(event -> {
                permissions.setDisable(true);
                CompletableFuture.supplyAsync(MacChecks::requestPermissions)
                        .whenComplete((text, error) -> Platform.runLater(() -> {
                            permissions.setDisable(false);
                            if (!closed.get() && !progress.isVisible()) {
                                status.setText(error != null ? "Không mở được Cài đặt hệ thống: " + error.getMessage() : text);
                            }
                        }));
            });
            remote = new TitledPane("Dùng máy chủ khác", serverForm);
            remote.setExpanded(false);
            remote.setAnimated(false);
            local.defaultButtonProperty().bind(remote.expandedProperty().not());
            connect.defaultButtonProperty().bind(remote.expandedProperty());
            root.getChildren().addAll(AppTheme.card(
                    AppTheme.label("Bắt đầu nhanh", "section-title"),
                    AppTheme.label("Dùng Camera trên điện thoại để quét mã QR. Hai thiết bị nên ở cùng mạng Wi-Fi.", "muted"),
                    local, permissions), remote);
        } else {
            root.getChildren().add(AppTheme.card(serverForm));
        }
        HBox progressRow = new HBox(10, progress, status);
        progressRow.setAlignment(Pos.CENTER_LEFT);
        progressRow.visibleProperty().bind(progress.visibleProperty().or(status.textProperty().isNotEmpty()));
        progressRow.managedProperty().bind(progressRow.visibleProperty());
        root.getChildren().add(progressRow);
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
        root.setPadding(new Insets(18, 20, 18, 20));
        status.getStyleClass().add("notice-banner");
        status.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(status, javafx.scene.layout.Priority.ALWAYS);
        address.setAccessibleText("Địa chỉ IP máy chủ");
        StackPane centered = new StackPane(root);
        centered.setAlignment(Pos.TOP_CENTER);
        stage.setTitle("PocketDock");
        stage.setMinWidth(440);
        stage.setMinHeight(240);
        Scene scene = AppTheme.apply(new Scene(centered));
        Runnable fitWindow = () -> Platform.runLater(() -> {
            if (stage.getScene() == scene && !closed.get()) stage.sizeToScene();
        });
        if (remote != null) remote.expandedProperty().addListener((obs, was, now) -> fitWindow.run());
        progressRow.visibleProperty().addListener((obs, was, now) -> fitWindow.run());
        status.textProperty().addListener((obs, was, now) -> fitWindow.run());
        stage.setScene(scene);
        stage.sizeToScene();
        stage.show();
        fitWindow.run();
    }
}
