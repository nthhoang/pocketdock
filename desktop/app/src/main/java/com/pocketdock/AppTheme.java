package com.pocketdock;

import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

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

    static VBox card(javafx.scene.Node... children) {
        VBox box = new VBox(14, children);
        box.getStyleClass().add("surface");
        return box;
    }
}
