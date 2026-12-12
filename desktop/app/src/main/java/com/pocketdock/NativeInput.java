package com.pocketdock;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * macOS: gửi lệnh chạm Trợ năng và cuộn CGEvent đến chương trình phụ.
 */
final class NativeInput implements AutoCloseable {

    private final Process process;
    private final OutputStream out;
    private volatile boolean dead;

    private NativeInput(Process process, BufferedReader replies) {
        this.process = process;
        this.out = process.getOutputStream();
        Thread.startVirtualThread(() -> {
            try (replies) {
                String line;
                while ((line = replies.readLine()) != null) {
                    if (line.startsWith("TAP ")) EventLog.add("Cam ung macOS: " + line.substring(4));
                }
            } catch (IOException ignored) {
                // Helper đã đóng ống.
            }
        });
    }

    static NativeInput tryStart() {
        if (!SystemCheck.isMac()) return null;
        Path exe = LoopbackAudio.firstExisting(LoopbackAudio.candidates());
        if (exe == null) return null;
        Process p = null;
        try {
            p = new ProcessBuilder(exe.toString(), "--input").redirectError(ProcessBuilder.Redirect.DISCARD).start();
            BufferedReader replies = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            CompletableFuture<String> first = CompletableFuture.supplyAsync(() -> {
                try {
                    return replies.readLine();
                } catch (IOException e) {
                    return null;
                }
            });
            String line = first.get(4, TimeUnit.SECONDS);
            if ("READY".equals(line)) {
                EventLog.add("Chuot: helper san sang (cham Tro nang, cuon CGEvent)");
                return new NativeInput(p, replies);
            }
            EventLog.add("Chuot: helper chua san sang (" + line + "); se thu lai khi cham");
        } catch (Exception e) {
            EventLog.add("Chuot: khong chay duoc che do nhap CGEvent (" + e + "), dung Robot");
        }
        if (p != null) p.destroyForcibly();
        return null;
    }

    boolean alive() {
        return !dead && process.isAlive();
    }

    /** Gửi một lệnh (không có ký tự xuống dòng). Lỗi ghi thì đánh dấu chết để quay về Robot. */
    synchronized boolean send(String line) {
        if (!alive()) return false;
        try {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            return true;
        } catch (IOException e) {
            dead = true;
            EventLog.add("Chuot: mat ket noi toi chuong trinh phu nhap, quay ve Robot");
            return false;
        }
    }

    static String point(String command, java.awt.Point p) {
        return command + " " + p.x + " " + p.y;
    }

    static String tap(String command, java.awt.Point p, boolean compatible) {
        return point(command, p) + (compatible ? " mouse" : " accessibility");
    }

    static String scroll(java.awt.Point at, double dx, double dy, char phase) {
        // Giá trị gửi sang helper là độ dịch của vùng nhìn, ngược với dịch chuyển của ngón tay.
        String base = String.format(Locale.ROOT, "scroll %.2f %.2f %c", 0.0 - dx, 0.0 - dy, phase);
        return at == null ? base : base + " " + at.x + " " + at.y;
    }

    static String zoom(double amount) {
        return String.format(Locale.ROOT, "zoom %.2f", amount);
    }

    @Override
    public void close() {
        dead = true;
        try {
            out.close();
        } catch (IOException ignored) {
            // đóng ống để chương trình phụ tự thoát
        }
        try {
            if (!process.waitFor(1, TimeUnit.SECONDS)) process.destroyForcibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }
}
