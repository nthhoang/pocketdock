package com.pocketdock;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.awt.event.KeyEvent;

/** Commands from the paired phone's touchpad and keyboard. */
final class RemoteInput {
    static final int VERSION = 1;
    static final int MAX_MESSAGE_BYTES = 4096;
    static final int MAX_TEXT_LENGTH = 512;
    private static final int MAX_DELTA = 160;

    sealed interface Command permits Delta, ScrollEnd, Click, Key, Text { }
    record Delta(boolean scroll, int x, int y) implements Command { }
    record ScrollEnd() implements Command { }
    record Click(boolean secondary) implements Command { }
    record Key(int code, boolean shortcut) implements Command { }
    record Text(int id, String value) implements Command { }

    private RemoteInput() { }

    static Command parse(JsonObject message) {
        String action = string(message, "action");
        if (action == null) return null;
        return switch (action) {
            case "move", "scroll" -> delta(message, "scroll".equals(action));
            case "scroll-end" -> new ScrollEnd();
            case "click" -> new Click(false);
            case "right-click" -> new Click(true);
            case "key" -> key(string(message, "key"));
            case "text" -> text(message);
            default -> null;
        };
    }

    private static Delta delta(JsonObject message, boolean scroll) {
        Integer x = integer(message, "dx");
        Integer y = integer(message, "dy");
        if (x == null || y == null || x < -MAX_DELTA || x > MAX_DELTA
                || y < -MAX_DELTA || y > MAX_DELTA || (x == 0 && y == 0)) return null;
        return new Delta(scroll, x, y);
    }

    private static Key key(String name) {
        if (name == null) return null;
        return switch (name) {
            case "enter" -> new Key(KeyEvent.VK_ENTER, false);
            case "escape" -> new Key(KeyEvent.VK_ESCAPE, false);
            case "tab" -> new Key(KeyEvent.VK_TAB, false);
            case "backspace" -> new Key(KeyEvent.VK_BACK_SPACE, false);
            case "left" -> new Key(KeyEvent.VK_LEFT, false);
            case "right" -> new Key(KeyEvent.VK_RIGHT, false);
            case "copy" -> new Key(KeyEvent.VK_C, true);
            case "paste" -> new Key(KeyEvent.VK_V, true);
            default -> null;
        };
    }

    private static Text text(JsonObject message) {
        Integer id = integer(message, "id");
        String value = string(message, "text");
        if (id == null || id <= 0 || value == null || value.isEmpty() || value.length() > MAX_TEXT_LENGTH
                || value.codePoints().anyMatch(RemoteInput::invalidTextCodePoint)) return null;
        return new Text(id, value);
    }

    private static boolean invalidTextCodePoint(int codePoint) {
        return (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE)
                || (Character.isISOControl(codePoint) && codePoint != '\n' && codePoint != '\t');
    }

    private static String string(JsonObject message, String key) {
        JsonElement value = message.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
    }

    private static Integer integer(JsonObject message, String key) {
        JsonElement value = message.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return null;
        try {
            return Integer.valueOf(value.getAsString());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
