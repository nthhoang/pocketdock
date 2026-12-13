#!/usr/bin/env bash
# Chạy PocketDock từ mã nguồn trên macOS, tất cả trên một máy (máy chủ + cloudflared + ứng dụng).
# Cần JDK 21. cloudflared: nếu chưa có, ứng dụng tự tải vào ~/.pocketdock/tools.
# Thêm --launcher để mở màn hình nhập IP server Linux thay vì tự bật máy chủ.
set -euo pipefail
ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
if [[ "$(uname -s)" != "Darwin" ]]; then
    echo 'Script này dành cho macOS. Trên Linux dùng ./chay-server.sh' >&2
    exit 1
fi
if [[ -z "${JAVA_HOME:-}" ]]; then
    JAVA_HOME="$(/usr/libexec/java_home -v 21 2>/dev/null || true)"
    export JAVA_HOME
fi
if [[ -z "${JAVA_HOME:-}" ]]; then
    echo 'Cần JDK 21 (ví dụ Temurin 21 tại https://adoptium.net).' >&2
    exit 1
fi

HELPER_DIR="$ROOT/desktop/audio-helper-mac"
HELPER="$HELPER_DIR/build/pocketdock-audio-helper"
if [[ ! -x "$HELPER" || "$HELPER_DIR/main.swift" -nt "$HELPER" || "$HELPER_DIR/build.sh" -nt "$HELPER" ]]; then
    echo 'Đang build chương trình phụ âm thanh (Swift)...'
    POCKETDOCK_HELPER_ARCHS="$(uname -m)" "$HELPER_DIR/build.sh"
fi
SERVER_BIN="$ROOT/server/build/install/pocketdock-server/bin/pocketdock-server"
if [[ ! -x "$SERVER_BIN" ]] || [[ -n "$(find "$ROOT/server/src" "$ROOT/server/build.gradle.kts" "$ROOT/rmi-api/src" -newer "$SERVER_BIN" -print -quit 2>/dev/null)" ]]; then
    echo 'Đang chuẩn bị máy chủ...'
    (cd "$ROOT/server" && ./gradlew --console=plain -q installDist)
fi

cd "$ROOT/desktop"
if [[ "${1:-}" == "--launcher" ]]; then
    exec ./gradlew --console=plain -q run
fi
exec ./gradlew --console=plain -q run --args="--auto"
