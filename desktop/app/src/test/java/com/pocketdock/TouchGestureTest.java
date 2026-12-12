package com.pocketdock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Point;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TouchGestureTest {

    private static final long MS = 1_000_000L;

    private static TouchGesture.Op move(int x, int y) {
        return new TouchGesture.Op(TouchGesture.Kind.MOVE, x, y);
    }

    private static final TouchGesture.Op PRESS = new TouchGesture.Op(TouchGesture.Kind.PRESS, 0, 0);
    private static final TouchGesture.Op RELEASE = new TouchGesture.Op(TouchGesture.Kind.RELEASE, 0, 0);

    private static List<TouchGesture.Op> all(List<TouchGesture.Op>... parts) {
        List<TouchGesture.Op> out = new ArrayList<>();
        for (List<TouchGesture.Op> p : parts) out.addAll(p);
        return out;
    }

    @Test
    void chamNhanhLaNhapChuotTrai() {
        TouchGesture g = new TouchGesture();
        assertEquals(List.of(move(100, 200)), g.onTouch("down", 1, new Point(100, 200), 0));
        // ngón rung nhẹ dưới ngưỡng vẫn là chạm
        assertTrue(g.onTouch("move", 1, new Point(103, 202), 30 * MS).isEmpty());
        assertEquals(List.of(move(100, 200), PRESS, RELEASE), g.onTouch("up", 1, new Point(103, 202), 80 * MS));
        assertFalse(g.isActive());
    }

    @Test
    void keoMotNgonLaKeoTha() {
        TouchGesture g = new TouchGesture();
        g.onTouch("down", 1, new Point(10, 10), 0);
        assertEquals(List.of(PRESS, move(40, 50)), g.onTouch("move", 1, new Point(40, 50), 20 * MS));
        assertTrue(g.isPressed());
        assertEquals(List.of(move(60, 70)), g.onTouch("move", 1, new Point(60, 70), 40 * MS));
        assertEquals(List.of(move(70, 80), RELEASE), g.onTouch("up", 1, new Point(70, 80), 60 * MS));
        assertFalse(g.isPressed());
    }

    @Test
    void nhanGiuYenLaNhapChuotPhaiVaNhacLenKhongNhapThem() {
        TouchGesture g = new TouchGesture();
        g.onTouch("down", 1, new Point(50, 60), 0);
        assertTrue(g.tick(400 * MS).isEmpty());
        assertEquals(List.of(new TouchGesture.Op(TouchGesture.Kind.RIGHT_CLICK, 50, 60)), g.tick(500 * MS));
        assertTrue(g.tick(900 * MS).isEmpty(), "chi nhap phai mot lan");
        assertTrue(g.onTouch("up", 1, new Point(50, 60), 1000 * MS).isEmpty(), "nhac len khong nhap trai");
        assertFalse(g.isActive());
    }

    @Test
    void daKeoThiNhanGiuKhongThanhNhapPhai() {
        TouchGesture g = new TouchGesture();
        g.onTouch("down", 1, new Point(0, 0), 0);
        g.onTouch("move", 1, new Point(30, 0), 100 * MS);
        assertTrue(g.tick(900 * MS).isEmpty());
    }

    @Test
    void haiNgonKeoLenLaCuonXuong() {
        TouchGesture g = new TouchGesture();
        g.onTouch("down", 1, new Point(100, 400), 0);
        List<TouchGesture.Op> start = g.onTouch("down", 2, new Point(200, 400), 10 * MS);
        assertEquals(List.of(move(150, 400)), start);
        // Quãng đầu chỉ để xác định cử chỉ (không cuộn)
        List<TouchGesture.Op> ops = new ArrayList<>();
        for (int y = 380; y >= 200; y -= 20) {
            ops.addAll(g.onTouch("move", 1, new Point(100, y), 20 * MS));
            ops.addAll(g.onTouch("move", 2, new Point(200, y), 21 * MS));
        }
        assertFalse(ops.isEmpty());
        for (TouchGesture.Op op : ops) {
            assertEquals(TouchGesture.Kind.WHEEL, op.kind());
            assertTrue(op.x() > 0, "ngon keo len thi trang cuon xuong (nac duong)");
        }
    }

    @Test
    void haiNgonKeoSangTraiLaCuonNgangPhai() {
        TouchGesture g = new TouchGesture();
        g.onTouch("down", 1, new Point(500, 100), 0);
        g.onTouch("down", 2, new Point(500, 200), 10 * MS);
        List<TouchGesture.Op> ops = new ArrayList<>();
        for (int x = 480; x >= 200; x -= 20) {
            ops.addAll(g.onTouch("move", 1, new Point(x, 100), 20 * MS));
            ops.addAll(g.onTouch("move", 2, new Point(x, 200), 21 * MS));
        }
        assertFalse(ops.isEmpty());
        assertTrue(ops.stream().allMatch(o -> o.kind() == TouchGesture.Kind.HWHEEL && o.x() > 0));
    }

    @Test
    void moHaiNgonLaPhongToVaChumLaThuNho() {
        TouchGesture g = new TouchGesture();
        g.onTouch("down", 1, new Point(400, 300), 0);
        g.onTouch("down", 2, new Point(500, 300), 10 * MS);
        List<TouchGesture.Op> out = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            out.addAll(g.onTouch("move", 1, new Point(400 - i * 15, 300), 20 * MS));
            out.addAll(g.onTouch("move", 2, new Point(500 + i * 15, 300), 21 * MS));
        }
        assertFalse(out.isEmpty());
        assertTrue(out.stream().allMatch(o -> o.kind() == TouchGesture.Kind.ZOOM && o.x() < 0), "mo ngon la phong to (nac am)");

        TouchGesture h = new TouchGesture();
        h.onTouch("down", 1, new Point(200, 300), 0);
        h.onTouch("down", 2, new Point(500, 300), 10 * MS);
        List<TouchGesture.Op> in = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            in.addAll(h.onTouch("move", 1, new Point(200 + i * 15, 300), 20 * MS));
            in.addAll(h.onTouch("move", 2, new Point(500 - i * 15, 300), 21 * MS));
        }
        assertFalse(in.isEmpty());
        assertTrue(in.stream().allMatch(o -> o.kind() == TouchGesture.Kind.ZOOM && o.x() > 0), "chum ngon la thu nho (nac duong)");
    }

    @Test
    void ngonThuHaiDenKhiDangKeoThiThaChuotTruoc() {
        TouchGesture g = new TouchGesture();
        g.onTouch("down", 1, new Point(10, 10), 0);
        g.onTouch("move", 1, new Point(60, 10), 10 * MS);
        assertTrue(g.isPressed());
        List<TouchGesture.Op> ops = g.onTouch("down", 2, new Point(100, 10), 20 * MS);
        assertEquals(RELEASE, ops.get(0));
        assertFalse(g.isPressed());
    }

    @Test
    void nhacMotTrongHaiNgonKetThucCuChiVaKhongSinhNhapChuot() {
        TouchGesture g = new TouchGesture();
        g.onTouch("down", 1, new Point(0, 0), 0);
        g.onTouch("down", 2, new Point(100, 0), 10 * MS);
        assertTrue(g.onTouch("up", 1, new Point(0, 0), 50 * MS).isEmpty());
        assertTrue(g.onTouch("move", 2, new Point(100, 80), 60 * MS).isEmpty());
        assertTrue(g.onTouch("up", 2, new Point(100, 80), 70 * MS).isEmpty());
        assertFalse(g.isActive());
        // Cử chỉ mới sau đó vẫn hoạt động
        assertEquals(List.of(move(5, 5), PRESS, RELEASE), all(
                List.of(move(5, 5)).subList(0, 0),
                g.onTouch("down", 3, new Point(5, 5), 100 * MS).subList(0, 0),
                g.onTouch("up", 3, new Point(5, 5), 150 * MS)));
    }

    @Test
    void ngonThuBaBiBoQua() {
        TouchGesture g = new TouchGesture();
        g.onTouch("down", 1, new Point(0, 0), 0);
        g.onTouch("down", 2, new Point(100, 0), 5 * MS);
        assertTrue(g.onTouch("down", 3, new Point(50, 50), 8 * MS).isEmpty());
        assertTrue(g.onTouch("move", 3, new Point(60, 60), 9 * MS).isEmpty());
    }

    @Test
    void diChuyenKhongNhanThiBoQua() {
        TouchGesture g = new TouchGesture();
        assertTrue(g.onTouch("move", 1, new Point(1, 1), 0).isEmpty());
        assertTrue(g.onTouch("up", 1, new Point(1, 1), 0).isEmpty());
    }

    @Test
    void hanhDongLaHoacRongThiBoQua() {
        TouchGesture g = new TouchGesture();
        assertTrue(g.onTouch("zoom", 1, new Point(1, 1), 0).isEmpty());
        assertTrue(g.onTouch(null, 1, new Point(1, 1), 0).isEmpty());
        assertTrue(g.onTouch("down", 1, null, 0).isEmpty());
        assertFalse(g.isActive());
    }

    @Test
    void thaTatCaKhiDangKeoVaQuenMoiNgon() {
        TouchGesture g = new TouchGesture();
        assertTrue(g.releaseAll().isEmpty());
        g.onTouch("down", 1, new Point(1, 1), 0);
        g.onTouch("move", 1, new Point(50, 1), 10 * MS);
        assertEquals(List.of(RELEASE), g.releaseAll());
        assertFalse(g.isActive());
        assertTrue(g.releaseAll().isEmpty());
        // Sau khi quên, một lần chạm mới vẫn nhận
        assertEquals(List.of(move(9, 9)), g.onTouch("down", 2, new Point(9, 9), 20 * MS));
    }
}
