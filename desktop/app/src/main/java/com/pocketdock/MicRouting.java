package com.pocketdock;

import java.util.List;

/**
 * Chọn thiết bị phát để đưa tiếng micro từ điện thoại vào thiết bị âm thanh ảo:
 * - Windows: VB-Cable. Ứng dụng họp (Zoom, Teams) chọn "CABLE Output" làm micro là nghe được tiếng này.
 * - macOS: BlackHole (existential.audio). Ứng dụng họp chọn "BlackHole 2ch" làm micro.
 * Mặc định bật trên Windows và macOS. Biến môi trường:
 *   POCKETDOCK_MIC_ROUTE = "real" ép bật, "off" ép tắt;
 *   POCKETDOCK_MIC_OUT   = đoạn tên thiết bị phát cần tìm (mặc định "CABLE Input" trên Windows, "BlackHole" trên macOS).
 */
public final class MicRouting {

    public static final String DEFAULT_WANTED = "CABLE Input";
    public static final String DEFAULT_WANTED_MAC = "BlackHole";

    private MicRouting() {}

    public static boolean enabled() {
        String mode = System.getenv("POCKETDOCK_MIC_ROUTE");
        if ("off".equalsIgnoreCase(mode) || "test".equalsIgnoreCase(mode)) return false;
        if ("real".equalsIgnoreCase(mode)) return true;
        return SystemCheck.isDesktopPlatform();
    }

    public static String wanted() {
        String env = System.getenv("POCKETDOCK_MIC_OUT");
        return wanted(env, SystemCheck.isMac());
    }

    static String wanted(String env, boolean mac) {
        if (env != null && !env.isBlank()) return env.trim();
        return mac ? DEFAULT_WANTED_MAC : DEFAULT_WANTED;
    }

    /** Tên thiết bị âm thanh ảo theo hệ điều hành, dùng trong thông báo cho người dùng. */
    public static String virtualCableName() {
        return SystemCheck.isMac() ? "BlackHole" : "VB-Cable";
    }

    /** Vị trí thiết bị đầu tiên có tên chứa đoạn cần tìm (không phân biệt hoa thường); -1 nếu không có. */
    public static int choose(List<String> names, String wanted) {
        if (names == null || wanted == null || wanted.isBlank()) return -1;
        String w = wanted.toLowerCase();
        for (int i = 0; i < names.size(); i++) {
            String n = names.get(i);
            if (n != null && n.toLowerCase().contains(w)) return i;
        }
        return -1;
    }
}
