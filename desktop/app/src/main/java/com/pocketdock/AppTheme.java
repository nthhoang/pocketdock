package com.pocketdock;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.SVGPath;

/** Shared visual language for the desktop windows. */
final class AppTheme {
    private AppTheme() {}

    static Scene apply(Scene scene) {
        scene.getStylesheets().add(AppTheme.class.getResource("theme.css").toExternalForm());
        return scene;
    }

    static Label label(String text, String style) {
        Label label = new Label(text);
        label.getStyleClass().add(style);
        label.setWrapText(true);
        return label;
    }

    static VBox card(Node... children) {
        VBox box = new VBox(14, children);
        box.getStyleClass().add("surface");
        return box;
    }

    static Region divider() {
        Region line = new Region();
        line.getStyleClass().add("card-divider");
        line.setMaxWidth(Double.MAX_VALUE);
        return line;
    }

    /** Monitor-and-stand glyph matching the web brand badge. */
    static StackPane brandMark(boolean large) {
        SVGPath glyph = new SVGPath();
        glyph.setContent("M3 5.5 A1.8 1.8 0 0 1 4.8 3.7 H19.2 A1.8 1.8 0 0 1 21 5.5 V15.2 A1.8 1.8 0 0 1 19.2 17 H4.8 A1.8 1.8 0 0 1 3 15.2 Z M8.5 20.5 H15.5 M12 17 V20.5");
        glyph.getStyleClass().add("brand-glyph");
        double scale = large ? 1.05 : 0.92;
        glyph.setScaleX(scale);
        glyph.setScaleY(scale);

        StackPane mark = new StackPane(glyph);
        mark.getStyleClass().add("brand-mark");
        if (large) mark.getStyleClass().add("brand-mark-lg");
        mark.setAlignment(Pos.CENTER);
        return mark;
    }

    /** Status pill with a colored indicator dot. */
    static HBox statusBar(Label statusLabel) {
        Region dot = new Region();
        dot.getStyleClass().add("status-dot");
        HBox bar = new HBox(9, dot, statusLabel);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("status-bar");
        bar.setMaxWidth(Region.USE_PREF_SIZE);
        return bar;
    }
}
