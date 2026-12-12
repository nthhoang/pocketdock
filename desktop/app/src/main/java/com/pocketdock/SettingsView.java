package com.pocketdock;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.function.Consumer;

/** Tab "Cài đặt": lưu các lựa chọn vào bảng settings của cơ sở dữ liệu. */
public final class SettingsView {
    public static final String KEY_QUALITY = "screen_quality";
    public static final String KEY_COMPATIBLE_CLICKS = "mac_compatible_clicks";

    private final StackPane wrapper = new StackPane();
    private final Label saved = new Label();

    public SettingsView(Database db, String serverUrl, String publicUrl, boolean compatibleClicks,
                        Consumer<Boolean> onCompatibleClicksChanged) {
        Label heading = AppTheme.label("Chất lượng màn hình phụ", "section-title");

        RadioButton r720 = new RadioButton("720p, 60 khung hình/giây (mặc định, mượt và nhẹ máy)");
        RadioButton r1080 = new RadioButton("1080p, 30 khung hình/giây (sắc nét hơn, nặng máy hơn)");
        ToggleGroup group = new ToggleGroup();
        r720.setToggleGroup(group);
        r1080.setToggleGroup(group);

        Label note = AppTheme.label("Tự động lưu. Chất lượng mới áp dụng từ lần kết nối thiết bị tiếp theo.", "muted");
        saved.getStyleClass().add("pill-badge");
        saved.visibleProperty().bind(saved.textProperty().isNotEmpty());
        saved.managedProperty().bind(saved.visibleProperty());

        String current = "720p";
        if (db == null) {
            r720.setDisable(true);
            r1080.setDisable(true);
            saved.setText("Chưa mở được cơ sở dữ liệu nên chưa lưu được cài đặt.");
        } else {
            try {
                current = UiText.normalizeQuality(db.getSetting(KEY_QUALITY, "720p"));
            } catch (RuntimeException e) {
                saved.setText("Không đọc được cài đặt: " + e.getMessage());
            }
        }
        (current.equals("1080p") ? r1080 : r720).setSelected(true);

        // Gắn trình nghe sau khi chọn sẵn, để lúc mở màn hình không ghi lại cài đặt
        group.selectedToggleProperty().addListener((observable, oldValue, newValue) -> {
            if (db == null || newValue == null) return;
            String value = newValue == r1080 ? "1080p" : "720p";
            try {
                db.setSetting(KEY_QUALITY, value);
                saved.setText("Đã lưu: " + value);
            } catch (RuntimeException e) {
                saved.setText("Không lưu được: " + e.getMessage());
            }
        });

        Label info = AppTheme.label("Máy chủ: " + serverUrl
                + "\nĐịa chỉ cho điện thoại: " + publicUrl
                + "\nCơ sở dữ liệu: " + (db == null ? "chưa mở được" : db.path()), "muted");
        info.getStyleClass().add("mono-box");

        VBox radios = new VBox(4, r720, r1080);
        VBox root = new VBox(16,
                AppTheme.label("Cài đặt", "page-title"),
                AppTheme.card(heading, radios, note, saved));
        if (SystemCheck.isMac()) root.getChildren().add(clickSettings(db, compatibleClicks, onCompatibleClicksChanged));
        root.getChildren().add(AppTheme.card(AppTheme.label("Thông tin kết nối", "section-title"), info));
        root.getStyleClass().add("page");
        root.setMaxWidth(820);

        wrapper.getChildren().add(root);
        wrapper.setAlignment(Pos.TOP_CENTER);
    }

    private static Node clickSettings(Database db, boolean enabled, Consumer<Boolean> onChanged) {
        CheckBox compatible = new CheckBox("Nhấp tương thích");
        compatible.setId("compatible-clicks");
        compatible.setSelected(enabled);
        Label description = AppTheme.label(
                "Bật nếu chạm vào Chrome hoặc ứng dụng khác mà không phản hồi. PocketDock nhấp tại điểm chạm rồi trả con trỏ về vị trí cũ. Tắt để dùng thao tác Trợ năng.",
                "muted");
        Label status = AppTheme.label(db == null ? "Lựa chọn áp dụng đến khi thoát PocketDock." : "", "muted");
        status.visibleProperty().bind(status.textProperty().isNotEmpty());
        status.managedProperty().bind(status.visibleProperty());
        compatible.setOnAction(event -> {
            boolean selected = compatible.isSelected();
            onChanged.accept(selected);
            if (db == null) return;
            try {
                db.setSetting(KEY_COMPATIBLE_CLICKS, Boolean.toString(selected));
                status.setText("Đã lưu và áp dụng cho lần chạm tiếp theo.");
            } catch (RuntimeException e) {
                status.setText("Đã áp dụng cho phiên này. Chưa lưu được cài đặt.");
                EventLog.add("Khong luu duoc cai dat nhap tuong thich: " + e.getMessage());
            }
        });
        return AppTheme.card(AppTheme.label("Chạm màn hình trên Mac", "section-title"), compatible, description, status);
    }

    public Node node() {
        return wrapper;
    }
}
