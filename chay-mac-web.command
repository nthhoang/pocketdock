#!/bin/bash
# Mở PocketDock đã cài với web trong project và tùy chọn dùng helper Swift vừa build.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
APP=/Applications/PocketDock.app
EXECUTABLE="$APP/Contents/MacOS/PocketDock"
WEB_DIR="$ROOT/web"
SERVER_PORT="${PORT:-8081}"
OPEN_ENV=(--env "WEB_DIR=$WEB_DIR" --env "PORT=$SERVER_PORT")
BUILD_HELPER=false

for option in "$@"; do
    case "$option" in
        --lan) OPEN_ENV+=(--env "POCKETDOCK_TUNNEL=off") ;;
        --helper-source) BUILD_HELPER=true ;;
        --mouse-clicks)
            BUILD_HELPER=true
            OPEN_ENV+=(--env "POCKETDOCK_TAP_MODE=mouse")
            ;;
        *) echo "Cách dùng: $0 [--lan] [--helper-source] [--mouse-clicks]" >&2; exit 2 ;;
    esac
done

if [[ ! -x "$EXECUTABLE" || ! -f "$WEB_DIR/index.html" ]]; then
    echo "Cần PocketDock trong Applications và thư mục web/ cạnh file này." >&2
    exit 1
fi

if [[ "$BUILD_HELPER" == true ]]; then
    HELPER_DIR="$ROOT/desktop/audio-helper-mac"
    POCKETDOCK_HELPER_ARCHS="$(uname -m)" "$HELPER_DIR/build.sh"
    OPEN_ENV+=(--env "POCKETDOCK_AUDIO_HELPER=$HELPER_DIR/build/pocketdock-audio-helper")
fi

# open chuyển yêu cầu đến app đang chạy nếu app chưa thoát. Cần mở tiến trình mới để áp dụng WEB_DIR.
APP_PID="$(ps -ax -o pid=,comm= | awk -v executable="$EXECUTABLE" '$2 == executable && !found { print $1; found = 1 }')"
if [[ -n "$APP_PID" ]]; then
    echo "Đang mở lại PocketDock với mã nguồn web. Phiên hiện tại sẽ kết thúc."
    kill -TERM "$APP_PID"
    for attempt in {1..12}; do
        kill -0 "$APP_PID" 2>/dev/null || break
        sleep 1
    done
    if kill -0 "$APP_PID" 2>/dev/null; then
        echo "PocketDock chưa thoát. Hãy thoát bằng Cmd+Q rồi chạy lại file này." >&2
        exit 1
    fi
fi

# AutoStack sẽ dùng lại server đang nghe. Kiểm tra để tránh vô tình phục vụ trang của server khác.
if /usr/sbin/lsof -nP -tiTCP:"$SERVER_PORT" -sTCP:LISTEN >/dev/null; then
    echo "Cổng $SERVER_PORT đang có máy chủ chạy sẵn. Hãy dừng máy chủ đó rồi chạy lại." >&2
    exit 1
fi

/usr/bin/open "${OPEN_ENV[@]}" "$APP" --args --auto
echo "PocketDock sẽ phục vụ $WEB_DIR. Sau khi sửa web, ngắt kết nối rồi quét mã QR mới."
