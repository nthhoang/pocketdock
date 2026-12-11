package com.pocketdock;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Đường dẫn dùng chung theo hệ điều hành.
 * - Thư mục kết quả/nhật ký: "ketqua" cạnh thư mục đang chạy như trước. Khi mở PocketDock.app từ Finder,
 *   thư mục đang chạy là "/" (không ghi được) nên chuyển sang ~/Library/Logs/PocketDock.
 * - Thư mục bản đóng gói: Windows là cha của "runtime" (cạnh PocketDock.exe);
 *   macOS là PocketDock.app/Contents (runtime nằm ở Contents/runtime/Contents/Home).
 */
public final class AppPaths {

    private static volatile Path results;

    private AppPaths() {}

    /** Thư mục ghi nhật ký, selftest, báo cáo lỗi. */
    public static Path results() {
        Path r = results;
        if (r == null) {
            r = chooseResults(Path.of(System.getProperty("user.dir", ".")), System.getProperty("user.home"),
                    SystemCheck.isMac());
            results = r;
        }
        return r;
    }

    static Path chooseResults(Path cwd, String home, boolean mac) {
        Path abs = cwd.toAbsolutePath().normalize();
        boolean rootCwd = abs.getParent() == null; // "/" khi mở .app từ Finder
        if (!rootCwd && writable(abs)) return Path.of("ketqua");
        if (home == null || home.isBlank()) return Path.of("ketqua");
        return mac ? Path.of(home, "Library", "Logs", "PocketDock") : Path.of(home, ".pocketdock", "ketqua");
    }

    private static boolean writable(Path dir) {
        try {
            return Files.isDirectory(dir) && Files.isWritable(dir);
        } catch (SecurityException e) {
            return false;
        }
    }

    /** Thư mục bản đóng gói (chứa server/, web/, audio-helper/); không phải bản đóng gói thì null. */
    public static Path bundleDir() {
        String home = System.getProperty("java.home");
        return home == null ? null : bundleDirFor(Path.of(home));
    }

    static Path bundleDirFor(Path javaHome) {
        Path name = javaHome.getFileName();
        if (name == null) return null;
        if ("runtime".equalsIgnoreCase(name.toString())) return javaHome.getParent(); // Windows/Linux jpackage
        // macOS jpackage: <App>.app/Contents/runtime/Contents/Home
        Path contents = javaHome.getParent();
        Path runtime = contents == null ? null : contents.getParent();
        Path appContents = runtime == null ? null : runtime.getParent();
        if ("Home".equals(name.toString()) && contents != null && "Contents".equals(String.valueOf(contents.getFileName()))
                && runtime != null && "runtime".equals(String.valueOf(runtime.getFileName()))
                && appContents != null && "Contents".equals(String.valueOf(appContents.getFileName()))) {
            return appContents;
        }
        return null;
    }
}
