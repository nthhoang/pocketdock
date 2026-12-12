package com.pocketdock;

import java.awt.Point;

/** Những thao tác con trỏ mà cử chỉ cảm ứng từ điện thoại được dịch thành. Tọa độ là điểm màn hình. */
public interface PointerSink {
    /** Đưa con trỏ tới p (không nhấn). */
    void hover(Point p);

    /** Kích hoạt điều khiển tại p. */
    void tap(Point p);

    /** Mở menu ngữ cảnh tại p. */
    void rightClick(Point p);

    void dragStart(Point p);

    void dragMove(Point p);

    void dragEnd(Point p);

    /**
     * dx, dy là số điểm màn hình ngón tay vừa dịch (dy dương khi ngón đi xuống).
     * phase là 'b' (bắt đầu), 'c' (đang cuộn) hoặc 'e' (kết thúc). at là điểm giữa hai ngón (cửa sổ dưới điểm đó được cuộn),
     * null nếu không rõ thì cuộn cửa sổ dưới con trỏ. Con trỏ chuột thật được trả về chỗ cũ sau khi cuộn.
     */
    void scroll(Point at, double dx, double dy, char phase);

    /** Thu phóng: dương là phóng to. Đơn vị là điểm ảnh lăn chuột tương đương. */
    void zoom(double amount);
}
