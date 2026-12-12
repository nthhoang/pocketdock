package com.pocketdock;

import java.awt.Point;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Đường tương thích cho trang cũ gửi tọa độ từng ngón (tin `touch`); trang mới tự nhận diện cử chỉ (xem GestureInput).
 * Đổi chuỗi sự kiện chạm nhiều ngón (down, move, up) thành thao tác như màn hình cảm ứng:
 * <ul>
 *   <li>Chạm nhanh: nhấp chuột trái (chạm hai lần liên tiếp thành nhấp đúp theo nhịp của hệ điều hành).</li>
 *   <li>Nhấn giữ yên: nhấp chuột phải.</li>
 *   <li>Một ngón kéo: kéo thả (nhấn chuột trái khi ngón bắt đầu di chuyển).</li>
 *   <li>Hai ngón kéo: cuộn dọc hoặc ngang.</li>
 *   <li>Hai ngón chụm/mở: thu phóng (Ctrl cộng lăn chuột).</li>
 * </ul>
 * Lớp thuần Java, không đụng tới Robot nên kiểm thử tự động được. Thời gian truyền vào để test không phải chờ thật.
 */
public final class TouchGesture {

    public enum Kind {
        /** Đưa con trỏ tới (x, y). */
        MOVE,
        /** Nhấn chuột trái. */
        PRESS,
        /** Thả chuột trái. */
        RELEASE,
        /** Nhấp chuột phải tại (x, y). */
        RIGHT_CLICK,
        /** Lăn dọc: x là số nấc, dương là cuộn xuống. */
        WHEEL,
        /** Lăn ngang: x là số nấc, dương là cuộn sang phải. */
        HWHEEL,
        /** Thu phóng: x là số nấc, âm là phóng to. */
        ZOOM
    }

    /** Một thao tác chuột. x, y có nghĩa tùy theo loại (xem {@link Kind}). */
    public record Op(Kind kind, int x, int y) {
        static Op move(Point p) { return new Op(Kind.MOVE, p.x, p.y); }
        static Op press() { return new Op(Kind.PRESS, 0, 0); }
        static Op release() { return new Op(Kind.RELEASE, 0, 0); }
        static Op rightClick(Point p) { return new Op(Kind.RIGHT_CLICK, p.x, p.y); }
        static Op wheel(int notches) { return new Op(Kind.WHEEL, notches, 0); }
        static Op hwheel(int notches) { return new Op(Kind.HWHEEL, notches, 0); }
        static Op zoom(int notches) { return new Op(Kind.ZOOM, notches, 0); }
    }

    /** Ngón di chuyển quá ngưỡng này (điểm ảnh màn hình) thì tính là kéo, không còn là chạm. */
    static final int SLOP_PX = 10;
    /** Nhấn giữ yên từng này thì thành nhấp chuột phải. */
    static final long HOLD_NS = 500_000_000L;
    /** Số điểm ảnh hai ngón di chuyển ứng với một nấc cuộn. */
    static final double SCROLL_PX_PER_NOTCH = 36;
    /** Số điểm ảnh khoảng cách hai ngón đổi ứng với một nấc thu phóng. */
    static final double ZOOM_PX_PER_NOTCH = 40;
    /** Hai ngón phải di chuyển ít nhất chừng này mới xác định là cuộn hay thu phóng. */
    private static final double DECIDE_PX = 12;

    private enum Mode { IDLE, PENDING, DRAG, MULTI, DONE }

    private enum Multi { UNDECIDED, SCROLL, ZOOM }

    private final Map<Integer, Point> fingers = new LinkedHashMap<>();
    private Mode mode = Mode.IDLE;
    private int primaryId;
    private Point start;
    private long downNs;
    private boolean leftPressed;

    // Trạng thái hai ngón
    private int idA;
    private int idB;
    private Multi multi = Multi.UNDECIDED;
    private double lastCx, lastCy, lastDist;
    private double shiftSum, distSum;
    private double scrollAcc, hscrollAcc, zoomAcc;

    public List<Op> onTouch(String action, int id, Point p) {
        return onTouch(action, id, p, System.nanoTime());
    }

    public synchronized List<Op> onTouch(String action, int id, Point p, long nowNs) {
        if (action == null || p == null) return List.of();
        List<Op> ops = new ArrayList<>();
        switch (action) {
            case "down" -> down(id, p, nowNs, ops);
            case "move" -> move(id, p, ops);
            case "up" -> up(id, p, ops);
            default -> { }
        }
        return ops;
    }

    private void down(int id, Point p, long nowNs, List<Op> ops) {
        if (fingers.containsKey(id)) return;
        fingers.put(id, p);
        if (fingers.size() == 1) {
            mode = Mode.PENDING;
            primaryId = id;
            start = p;
            downNs = nowNs;
            multi = Multi.UNDECIDED;
            ops.add(Op.move(p));
            return;
        }
        if (fingers.size() == 2 && mode != Mode.MULTI) {
            if (leftPressed) { // đang kéo bằng ngón đầu: dừng kéo trước khi chuyển sang cử chỉ hai ngón
                leftPressed = false;
                ops.add(Op.release());
            }
            beginMulti(ops);
        }
        // ngón thứ ba trở đi: bỏ qua
    }

    private void beginMulti(List<Op> ops) {
        List<Integer> ids = new ArrayList<>(fingers.keySet());
        idA = ids.get(0);
        idB = ids.get(1);
        mode = Mode.MULTI;
        multi = Multi.UNDECIDED;
        Point a = fingers.get(idA);
        Point b = fingers.get(idB);
        lastCx = (a.x + b.x) / 2.0;
        lastCy = (a.y + b.y) / 2.0;
        lastDist = a.distance(b);
        shiftSum = distSum = 0;
        scrollAcc = hscrollAcc = zoomAcc = 0;
        // Lăn chuột tác động lên cửa sổ dưới con trỏ, nên đưa con trỏ tới giữa hai ngón
        ops.add(new Op(Kind.MOVE, (int) Math.round(lastCx), (int) Math.round(lastCy)));
    }

    private void move(int id, Point p, List<Op> ops) {
        if (!fingers.containsKey(id)) return;
        fingers.put(id, p);
        switch (mode) {
            case PENDING -> {
                if (id == primaryId && p.distance(start) > SLOP_PX) {
                    mode = Mode.DRAG;
                    leftPressed = true;
                    ops.add(Op.press());
                    ops.add(Op.move(p));
                }
            }
            case DRAG -> {
                if (id == primaryId) ops.add(Op.move(p));
            }
            case MULTI -> {
                if (id == idA || id == idB) multiMove(ops);
            }
            default -> { }
        }
    }

    private void multiMove(List<Op> ops) {
        Point a = fingers.get(idA);
        Point b = fingers.get(idB);
        double cx = (a.x + b.x) / 2.0;
        double cy = (a.y + b.y) / 2.0;
        double dist = a.distance(b);
        double dx = cx - lastCx;
        double dy = cy - lastCy;
        double dd = dist - lastDist;
        lastCx = cx;
        lastCy = cy;
        lastDist = dist;

        if (multi == Multi.UNDECIDED) {
            shiftSum += Math.hypot(dx, dy);
            distSum += Math.abs(dd);
            if (Math.max(shiftSum, distSum) < DECIDE_PX) return;
            multi = distSum > shiftSum ? Multi.ZOOM : Multi.SCROLL;
            return; // quãng đường dùng để quyết định không tính vào lần cuộn đầu
        }
        if (multi == Multi.ZOOM) {
            zoomAcc += -dd / ZOOM_PX_PER_NOTCH; // mở hai ngón (dd > 0) là phóng to: lăn lên
            int notches = whole(zoomAcc);
            zoomAcc -= notches;
            if (notches != 0) ops.add(Op.zoom(notches));
        } else {
            // Nội dung đi theo ngón tay: ngón kéo lên thì trang cuộn xuống
            if (Math.abs(dy) >= Math.abs(dx)) {
                scrollAcc += -dy / SCROLL_PX_PER_NOTCH;
                int notches = whole(scrollAcc);
                scrollAcc -= notches;
                if (notches != 0) ops.add(Op.wheel(notches));
            } else {
                hscrollAcc += -dx / SCROLL_PX_PER_NOTCH;
                int notches = whole(hscrollAcc);
                hscrollAcc -= notches;
                if (notches != 0) ops.add(Op.hwheel(notches));
            }
        }
    }

    private static int whole(double v) {
        return v >= 0 ? (int) Math.floor(v) : (int) Math.ceil(v);
    }

    private void up(int id, Point p, List<Op> ops) {
        if (fingers.remove(id) == null) return;
        switch (mode) {
            case PENDING -> {
                if (id == primaryId) {
                    // Chạm nhanh, ngón chưa di chuyển đáng kể: nhấp chuột trái tại điểm chạm xuống
                    ops.add(Op.move(start));
                    ops.add(Op.press());
                    ops.add(Op.release());
                    mode = Mode.DONE;
                }
            }
            case DRAG -> {
                if (id == primaryId) {
                    ops.add(Op.move(p));
                    ops.add(Op.release());
                    leftPressed = false;
                    mode = Mode.DONE;
                }
            }
            case MULTI -> mode = Mode.DONE; // một trong hai ngón nhấc lên: kết thúc cử chỉ
            default -> { }
        }
        if (fingers.isEmpty()) mode = Mode.IDLE;
    }

    /** Gọi định kỳ (khoảng 50 đến 100 ms) để nhận ra nhấn giữ. */
    public List<Op> tick() {
        return tick(System.nanoTime());
    }

    public synchronized List<Op> tick(long nowNs) {
        if (mode == Mode.PENDING && fingers.size() == 1 && nowNs - downNs >= HOLD_NS) {
            mode = Mode.DONE;
            return List.of(Op.rightClick(start));
        }
        return List.of();
    }

    /** Thả chuột nếu đang nhấn và quên mọi ngón (mất kết nối, đóng phiên, hoặc điện thoại im lặng quá lâu). */
    public synchronized List<Op> releaseAll() {
        boolean wasPressed = leftPressed;
        leftPressed = false;
        fingers.clear();
        mode = Mode.IDLE;
        return wasPressed ? List.of(Op.release()) : List.of();
    }

    /** Chuột trái đang được nhấn (đang kéo). */
    public synchronized boolean isPressed() {
        return leftPressed;
    }

    /** Có ngón nào đang chạm không. */
    public synchronized boolean isActive() {
        return !fingers.isEmpty() || leftPressed;
    }
}
