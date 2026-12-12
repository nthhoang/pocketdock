package com.pocketdock;

import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Điều khiển chuột thật bằng java.awt.Robot theo tọa độ chạm từ điện thoại.
 * Mặc định bật trên Windows và macOS (macOS cần quyền Trợ năng/Accessibility). Biến môi trường POCKETDOCK_MOUSE: "real" ép bật, "off" hoặc "test" ép tắt.
 * Mọi thao tác Robot chạy trên một luồng riêng để không làm đứng giao diện.
 * Robot không điều khiển được cửa sổ đang chạy bằng quyền quản trị.
 */
public final class MouseController implements PointerSink {

    // Giữ yên ngón tay không sinh tin chạm, nên chỉ thả chuột khi điện thoại im lặng hẳn (không cả nhịp tim)
    private static final long STUCK_NS = 4_000_000_000L;
    private static final long NATIVE_RETRY_NS = TimeUnit.SECONDS.toNanos(2);
    private static final int MAX_ERRORS_LOGGED = 5;

    private final Robot robot;
    private final boolean mac = SystemCheck.isMac();
    private NativeInput nativeInput; // sau khi tạo chỉ truy cập trên executor
    private long nextNativeAttemptNs = System.nanoTime() + NATIVE_RETRY_NS;
    private final TouchGesture gesture = new TouchGesture();
    private double wheelCarry;
    private double hwheelCarry;
    private double zoomCarry;
    private boolean remoteScrolling;
    private volatile boolean dragging;
    private volatile boolean compatibleClicks = compatibleClicksDefault();
    private final ScheduledExecutorService executor;
    private volatile long lastEventNs = System.nanoTime();
    private volatile boolean closed;
    private int errorsLogged;

    private MouseController(Robot robot, NativeInput nativeInput) {
        this.robot = robot;
        this.nativeInput = nativeInput;
        this.executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "mouse-robot");
            t.setDaemon(true);
            return t;
        });
        executor.scheduleWithFixedDelay(this::watchdog, 50, 50, TimeUnit.MILLISECONDS);
    }

    public static boolean enabled() {
        String mode = System.getenv("POCKETDOCK_MOUSE");
        if ("off".equalsIgnoreCase(mode) || "test".equalsIgnoreCase(mode)) return false;
        if ("real".equalsIgnoreCase(mode)) return true;
        return SystemCheck.isDesktopPlatform();
    }

    static boolean compatibleClicksDefault() {
        return "mouse".equals(System.getenv("POCKETDOCK_TAP_MODE"));
    }

    void setCompatibleClicks(boolean enabled) {
        compatibleClicks = enabled;
    }

    /** Trả về null nếu không bật hoặc không tạo được Robot (khi đó chỉ ghi log). */
    public static MouseController tryCreate() {
        if (!enabled()) return null;
        try {
            if (GraphicsEnvironment.isHeadless()) {
                EventLog.add("Chuot: moi truong khong co giao dien (headless), khong dieu khien chuot that");
                return null;
            }
            Robot robot = new Robot();
            robot.setAutoDelay(0);
            return new MouseController(robot, NativeInput.tryStart());
        } catch (Throwable t) {
            EventLog.add("Chuot: khong tao duoc Robot (" + t + ")");
            return null;
        }
    }

    /** Vùng logic của màn hình chính theo AWT, cùng hệ tọa độ với Robot (cách làm đã đo ở W1). */
    public TouchMapper.Bounds bounds() {
        Rectangle b = GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getDefaultScreenDevice().getDefaultConfiguration().getBounds();
        return new TouchMapper.Bounds(b.x, b.y, b.width, b.height);
    }

    public void handle(String action, int id, Point p) {
        if (closed) return;
        lastEventNs = System.nanoTime();
        submit(gesture.onTouch(action, id, p));
    }

    /** Mọi tin từ điện thoại (nhịp tim, ping...) chứng tỏ ngón tay còn giữ được; chỉ gia hạn khi đang nhấn. */
    public void keepAlive() {
        lastEventNs = System.nanoTime();
    }

    // ---------- cử chỉ nhận diện sẵn từ điện thoại (PointerSink) ----------

    @Override public void hover(Point p) {
        run(() -> {
            if (nativeInput != null && nativeInput.send(NativeInput.point("move", p))) return;
            robot.mouseMove(p.x, p.y);
        });
    }

    /** Vị trí con trỏ chuột thật lúc này, hoặc null nếu không đọc được. */
    private static Point cursor() {
        java.awt.PointerInfo info = java.awt.MouseInfo.getPointerInfo();
        return info == null ? null : info.getLocation();
    }

    private void restoreCursor(Point saved) {
        if (saved != null) apply(new TouchGesture.Op(TouchGesture.Kind.MOVE, saved.x, saved.y));
    }

    @Override public void tap(Point p) {
        run(() -> {
            if (mac) {
                sendMacTap("tap", p);
                return;
            }
            Point saved = cursor();
            apply(new TouchGesture.Op(TouchGesture.Kind.MOVE, p.x, p.y));
            apply(new TouchGesture.Op(TouchGesture.Kind.PRESS, 0, 0));
            apply(new TouchGesture.Op(TouchGesture.Kind.RELEASE, 0, 0));
            restoreCursor(saved);
        });
    }

    @Override public void rightClick(Point p) {
        run(() -> {
            if (mac) {
                sendMacTap("rclick", p);
                return;
            }
            Point saved = cursor();
            apply(new TouchGesture.Op(TouchGesture.Kind.RIGHT_CLICK, p.x, p.y));
            restoreCursor(saved);
        });
    }

    private void sendMacTap(String command, Point point) {
        String tap = NativeInput.tap(command, point, compatibleClicks);
        if (nativeInput != null && nativeInput.send(tap)) return;
        long now = System.nanoTime();
        if (now - nextNativeAttemptNs < 0) return;
        if (nativeInput != null) nativeInput.close();
        nativeInput = NativeInput.tryStart();
        nextNativeAttemptNs = System.nanoTime() + NATIVE_RETRY_NS;
        if (nativeInput != null) nativeInput.send(tap);
    }

    @Override public void dragStart(Point p) {
        dragging = true;
        run(() -> {
            if (nativeInput != null) {
                nativeInput.send(NativeInput.point("move", p));
                if (nativeInput.send(NativeInput.point("down", p))) return;
            }
            apply(new TouchGesture.Op(TouchGesture.Kind.MOVE, p.x, p.y));
            apply(new TouchGesture.Op(TouchGesture.Kind.PRESS, 0, 0));
        });
    }

    @Override public void dragMove(Point p) {
        run(() -> {
            if (nativeInput != null && nativeInput.send(NativeInput.point("drag", p))) return;
            apply(new TouchGesture.Op(TouchGesture.Kind.MOVE, p.x, p.y));
        });
    }

    @Override public void dragEnd(Point p) {
        dragging = false;
        run(() -> {
            if (nativeInput != null && nativeInput.send(NativeInput.point("up", p))) return;
            apply(new TouchGesture.Op(TouchGesture.Kind.MOVE, p.x, p.y));
            apply(new TouchGesture.Op(TouchGesture.Kind.RELEASE, 0, 0));
        });
    }

    /** Số điểm ảnh ngón tay dịch ứng với một nấc lăn khi phải dùng Robot (không có cuộn pixel). */
    static final double ROBOT_PIXELS_PER_NOTCH = 36;

    private Point scrollSavedCursor;

    @Override public void scroll(Point at, double dx, double dy, char phase) {
        run(() -> applyScroll(at, dx, dy, phase));
    }

    private void applyScroll(Point at, double dx, double dy, char phase) {
        // Kết thúc cuộn Robot đang dở bằng cùng backend, kể cả khi helper vừa sẵn sàng.
        if (scrollSavedCursor == null && nativeInput != null
                && nativeInput.send(NativeInput.scroll(at, dx, dy, phase))) return;
        // Robot lăn cửa sổ dưới con trỏ: đưa con trỏ tới giữa hai ngón khi bắt đầu, trả về chỗ cũ khi kết thúc
        if (at != null && scrollSavedCursor == null) {
            scrollSavedCursor = cursor();
            apply(new TouchGesture.Op(TouchGesture.Kind.MOVE, at.x, at.y));
        }
        // Robot dùng chiều dịch vùng nhìn; nội dung đi cùng chiều với ngón tay.
        wheelCarry -= dy / ROBOT_PIXELS_PER_NOTCH;
        hwheelCarry -= dx / ROBOT_PIXELS_PER_NOTCH;
        int v = (int) wheelCarry;
        int h = (int) hwheelCarry;
        wheelCarry -= v;
        hwheelCarry -= h;
        if (Math.abs(dy) >= Math.abs(dx)) {
            if (v != 0) apply(new TouchGesture.Op(TouchGesture.Kind.WHEEL, v, 0));
        } else if (h != 0) {
            apply(new TouchGesture.Op(TouchGesture.Kind.HWHEEL, h, 0));
        }
        if (phase == 'e') {
            wheelCarry = hwheelCarry = 0;
            restoreCursor(scrollSavedCursor);
            scrollSavedCursor = null;
        }
    }

    void remoteInput(RemoteInput.Command command, BooleanSupplier active, Consumer<Boolean> reply) {
        run(() -> {
            if (!active.getAsBoolean()) return;
            try {
                applyRemoteInput(command);
                if (command instanceof RemoteInput.Text) reply.accept(true);
            } catch (RuntimeException e) {
                if (errorsLogged < MAX_ERRORS_LOGGED) {
                    errorsLogged++;
                    EventLog.add("Loi dieu khien tu xa: " + e.getClass().getSimpleName());
                }
                if (command instanceof RemoteInput.Text) reply.accept(false);
            }
        });
    }

    private void applyRemoteInput(RemoteInput.Command command) {
        switch (command) {
            case RemoteInput.Delta delta -> {
                if (delta.scroll()) {
                    applyScroll(null, delta.x(), delta.y(), remoteScrolling ? 'c' : 'b');
                    remoteScrolling = true;
                } else {
                    endRemoteScroll();
                    Point position = cursor();
                    if (position != null) robot.mouseMove(position.x + delta.x(), position.y + delta.y());
                }
            }
            case RemoteInput.ScrollEnd ignored -> endRemoteScroll();
            case RemoteInput.Click click -> {
                endRemoteScroll();
                clickAtCursor(click.secondary());
            }
            case RemoteInput.Key key -> pressKey(key.code(), key.shortcut());
            case RemoteInput.Text text -> {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text.value()), null);
                pressKey(KeyEvent.VK_V, true);
            }
        }
    }

    private void clickAtCursor(boolean secondary) {
        if (mac) {
            if (nativeInput != null && nativeInput.send(secondary ? "right-click-here" : "click-here")) return;
            Point position = cursor();
            // Robot trên macOS dùng vị trí nó đã đặt gần nhất khi phát nút chuột.
            if (position != null) robot.mouseMove(position.x, position.y);
        }
        int button = secondary ? InputEvent.BUTTON3_DOWN_MASK : InputEvent.BUTTON1_DOWN_MASK;
        robot.mousePress(button);
        robot.mouseRelease(button);
    }

    private void pressKey(int code, boolean shortcut) {
        Runnable tap = () -> {
            robot.keyPress(code);
            robot.keyRelease(code);
        };
        if (shortcut) withKey(mac ? KeyEvent.VK_META : KeyEvent.VK_CONTROL, tap);
        else tap.run();
    }

    private void endRemoteScroll() {
        if (!remoteScrolling) return;
        remoteScrolling = false;
        applyScroll(null, 0, 0, 'e');
    }

    @Override public void zoom(double amount) {
        run(() -> {
            if (nativeInput != null && nativeInput.send(NativeInput.zoom(amount))) return;
            zoomCarry += -amount / ROBOT_PIXELS_PER_NOTCH; // phóng to (dương) là lăn lên (âm)
            int notches = (int) zoomCarry;
            zoomCarry -= notches;
            if (notches != 0) apply(new TouchGesture.Op(TouchGesture.Kind.ZOOM, notches, 0));
        });
    }

    private void run(Runnable task) {
        if (closed) return;
        lastEventNs = System.nanoTime();
        try {
            executor.execute(task);
        } catch (RejectedExecutionException ignored) {
            // đã đóng
        }
    }

    public void releaseAll() {
        submit(gesture.releaseAll());
        run(this::endRemoteScroll);
        if (dragging) {
            dragging = false;
            run(() -> {
                if (nativeInput != null && nativeInput.send("up 0 0")) return;
                apply(new TouchGesture.Op(TouchGesture.Kind.RELEASE, 0, 0));
            });
        }
    }

    public synchronized void close() {
        if (closed) return;
        releaseAll();
        closed = true;
        // Dọn helper trên chính luồng sở hữu nó, sau các thao tác đã xếp hàng.
        executor.execute(() -> {
            if (nativeInput != null) nativeInput.close();
        });
        executor.shutdown();
        try {
            executor.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void watchdog() {
        for (TouchGesture.Op op : gesture.tick()) apply(op); // nhấn giữ thành nhấp chuột phải
        if ((gesture.isActive() || dragging) && System.nanoTime() - lastEventNs > STUCK_NS) {
            EventLog.add("Chuot: dien thoai im lang qua 4 giay, tha chuot");
            for (TouchGesture.Op op : gesture.releaseAll()) apply(op);
            if (dragging) {
                dragging = false;
                if (nativeInput == null || !nativeInput.send("up 0 0")) apply(new TouchGesture.Op(TouchGesture.Kind.RELEASE, 0, 0));
            }
        }
    }

    private void submit(List<TouchGesture.Op> ops) {
        if (ops.isEmpty()) return;
        try {
            executor.execute(() -> {
                for (TouchGesture.Op op : ops) apply(op);
            });
        } catch (RejectedExecutionException ignored) {
            // da dong
        }
    }

    private void withKey(int keyCode, Runnable action) {
        robot.keyPress(keyCode);
        try {
            action.run();
        } finally {
            robot.keyRelease(keyCode);
        }
    }

    private void apply(TouchGesture.Op op) {
        try {
            switch (op.kind()) {
                case MOVE -> robot.mouseMove(op.x(), op.y());
                case PRESS -> robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
                case RELEASE -> robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
                case RIGHT_CLICK -> {
                    robot.mouseMove(op.x(), op.y());
                    robot.mousePress(InputEvent.BUTTON3_DOWN_MASK);
                    robot.mouseRelease(InputEvent.BUTTON3_DOWN_MASK);
                }
                case WHEEL -> robot.mouseWheel(op.x());
                case HWHEEL -> withKey(KeyEvent.VK_SHIFT, () -> robot.mouseWheel(op.x())); // Shift + lăn = cuộn ngang
                case ZOOM -> withKey(KeyEvent.VK_CONTROL, () -> robot.mouseWheel(op.x())); // Ctrl + lăn: quy ước thu phóng
            }
        } catch (Throwable t) {
            if (errorsLogged < MAX_ERRORS_LOGGED) {
                errorsLogged++;
                EventLog.add("Chuot: loi Robot khi " + op.kind() + ": " + t);
            }
        }
    }
}
