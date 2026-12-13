package com.pocketdock;

import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.stage.Stage;
import java.io.InputStream;

/** Shared visual language for the desktop windows. */
final class AppTheme {
    private static final Color CANVAS_BG = Color.web("#f5f6f8");
    private static final String MAGDOCK_HARBOR =
            "M 157 36 A 21 21 0 0 1 157 78 H 115 A 50 50 0 0 0 115 178 "
            + "H 157 A 21 21 0 0 1 157 220 H 115 A 92 92 0 0 1 115 36 Z";
    private static final String MAGDOCK_PILL =
            "M 115 100 H 205 A 28 28 0 0 1 205 156 H 115 A 28 28 0 0 1 115 100 Z";
    static final String ICON_UPLOAD =
            "M12 3v12 M7.5 7.5 L12 3 L16.5 7.5 M4 15v3a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-3";
    static final String ICON_FOLDER =
            "M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z";
    static final String ICON_RADAR =
            "M12 12 m-1.5 0 a1.5 1.5 0 1 0 3 0 a1.5 1.5 0 1 0 -3 0 "
            + "M8.5 8.5 a5 5 0 0 0 0 7 M15.5 8.5 a5 5 0 0 1 0 7 "
            + "M5.7 5.7 a9 9 0 0 0 0 12.6 M18.3 5.7 a9 9 0 0 1 0 12.6";
    static final String ICON_CLIPBOARD =
            "M9 5H7a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2h-2 "
            + "M9 5a2 2 0 0 1 2-2h2a2 2 0 0 1 2 2a2 2 0 0 1-2 2h-2a2 2 0 0 1-2-2z";
    private static Image appIcon;

    private AppTheme() {}

    static Scene apply(Scene scene) {
        scene.setFill(CANVAS_BG);
        scene.getStylesheets().add(AppTheme.class.getResource("theme.css").toExternalForm());
        return scene;
    }

    static void applyIcon(Stage stage) {
        if (stage == null || !stage.getIcons().isEmpty()) return;
        if (appIcon == null) {
            try (InputStream in = AppTheme.class.getResourceAsStream("icon.png")) {
                if (in != null) appIcon = new Image(in);
            } catch (Exception ignored) { /* fallback to default OS window icon */ }
        }
        if (appIcon != null && !appIcon.isError()) stage.getIcons().add(appIcon);
    }

    static Label label(String text, String style) {
        Label label = new Label(text);
        label.getStyleClass().add(style);
        label.setWrapText(true);
        return label;
    }

    static VBox card(Node... children) {
        VBox box = new VBox(10, children);
        box.getStyleClass().add("surface");
        return box;
    }

    static Region divider() {
        Region line = new Region();
        line.getStyleClass().add("card-divider");
        line.setMaxWidth(Double.MAX_VALUE);
        return line;
    }

    static HBox stepRow(int step, String text) {
        Label badge = new Label(Integer.toString(step));
        badge.getStyleClass().add("step-badge");
        Label body = label(text, "muted");
        HBox row = new HBox(10, badge, body);
        row.setAlignment(Pos.TOP_LEFT);
        HBox.setHgrow(body, Priority.ALWAYS);
        return row;
    }

    /** Crisp 16x16 stroke icon scaled from a 24x24 SVG path. */
    static StackPane icon(String pathData) {
        SVGPath svg = new SVGPath();
        svg.setContent(pathData);
        svg.getStyleClass().add("btn-icon");
        Group scaled = new Group(svg);
        scaled.setScaleX(0.625);
        scaled.setScaleY(0.625);
        StackPane box = new StackPane(new Group(scaled));
        box.setMinSize(16, 16);
        box.setPrefSize(16, 16);
        box.setMaxSize(16, 16);
        box.setAlignment(Pos.CENTER);
        return box;
    }

    /** Horizontal hardware-style control row: title + detail on left, action on right. */
    static HBox controlRow(String title, Label detail, Node action) {
        detail.setMinWidth(0);
        detail.setMaxWidth(Double.MAX_VALUE);
        VBox copy = new VBox(4, label(title, "section-title"), detail);
        copy.setMinWidth(0);
        HBox.setHgrow(copy, Priority.ALWAYS);
        if (action instanceof Region region) {
            region.setMinWidth(Region.USE_PREF_SIZE);
        }
        HBox row = new HBox(16, copy, action);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    /** MagDock emblem matching the macOS app icon and web favicon. */
    static StackPane brandMark(boolean large) {
        SVGPath harbor = new SVGPath();
        harbor.setContent(MAGDOCK_HARBOR);
        harbor.getStyleClass().add("brand-glyph");

        SVGPath pill = new SVGPath();
        pill.setContent(MAGDOCK_PILL);
        pill.getStyleClass().add("brand-glyph-accent");

        double scale = large ? 0.112 : 0.092;
        Group symbol = new Group(harbor, pill);
        symbol.setScaleX(scale);
        symbol.setScaleY(scale);

        StackPane mark = new StackPane(new Group(symbol));
        mark.getStyleClass().add("brand-mark");
        if (large) mark.getStyleClass().add("brand-mark-lg");
        mark.setAlignment(Pos.CENTER);
        return mark;
    }

    /** Status strip with a colored indicator dot and optional trailing action. */
    static HBox statusBar(Label statusLabel, Node... trailing) {
        Region dot = new Region();
        dot.getStyleClass().add("status-dot");
        HBox.setHgrow(statusLabel, Priority.ALWAYS);
        statusLabel.setMaxWidth(Double.MAX_VALUE);
        HBox bar = new HBox(10, dot, statusLabel);
        bar.getChildren().addAll(trailing);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("status-bar");
        bar.setMaxWidth(Double.MAX_VALUE);
        return bar;
    }
}
