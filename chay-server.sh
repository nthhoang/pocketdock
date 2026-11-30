#!/usr/bin/env bash
set -euo pipefail
TASK_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
if ! command -v java >/dev/null; then
    echo 'Cần JDK 21 để chạy server.' >&2
    exit 1
fi
if [[ -z "${POCKETDOCK_PUBLIC_URL:-}" ]] && ! command -v "${POCKETDOCK_CLOUDFLARED:-cloudflared}" >/dev/null; then
    echo 'Chưa thấy cloudflared. Cài cloudflared rồi chạy lại.' >&2
    exit 1
fi
cd "$TASK_ROOT/server"
echo 'Đang chuẩn bị PocketDock server (lần sau dùng lại kết quả build)...'
./gradlew --console=plain installDist
exec build/install/pocketdock-server/bin/pocketdock-server --lan
