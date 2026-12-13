#!/usr/bin/env bash
# Build chương trình phụ lấy âm thanh máy Mac (ScreenCaptureKit) thành một file chạy universal (arm64 + x86_64).
# Kết quả: desktop/audio-helper-mac/build/pocketdock-audio-helper
set -euo pipefail
HERE="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
OUT="$HERE/build"
mkdir -p "$OUT"
ARCHS="${POCKETDOCK_HELPER_ARCHS:-arm64 x86_64}"
parts=()
for arch in $ARCHS; do
    swiftc -O -swift-version 5 -target "$arch-apple-macos13.0" \
        -framework ScreenCaptureKit -framework CoreMedia -framework AppKit \
        "$HERE/main.swift" -o "$OUT/pocketdock-audio-helper-$arch"
    parts+=("$OUT/pocketdock-audio-helper-$arch")
done
lipo -create "${parts[@]}" -output "$OUT/pocketdock-audio-helper"
rm -f "${parts[@]}"
SIGN_ID="${POCKETDOCK_SIGN_IDENTITY:-}"
if [[ -z "$SIGN_ID" ]] && security find-identity -v -p codesigning 2>/dev/null | grep -q '"PocketDock Dev"'; then
    SIGN_ID="PocketDock Dev"
fi
codesign --force --identifier com.pocketdock.audio-helper --sign "${SIGN_ID:--}" "$OUT/pocketdock-audio-helper" >/dev/null 2>&1 || true
"$OUT/pocketdock-audio-helper" --version
