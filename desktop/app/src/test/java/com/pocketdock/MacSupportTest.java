package com.pocketdock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Point;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Các hàm thuần thêm vào cho bản macOS. */
class MacSupportTest {

    @Test
    void thuMucKetQuaKhiMoAppTuFinder(@TempDir Path dir) {
        // Thư mục đang chạy ghi được: giữ "ketqua" như trước (Windows, Gradle)
        assertEquals(Path.of("ketqua"), AppPaths.chooseResults(dir, "/Users/a", true));
        // Mở .app từ Finder: thư mục đang chạy là "/"
        assertEquals(Path.of("/Users/a", "Library", "Logs", "PocketDock"),
                AppPaths.chooseResults(Path.of("/"), "/Users/a", true));
        assertEquals(Path.of("/home/a", ".pocketdock", "ketqua"),
                AppPaths.chooseResults(Path.of("/"), "/home/a", false));
    }

    @Test
    void thuMucBanDongGoiTheoHeDieuHanh() {
        assertEquals(Path.of("C:/PocketDock"), AppPaths.bundleDirFor(Path.of("C:/PocketDock/runtime")));
        assertEquals(Path.of("/Applications/PocketDock.app/Contents"),
                AppPaths.bundleDirFor(Path.of("/Applications/PocketDock.app/Contents/runtime/Contents/Home")));
        assertNull(AppPaths.bundleDirFor(Path.of("/Library/Java/JavaVirtualMachines/jdk-21/Contents/Home")));
        assertNull(AppPaths.bundleDirFor(Path.of("/usr/lib/jvm/java-21")));
    }

    @Test
    void docQuyenTuChuongTrinhPhu() {
        MacChecks.Permissions p = MacChecks.parsePermissions("screen=yes accessibility=no");
        assertEquals(Boolean.TRUE, p.screen());
        assertEquals(Boolean.FALSE, p.accessibility());
        MacChecks.Permissions none = MacChecks.parsePermissions("LOI khong chay duoc");
        assertNull(none.screen());
        assertNull(none.accessibility());
        assertNull(MacChecks.parsePermissions(null).screen());
    }

    @Test
    void lenhChamGuiCheDoDaChon() {
        Point point = new Point(-20, 305);
        assertEquals("tap -20 305 mouse", NativeInput.tap("tap", point, true));
        assertEquals("rclick -20 305 accessibility", NativeInput.tap("rclick", point, false));
    }

    @Test
    void thietBiAmThanhAoTheoHeDieuHanh() {
        assertEquals("CABLE Input", MicRouting.wanted(null, false));
        assertEquals("BlackHole", MicRouting.wanted("  ", true));
        assertEquals("Loopback Audio", MicRouting.wanted(" Loopback Audio ", true));
        List<String> macDevices = List.of("MacBook Pro Speakers", "BlackHole 2ch", "Microsoft Teams Audio");
        assertEquals(1, MicRouting.choose(macDevices, MicRouting.DEFAULT_WANTED_MAC));
    }

    @Test
    void goiCloudflaredTheoChip() {
        assertEquals("cloudflared-darwin-arm64.tgz", AutoStack.macCloudflaredAsset("aarch64"));
        assertEquals("cloudflared-darwin-amd64.tgz", AutoStack.macCloudflaredAsset("x86_64"));
        assertEquals("cloudflared-darwin-amd64.tgz", AutoStack.macCloudflaredAsset(null));
    }

    @Test
    void phienBanMacOs() {
        assertTrue(SystemCheck.macAtLeast("13.0", 13));
        assertTrue(SystemCheck.macAtLeast("26.7.3", 13));
        assertFalse(SystemCheck.macAtLeast("12.7.6", 13));
        assertFalse(SystemCheck.macAtLeast("10.15.7", 13));
        assertFalse(SystemCheck.macAtLeast(null, 13));
        assertFalse(SystemCheck.macAtLeast("abc", 13));
    }

    @Test
    void timChuongTrinhPhuAmThanhMac(@TempDir Path dir) throws Exception {
        List<Path> mac = LoopbackAudio.candidates(LoopbackAudio.HELPER_MAC, true);
        assertTrue(mac.stream().anyMatch(p -> p.toString().replace('\\', '/')
                .endsWith("audio-helper-mac/build/" + LoopbackAudio.HELPER_MAC)));
        List<Path> win = LoopbackAudio.candidates(LoopbackAudio.HELPER_EXE, false);
        assertTrue(win.stream().anyMatch(p -> p.toString().replace('\\', '/')
                .endsWith("audio-helper/publish/" + LoopbackAudio.HELPER_EXE)));
        Path exe = Files.createFile(dir.resolve(LoopbackAudio.HELPER_MAC));
        assertEquals(exe.toAbsolutePath().normalize(), LoopbackAudio.firstExisting(List.of(dir.resolve("khong-co"), exe)));
    }

    @Test
    void nhatKyChuotKhongLoiKhiKhongCoVungJavaFx() {
        TouchMapper.Bounds awt = new TouchMapper.Bounds(0, 0, 1440, 900);
        assertEquals("Chuot: dieu khien that; vung AWT 0,0 1440x900", PocketDockApp.mouseLog(awt, null));
        assertTrue(PocketDockApp.mouseLog(awt, new TouchMapper.Bounds(0, 0, 1440, 900)).endsWith("vung JavaFX 0,0 1440x900"));
    }
}
