package com.pocketdock;

import com.google.gson.JsonObject;
import java.awt.Point;

/**
 * Dịch tin cử chỉ nhận diện sẵn từ điện thoại thành thao tác con trỏ.
 * Điện thoại biết kích thước ngón tay thật nên nó nhận diện chạm, giữ, kéo, cuộn, thu phóng; máy tính chỉ thực hiện.
 *
 * <pre>
 * {"t":"g","k":"tap","x":0.5,"y":0.5}            nhấp trái
 * {"t":"g","k":"rclick","x":..,"y":..}           nhấp phải
 * {"t":"g","k":"hover","x":..,"y":..}            chỉ đưa con trỏ tới
 * {"t":"g","k":"dstart"|"drag"|"dend","x":..,"y":..}
 * {"t":"g","k":"scroll","dx":..,"dy":..,"p":"b"|"c"|"e","x":..,"y":..}   dx, dy là tỉ lệ so với cả màn hình (0..1); x, y là điểm giữa hai ngón
 * {"t":"g","k":"zoom","z":0.05}                  z là phần trăm đổi của khoảng cách hai ngón (0.05 = 5%)
 * </pre>
 */
public final class GestureInput {

    /** Số điểm ảnh lăn chuột (Ctrl) ứng với khoảng cách hai ngón đổi 100%. Chỉnh theo cảm giác thu phóng. */
    static final double ZOOM_PIXELS_PER_UNIT = 240;
    /** Giới hạn một tin để tin hỏng không làm trang nhảy vọt. */
    private static final double MAX_SCROLL_FRACTION = 0.5;
    private static final double MAX_ZOOM_STEP = 0.5;

    private GestureInput() {}

    public static boolean isGesture(String text) {
        return text.contains("\"t\":\"g\"");
    }

    /** Trả về tên cử chỉ đã xử lý, hoặc null nếu tin không hợp lệ. */
    public static String handle(JsonObject m, TouchMapper.Bounds bounds, PointerSink sink) {
        if (m == null || !m.has("k")) return null;
        String kind = m.get("k").getAsString();
        switch (kind) {
            case "tap", "rclick", "hover", "dstart", "drag", "dend" -> {
                Point p = point(m, bounds);
                if (p == null) return null;
                switch (kind) {
                    case "tap" -> sink.tap(p);
                    case "rclick" -> sink.rightClick(p);
                    case "hover" -> sink.hover(p);
                    case "dstart" -> sink.dragStart(p);
                    case "drag" -> sink.dragMove(p);
                    default -> sink.dragEnd(p);
                }
            }
            case "scroll" -> {
                double dx = clamp(number(m, "dx"), MAX_SCROLL_FRACTION) * bounds.width();
                double dy = clamp(number(m, "dy"), MAX_SCROLL_FRACTION) * bounds.height();
                String phase = m.has("p") ? m.get("p").getAsString() : "c";
                char ph = phase.isEmpty() ? 'c' : phase.charAt(0);
                if (ph != 'b' && ph != 'e') ph = 'c';
                sink.scroll(m.has("x") && m.has("y") ? point(m, bounds) : null, dx, dy, ph);
            }
            case "zoom" -> sink.zoom(clamp(number(m, "z"), MAX_ZOOM_STEP) * ZOOM_PIXELS_PER_UNIT);
            default -> {
                return null;
            }
        }
        return kind;
    }

    private static Point point(JsonObject m, TouchMapper.Bounds bounds) {
        if (!m.has("x") || !m.has("y")) return null;
        return TouchMapper.map(m.get("x").getAsDouble(), m.get("y").getAsDouble(), bounds).orElse(null);
    }

    private static double number(JsonObject m, String key) {
        return m.has(key) && !m.get(key).isJsonNull() ? m.get(key).getAsDouble() : 0;
    }

    private static double clamp(double v, double max) {
        if (Double.isNaN(v)) return 0;
        return Math.max(-max, Math.min(max, v));
    }
}
