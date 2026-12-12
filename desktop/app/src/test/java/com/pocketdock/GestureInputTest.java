package com.pocketdock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.Point;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class GestureInputTest {

    private static final TouchMapper.Bounds SCREEN = new TouchMapper.Bounds(0, 0, 1440, 900);

    private static final class Recorder implements PointerSink {
        final List<String> calls = new ArrayList<>();
        @Override public void hover(Point p) { calls.add("hover " + p.x + "," + p.y); }
        @Override public void tap(Point p) { calls.add("tap " + p.x + "," + p.y); }
        @Override public void rightClick(Point p) { calls.add("rclick " + p.x + "," + p.y); }
        @Override public void dragStart(Point p) { calls.add("dstart " + p.x + "," + p.y); }
        @Override public void dragMove(Point p) { calls.add("drag " + p.x + "," + p.y); }
        @Override public void dragEnd(Point p) { calls.add("dend " + p.x + "," + p.y); }
        @Override public void scroll(Point at, double dx, double dy, char phase) {
            calls.add("scroll " + dx + "," + dy + "," + phase + (at == null ? "" : " @" + at.x + "," + at.y));
        }
        @Override public void zoom(double amount) { calls.add("zoom " + amount); }
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static List<String> run(String... messages) {
        Recorder r = new Recorder();
        for (String m : messages) GestureInput.handle(json(m), SCREEN, r);
        return r.calls;
    }

    @Test
    void nhanRaTinCuChi() {
        assertTrue(GestureInput.isGesture("{\"t\":\"g\",\"k\":\"tap\",\"x\":0.5,\"y\":0.5}"));
        assertFalse(GestureInput.isGesture("{\"t\":\"touch\",\"a\":\"down\"}"));
        assertFalse(GestureInput.isGesture("{\"t\":\"hb\"}"));
    }

    @Test
    void chamNhapPhaiVaDiChuyenDoiTuToaDoChuanHoaSangDiemManHinh() {
        assertEquals(List.of("tap 720,450", "rclick 144,90", "hover 0,0"), run(
                "{\"t\":\"g\",\"k\":\"tap\",\"x\":0.5,\"y\":0.5}",
                "{\"t\":\"g\",\"k\":\"rclick\",\"x\":0.1,\"y\":0.1}",
                "{\"t\":\"g\",\"k\":\"hover\",\"x\":0,\"y\":0}"));
    }

    @Test
    void keoThaDi3Buoc() {
        assertEquals(List.of("dstart 144,90", "drag 288,180", "dend 720,450"), run(
                "{\"t\":\"g\",\"k\":\"dstart\",\"x\":0.1,\"y\":0.1}",
                "{\"t\":\"g\",\"k\":\"drag\",\"x\":0.2,\"y\":0.2}",
                "{\"t\":\"g\",\"k\":\"dend\",\"x\":0.5,\"y\":0.5}"));
    }

    @Test
    void cuonDoiTiLeManHinhSangDiemVaGiuPha() {
        // 0.1 chiều cao = 90 điểm; 0.05 chiều rộng = 72 điểm
        assertEquals(List.of("scroll 72.0,90.0,b", "scroll 0.0,-9.0,c", "scroll 0.0,0.0,e", "scroll 0.0,0.0,c"), run(
                "{\"t\":\"g\",\"k\":\"scroll\",\"dx\":0.05,\"dy\":0.1,\"p\":\"b\"}",
                "{\"t\":\"g\",\"k\":\"scroll\",\"dx\":0,\"dy\":-0.01,\"p\":\"c\"}",
                "{\"t\":\"g\",\"k\":\"scroll\",\"dx\":0,\"dy\":0,\"p\":\"e\"}",
                "{\"t\":\"g\",\"k\":\"scroll\",\"dx\":0,\"dy\":0,\"p\":\"zzz\"}"));
    }

    @Test
    void cuonMangDiemGiuaHaiNgonDeCuaSoDuoiNgonDuocCuon() {
        assertEquals(List.of("scroll 0.0,45.0,c @720,450"), run(
                "{\"t\":\"g\",\"k\":\"scroll\",\"dx\":0,\"dy\":0.05,\"p\":\"c\",\"x\":0.5,\"y\":0.5}"));
    }

    @Test
    void thuPhongTheoPhanTramDoiKhoangCachHaiNgon() {
        List<String> calls = run("{\"t\":\"g\",\"k\":\"zoom\",\"z\":0.1}", "{\"t\":\"g\",\"k\":\"zoom\",\"z\":-0.05}");
        assertEquals(List.of("zoom " + 0.1 * GestureInput.ZOOM_PIXELS_PER_UNIT, "zoom " + -0.05 * GestureInput.ZOOM_PIXELS_PER_UNIT), calls);
    }

    @Test
    void tinHongBiBoQuaVaGiaTriLonBiGioiHan() {
        Recorder r = new Recorder();
        assertNull(GestureInput.handle(json("{\"t\":\"g\",\"k\":\"tap\"}"), SCREEN, r), "thieu toa do");
        assertNull(GestureInput.handle(json("{\"t\":\"g\",\"k\":\"khong-biet\"}"), SCREEN, r));
        assertNull(GestureInput.handle(json("{\"t\":\"g\"}"), SCREEN, r), "thieu k");
        assertTrue(r.calls.isEmpty());
        // dy 5 màn hình một lần là tin hỏng: bị cắt ở nửa màn hình
        assertEquals("scroll 0.0,450.0,c", run("{\"t\":\"g\",\"k\":\"scroll\",\"dx\":0,\"dy\":5}").get(0));
        assertEquals("zoom " + 0.5 * GestureInput.ZOOM_PIXELS_PER_UNIT, run("{\"t\":\"g\",\"k\":\"zoom\",\"z\":99}").get(0));
    }

    @Test
    void lenhGuiChoChuongTrinhPhuCoDinhDangOnDinh() {
        assertEquals("click 10 20", NativeInput.point("click", new Point(10, 20)));
        assertEquals("scroll -1.50 2.25 b", NativeInput.scroll(null, 1.5, -2.25, 'b'));
        assertEquals("scroll -1.50 2.25 b 700 400", NativeInput.scroll(new Point(700, 400), 1.5, -2.25, 'b'));
        assertEquals("zoom 24.00", NativeInput.zoom(24));
        // Không phụ thuộc ngôn ngữ máy (dấu phẩy thập phân)
        java.util.Locale old = java.util.Locale.getDefault();
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag("vi-VN"));
        try {
            assertEquals("scroll -1.50 0.00 c", NativeInput.scroll(null, 1.5, 0, 'c'));
        } finally {
            java.util.Locale.setDefault(old);
        }
    }
}
