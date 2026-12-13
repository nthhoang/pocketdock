#!/usr/bin/env bash
# Đóng gói PocketDock cho macOS: tạo desktop/dist/PocketDock.app và desktop/dist/PocketDock-macos.dmg.
# Bản đóng gói có sẵn Java, JavaFX, WebRTC, máy chủ, trang web và chương trình phụ âm thanh (ScreenCaptureKit).
#
# Cần: JDK 21 (có jpackage), Xcode Command Line Tools (swiftc, codesign, hdiutil).
# Chạy từ bất kỳ đâu:  desktop/pack-mac/build-mac.sh
# Đóng gói cho Mac Intel trên Mac chip Apple:  POCKETDOCK_ARCH=x86_64 desktop/pack-mac/build-mac.sh (cần JDK x86_64)
set -euo pipefail

HERE="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
DESKTOP="$(cd -- "$HERE/.." && pwd)"
ROOT="$(cd -- "$DESKTOP/.." && pwd)"
DIST="$DESKTOP/dist"
STAGE="$DESKTOP/build/mac-stage"
APP="$DIST/PocketDock.app"
VERSION="${POCKETDOCK_VERSION:-1.0.0}"

if [[ "$(uname -s)" != "Darwin" ]]; then
    echo "Script này chỉ chạy trên macOS." >&2
    exit 1
fi
if [[ -z "${JAVA_HOME:-}" ]]; then
    JAVA_HOME="$(/usr/libexec/java_home -v 21 2>/dev/null || true)"
    export JAVA_HOME
fi
if [[ -z "${JAVA_HOME:-}" || ! -x "$JAVA_HOME/bin/jpackage" ]]; then
    echo "Cần JDK 21 (có jpackage). Ví dụ: tải Temurin 21 tại https://adoptium.net" >&2
    exit 1
fi
ARCH="${POCKETDOCK_ARCH:-$(uname -m)}"
GRADLE_ARGS=(--console=plain -q)
[[ -n "${POCKETDOCK_ARCH:-}" ]] && GRADLE_ARGS+=("-Ppocketdock.arch=$ARCH")
echo "== PocketDock macOS ($ARCH), JDK: $JAVA_HOME"

echo "== 1/6 Chương trình phụ âm thanh (Swift, ScreenCaptureKit)"
"$DESKTOP/audio-helper-mac/build.sh"

echo "== 2/6 Máy chủ (Kotlin)"
(cd "$ROOT/server" && ./gradlew --console=plain -q installDist)
test -x "$ROOT/server/build/install/pocketdock-server/bin/pocketdock-server"

echo "== 3/6 Ứng dụng máy tính (Java, JavaFX, WebRTC)"
(cd "$DESKTOP" && ./gradlew "${GRADLE_ARGS[@]}" clean installDist)
LIB="$DESKTOP/app/build/install/app/lib"
test -f "$LIB/app.jar"
ls "$LIB" | grep -q "webrtc-java.*macos" || { echo "Thiếu webrtc-java bản macOS" >&2; exit 1; }

echo "== 4/6 Chuẩn bị nội dung đi kèm"
rm -rf "$STAGE" "$APP" "$DIST/PocketDock-macos.dmg"
mkdir -p "$STAGE/server" "$STAGE/web" "$STAGE/audio-helper" "$DIST"
cp -R "$ROOT/server/build/install/pocketdock-server/." "$STAGE/server/"
cp -R "$ROOT/web/." "$STAGE/web/"
rm -f "$STAGE/web/.gitkeep"
cp "$DESKTOP/audio-helper-mac/build/pocketdock-audio-helper" "$STAGE/audio-helper/"

SRV="$ROOT/server/build/install/pocketdock-server/lib"
MODS="$("$JAVA_HOME/bin/jdeps" --ignore-missing-deps --multi-release 21 --print-module-deps \
    --class-path "$LIB/*:$SRV/*" "$LIB/app.jar" "$SRV"/pocketdock-server-*.jar 2>/dev/null || echo java.base)"
EXTRA="java.rmi,java.sql,java.net.http,java.desktop,java.logging,java.management,java.naming,java.xml,java.prefs,jdk.unsupported,jdk.crypto.ec"
echo "   module: $MODS,$EXTRA"

echo "== 5/6 jpackage -> PocketDock.app"
"$JAVA_HOME/bin/jpackage" --type app-image --name PocketDock \
    --app-version "$VERSION" \
    --vendor "PocketDock - VKU" \
    --icon "$HERE/PocketDock.icns" \
    --input "$LIB" --main-jar app.jar --main-class com.pocketdock.App \
    --java-options "-Xms32m" --java-options "-Xmx384m" --java-options "-XX:MaxDirectMemorySize=128m" \
    --java-options "-Dfile.encoding=UTF-8" \
    --add-modules "$MODS,$EXTRA" \
    --jlink-options "--strip-debug --no-man-pages --no-header-files" \
    --mac-package-identifier com.pocketdock.desktop \
    --mac-package-name PocketDock \
    --app-content "$STAGE/server" --app-content "$STAGE/web" --app-content "$STAGE/audio-helper" \
    --dest "$DIST"

# Mô tả quyền hiển thị trong hộp thoại của macOS. WebRTC có thể mở bộ thu âm thanh khi gửi tiếng,
# thiếu NSMicrophoneUsageDescription thì macOS tắt ứng dụng.
PLIST="$APP/Contents/Info.plist"
pb() { /usr/libexec/PlistBuddy -c "$1" "$PLIST" >/dev/null 2>&1 || true; }
pb "Delete :NSMicrophoneUsageDescription"
pb "Add :NSMicrophoneUsageDescription string PocketDock cần âm thanh để truyền tiếng giữa máy Mac và điện thoại."
pb "Delete :NSCameraUsageDescription"
pb "Add :NSCameraUsageDescription string PocketDock không dùng camera của máy Mac; camera lấy từ điện thoại."
pb "Delete :LSMinimumSystemVersion"
pb "Add :LSMinimumSystemVersion string 13.0"
pb "Delete :NSHighResolutionCapable"
pb "Add :NSHighResolutionCapable bool true"

chmod +x "$APP/Contents/server/bin/pocketdock-server" "$APP/Contents/audio-helper/pocketdock-audio-helper"
# Ưu tiên chứng chỉ cục bộ cố định ("PocketDock Dev" hoặc POCKETDOCK_SIGN_IDENTITY) để macOS giữ nguyên quyền TCC qua mỗi lần build lại;
# nếu chưa có thì ký ad-hoc ("-").
SIGN_ID="${POCKETDOCK_SIGN_IDENTITY:-}"
if [[ -z "$SIGN_ID" ]] && security find-identity -v -p codesigning 2>/dev/null | grep -q '"PocketDock Dev"'; then
    SIGN_ID="PocketDock Dev"
fi
echo "   ký mã: ${SIGN_ID:-ad-hoc (-)}"
codesign --force --identifier com.pocketdock.audio-helper --sign "${SIGN_ID:--}" "$APP/Contents/audio-helper/pocketdock-audio-helper"
codesign --force --deep --sign "${SIGN_ID:--}" "$APP"
codesign --verify --deep "$APP"

echo "== 6/6 Kiểm tra và tạo DMG"
test -x "$APP/Contents/MacOS/PocketDock"
test -x "$APP/Contents/runtime/Contents/Home/bin/java"
test -f "$APP/Contents/web/index.html"
"$APP/Contents/audio-helper/pocketdock-audio-helper" --version
ls "$APP/Contents/app" | grep -q "javafx-graphics.*mac"

DMG_DIR="$DESKTOP/build/mac-dmg"
rm -rf "$DMG_DIR"
mkdir -p "$DMG_DIR"
cp -R "$APP" "$DMG_DIR/"
ln -s /Applications "$DMG_DIR/Applications"
cp "$HERE/HUONG-DAN-MAC.txt" "$DMG_DIR/"
hdiutil create -quiet -volname PocketDock -srcfolder "$DMG_DIR" -ov -format UDZO "$DIST/PocketDock-macos.dmg"
rm -rf "$DMG_DIR"

echo
echo "Xong:"
echo "  $APP"
echo "  $DIST/PocketDock-macos.dmg"
echo "Mở thử: open \"$APP\""
