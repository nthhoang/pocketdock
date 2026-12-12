package com.pocketdock;

import dev.onvoid.webrtc.media.MediaDevices;
import dev.onvoid.webrtc.media.audio.AudioDevice;
import dev.onvoid.webrtc.media.video.VideoDevice;
import dev.onvoid.webrtc.media.video.desktop.DesktopSource;
import dev.onvoid.webrtc.media.video.desktop.ScreenCapturer;

import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Các mục kiểm tra chỉ có ý nghĩa trên macOS. SystemCheck.platformParts() gọi vào đây khi chạy trên Mac.
 * Quyền của macOS (Ghi màn hình, Trợ năng) được đọc qua chương trình phụ pocketdock-audio-helper,
 * vì Java không gọi trực tiếp được CGPreflightScreenCaptureAccess / AXIsProcessTrusted.
 */
final class MacChecks {

    static final String NAME_SCREEN = "Quyền Ghi màn hình và chụp màn hình";
    static final String NAME_MOUSE = "Quyền Trợ năng (điều khiển chuột)";
    static final String NAME_AUDIO = "Âm thanh máy Mac (ScreenCaptureKit) và BlackHole";
    static final String NAME_OBS = "Webcam ảo (OBS Virtual Camera)";

    static final String SETTINGS_SCREEN = "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture";
    static final String SETTINGS_ACCESSIBILITY = "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility";

    /** Kết quả đọc quyền: null nghĩa là không rõ (không có chương trình phụ). */
    record Permissions(Boolean screen, Boolean accessibility) { }

    private MacChecks() {}

    static List<SystemCheck.Result> all() {
        Permissions perms = readPermissions();
        List<SystemCheck.Result> out = new ArrayList<>();
        out.add(safe(NAME_SCREEN, () -> screen(perms)));
        out.add(safe(NAME_MOUSE, () -> mouse(perms)));
        out.add(safe(NAME_AUDIO, MacChecks::audioAndBlackHole));
        out.add(safe(NAME_OBS, MacChecks::obsCamera));
        return out;
    }

    private static SystemCheck.Result safe(String name, Supplier<SystemCheck.Result> check) {
        try {
            return check.get();
        } catch (Throwable t) {
            return new SystemCheck.Result(name, SystemCheck.Status.FAIL, "Không kiểm tra được: " + t, "");
        }
    }

    // ---------- quyền macOS ----------

    static Permissions readPermissions() {
        Path helper = LoopbackAudio.firstExisting(LoopbackAudio.candidates());
        if (helper == null) return new Permissions(null, null);
        return parsePermissions(run(helper, 5, "--permissions"));
    }

    /** Đọc dòng "screen=yes accessibility=no" do chương trình phụ in ra. */
    static Permissions parsePermissions(String output) {
        Boolean screen = null;
        Boolean access = null;
        if (output != null) {
            for (String part : output.trim().split("\\s+")) {
                String p = part.toLowerCase(Locale.ROOT);
                if (p.startsWith("screen=")) screen = p.endsWith("=yes");
                else if (p.startsWith("accessibility=")) access = p.endsWith("=yes");
            }
        }
        return new Permissions(screen, access);
    }

    /** Hiện hộp thoại xin quyền của macOS và mở đúng trang Cài đặt hệ thống. Trả về mô tả cho người dùng. */
    static String requestPermissions() {
        Path helper = LoopbackAudio.firstExisting(LoopbackAudio.candidates());
        StringBuilder sb = new StringBuilder();
        Permissions before = helper == null ? new Permissions(null, null) : readPermissions();
        if (helper != null) {
            if (!Boolean.TRUE.equals(before.screen())) run(helper, 10, "--request-screen");
            if (!Boolean.TRUE.equals(before.accessibility())) run(helper, 10, "--request-accessibility");
        }
        if (!Boolean.TRUE.equals(before.screen())) {
            openUrl(SETTINGS_SCREEN);
            sb.append("Bật PocketDock trong Cài đặt hệ thống > Quyền riêng tư & Bảo mật > Ghi màn hình & âm thanh hệ thống. ");
        }
        if (!Boolean.TRUE.equals(before.accessibility())) {
            openUrl(SETTINGS_ACCESSIBILITY);
            sb.append("Bật PocketDock trong mục Trợ năng để điều khiển chuột. ");
        }
        if (sb.length() == 0) return "Đã có đủ quyền Ghi màn hình và Trợ năng.";
        sb.append("Sau khi bật quyền, thoát hẳn PocketDock (Cmd+Q) rồi mở lại.");
        return sb.toString();
    }

    static void openUrl(String url) {
        try {
            new ProcessBuilder("open", url).start();
        } catch (IOException e) {
            EventLog.add("Khong mo duoc Cai dat he thong: " + e.getMessage());
        }
    }

    // ---------- chụp màn hình ----------

    static SystemCheck.Result screen(Permissions perms) {
        if (Boolean.FALSE.equals(perms.screen())) {
            return new SystemCheck.Result(NAME_SCREEN, SystemCheck.Status.FAIL,
                    "Chưa có quyền Ghi màn hình (Screen Recording); điện thoại sẽ chỉ thấy hình thử hoặc hình đen",
                    "Bấm \"Cấp quyền macOS\", bật PocketDock (hoặc Terminal khi chạy bằng Gradle) trong "
                            + "Quyền riêng tư & Bảo mật > Ghi màn hình, rồi mở lại ứng dụng.");
        }
        RtcRuntime.factory(); // phải có bộ nhà máy WebRTC trước khi dùng ScreenCapturer
        List<DesktopSource> screens;
        ScreenCapturer capturer = new ScreenCapturer();
        try {
            screens = capturer.getDesktopSources();
        } finally {
            capturer.dispose();
        }
        if (screens.isEmpty()) {
            return new SystemCheck.Result(NAME_SCREEN, SystemCheck.Status.FAIL, "Không tìm thấy màn hình nào để chụp",
                    "Kiểm tra quyền Ghi màn hình và máy không ở màn hình khóa.");
        }
        String title = screens.get(0).title == null || screens.get(0).title.isBlank()
                ? "màn hình chính" : screens.get(0).title;
        String detail = screens.size() + " màn hình, chụp được \"" + title + "\"" + scaleText();
        if (perms.screen() == null) {
            return new SystemCheck.Result(NAME_SCREEN, SystemCheck.Status.WARN, detail + "; không đọc được quyền (thiếu chương trình phụ)",
                    "Dùng bản PocketDock.app đóng gói hoặc build desktop/audio-helper-mac/build.sh.");
        }
        return new SystemCheck.Result(NAME_SCREEN, SystemCheck.Status.OK, detail, "");
    }

    private static String scaleText() {
        if (GraphicsEnvironment.isHeadless()) return "";
        GraphicsConfiguration gc = GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getDefaultScreenDevice().getDefaultConfiguration();
        Rectangle b = gc.getBounds();
        long percent = Math.round(gc.getDefaultTransform().getScaleX() * 100);
        return "; vùng chuột " + b.width + "x" + b.height + " điểm, Retina " + percent + "%";
    }

    // ---------- chuột ----------

    static SystemCheck.Result mouse(Permissions perms) {
        if (GraphicsEnvironment.isHeadless()) {
            return new SystemCheck.Result(NAME_MOUSE, SystemCheck.Status.FAIL, "Môi trường không có giao diện đồ họa", "");
        }
        if (Boolean.TRUE.equals(perms.accessibility())) {
            return new SystemCheck.Result(NAME_MOUSE, SystemCheck.Status.OK, "Đã có quyền Trợ năng, chạm trên điện thoại điều khiển được chuột", "");
        }
        if (Boolean.FALSE.equals(perms.accessibility())) {
            return new SystemCheck.Result(NAME_MOUSE, SystemCheck.Status.WARN,
                    "Chưa có quyền Trợ năng; macOS sẽ bỏ qua thao tác chuột từ điện thoại",
                    "Bấm \"Cấp quyền macOS\" rồi bật PocketDock (hoặc Terminal) trong Quyền riêng tư & Bảo mật > Trợ năng.");
        }
        return new SystemCheck.Result(NAME_MOUSE, SystemCheck.Status.WARN, "Không đọc được quyền Trợ năng (thiếu chương trình phụ)",
                "Kiểm tra trong Cài đặt hệ thống > Quyền riêng tư & Bảo mật > Trợ năng.");
    }

    // ---------- âm thanh và BlackHole ----------

    static SystemCheck.Result audioAndBlackHole() {
        Path exe = LoopbackAudio.firstExisting(LoopbackAudio.candidates());
        String verdict = null;
        String audioText;
        if (exe == null) {
            audioText = "không thấy " + LoopbackAudio.helperName();
        } else if (LoopbackAudio.isStreaming()) {
            // Đang truyền âm thanh nghĩa là ScreenCaptureKit đã chạy tốt; mở thêm luồng thử sẽ làm đứt luồng đang dùng.
            verdict = "đang truyền âm thanh máy sang điện thoại";
            audioText = "lấy được âm thanh máy (" + verdict + ")";
        } else {
            String probe = run(exe, 12, "--probe");
            verdict = WindowsChecks.probeVerdict(probe);
            audioText = verdict != null ? "lấy được âm thanh máy (" + verdict + ")" : "chưa lấy được âm thanh máy: " + probe;
        }
        RtcRuntime.factory();
        List<String> names = new ArrayList<>();
        for (AudioDevice d : MediaDevices.getAudioRenderDevices()) names.add(d.getName());
        int index = MicRouting.choose(names, MicRouting.wanted());
        String micText = index >= 0
                ? "tiếng micro điện thoại đi vào: " + names.get(index)
                : "chưa thấy thiết bị phát chứa \"" + MicRouting.wanted() + "\"";

        if (verdict == null) {
            return new SystemCheck.Result(NAME_AUDIO, SystemCheck.Status.FAIL, capitalize(audioText) + "; " + micText,
                    exe == null ? "Dùng bản PocketDock.app đóng gói hoặc chạy desktop/audio-helper-mac/build.sh."
                            : "Cần macOS 13 trở lên và quyền Ghi màn hình & âm thanh hệ thống.");
        }
        if (index < 0) {
            return new SystemCheck.Result(NAME_AUDIO, SystemCheck.Status.WARN, capitalize(audioText) + "; " + micText,
                    "Cài BlackHole 2ch (existential.audio/blackhole) nếu muốn đưa micro điện thoại vào Zoom/Meet. "
                            + "Chưa có thì tiếng micro phát ra loa mặc định.");
        }
        return new SystemCheck.Result(NAME_AUDIO, SystemCheck.Status.OK, capitalize(audioText) + "; " + micText, "");
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    // ---------- OBS Virtual Camera ----------

    static SystemCheck.Result obsCamera() {
        RtcRuntime.factory();
        List<String> cameras = new ArrayList<>();
        for (VideoDevice d : MediaDevices.getVideoCaptureDevices()) cameras.add(d.getName());
        String found = WindowsChecks.obsListed(cameras);
        if (found != null) {
            return new SystemCheck.Result(NAME_OBS, SystemCheck.Status.OK, "Thấy thiết bị: " + found, "");
        }
        if (Files.isDirectory(Path.of("/Applications/OBS.app"))) {
            return new SystemCheck.Result(NAME_OBS, SystemCheck.Status.WARN,
                    "OBS Studio đã cài nhưng chưa thấy OBS Virtual Camera trong danh sách camera: " + cameras,
                    "Mở OBS, bấm Start Virtual Camera một lần (cho phép cài phần mở rộng hệ thống) rồi chạy lại kiểm tra.");
        }
        return new SystemCheck.Result(NAME_OBS, SystemCheck.Status.WARN, "Chưa cài OBS Studio",
                "Cài OBS Studio (obsproject.com) nếu muốn đưa webcam điện thoại vào Zoom, Meet hoặc Teams.");
    }

    // ---------- tiện ích ----------

    static String run(Path exe, int timeoutSec, String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add(exe.toString());
        cmd.addAll(List.of(args));
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return "LOI het thoi gian cho (" + timeoutSec + " giay)";
            }
            String text = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            // Chỉ lấy dòng cuối có nội dung (bỏ dòng nhật ký stderr đã gộp)
            String[] lines = text.split("\\R");
            for (int i = lines.length - 1; i >= 0; i--) {
                String line = lines[i].trim();
                if (line.startsWith("OK") || line.startsWith("LOI") || line.contains("=")) return line;
            }
            return text;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "LOI bi ngat";
        } catch (Exception e) {
            return "LOI khong chay duoc chuong trinh phu: " + e.getMessage();
        }
    }
}
