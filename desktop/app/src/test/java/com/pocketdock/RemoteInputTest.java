package com.pocketdock;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.awt.event.KeyEvent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class RemoteInputTest {
    @Test
    void validatesMovementAndAllowlistedKeys() {
        assertEquals(new RemoteInput.Delta(false, -160, 160),
                parse("{\"action\":\"move\",\"dx\":-160,\"dy\":160}"));
        assertEquals(new RemoteInput.Key(KeyEvent.VK_V, true), parse("{\"action\":\"key\",\"key\":\"paste\"}"));
        assertEquals(new RemoteInput.Key(KeyEvent.VK_LEFT, false), parse("{\"action\":\"key\",\"key\":\"left\"}"));
        assertEquals(new RemoteInput.Key(KeyEvent.VK_RIGHT, false), parse("{\"action\":\"key\",\"key\":\"right\"}"));
        for (String json : new String[]{
                "{\"action\":\"move\",\"dx\":\"1\",\"dy\":0}",
                "{\"action\":\"move\",\"dx\":0.5,\"dy\":0}",
                "{\"action\":\"scroll\",\"dx\":0,\"dy\":161}",
                "{\"action\":\"key\",\"key\":\"alt-f4\"}",
                "{\"action\":{}}"
        }) assertNull(parse(json), json);
    }

    @Test
    void preservesVietnameseCompositionAndMultilineText() {
        String value = "  Tiếng Việt\nTiếng Việt\t🇻🇳  ";
        JsonObject message = JsonParser.parseString("{\"action\":\"text\",\"id\":7}").getAsJsonObject();
        message.addProperty("text", value);
        assertEquals(new RemoteInput.Text(7, value), RemoteInput.parse(message));

        for (String invalid : new String[]{"", "ế".repeat(513), "\u0000", "\uD800"}) {
            message.addProperty("text", invalid);
            assertNull(RemoteInput.parse(message));
        }
        message.addProperty("text", "ế".repeat(512));
        message.addProperty("id", "7");
        assertNull(RemoteInput.parse(message));
    }

    private static RemoteInput.Command parse(String json) {
        return RemoteInput.parse(JsonParser.parseString(json).getAsJsonObject());
    }
}
