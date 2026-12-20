#!/usr/bin/env bash
# Cross-compile the Go helper (xolpkg) for arm64 and drop it into the Ubuntu overlay so the app
# installs it as /usr/local/bin/xolpkg. Needs Go 1.21+ (Termux: pkg install golang).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/app/src/main/assets/rootfs-overlay/usr/local/bin/xolpkg"

command -v go >/dev/null 2>&1 || { echo "error: Go is not installed" >&2; exit 1; }

cd "$ROOT/tools/xolpkg"
go vet ./...
go test ./...
CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -ldflags="-s -w" -o "$OUT" .
chmod 0755 "$OUT"
echo "built $OUT ($(du -h "$OUT" | cut -f1))"
