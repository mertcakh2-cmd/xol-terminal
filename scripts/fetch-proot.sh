#!/usr/bin/env bash
# Fetch the rootless runtime (proot + its loader + libtalloc) from the Termux package repo and
# place it where Gradle packages it: app/src/main/jniLibs/arm64-v8a/lib*.so
#
# proot (GPL-2.0) and talloc (LGPL-3.0) are separate programs shipped next to the app, not
# linked into it. They are NOT committed to this repo; run this script before building.
#
# Needs: curl, ar (binutils), tar, xz, python3.   Works in Termux, in Ubuntu, and in CI.
set -euo pipefail

REPO_URL="${TERMUX_REPO:-https://packages.termux.dev/apt/termux-main}"
ARCH="aarch64"
DEST="$(cd "$(dirname "$0")/.." && pwd)/app/src/main/jniLibs/arm64-v8a"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

say() { printf '==> %s\n' "$*"; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }
for t in curl ar tar xz python3; do command -v "$t" >/dev/null 2>&1 || die "missing tool: $t"; done

say "Reading package index"
curl -fsSL "$REPO_URL/dists/stable/main/binary-$ARCH/Packages" -o "$WORK/Packages" \
    || die "cannot download the Termux package index from $REPO_URL"

# Print the .deb path for a package name (last stanza wins = newest listed).
deb_path() {
    python3 - "$WORK/Packages" "$1" <<'PY'
import sys
want, found = sys.argv[2], None
cur = {}
for line in open(sys.argv[1], encoding="utf-8", errors="replace").read().split("\n") + [""]:
    if not line:
        if cur.get("Package") == want:
            found = cur.get("Filename")
        cur = {}
    elif ":" in line and not line.startswith(" "):
        k, v = line.split(":", 1)
        cur[k] = v.strip()
print(found or "")
PY
}

fetch_pkg() { # name -> extracts into $WORK/<name>/
    local name="$1" path
    path="$(deb_path "$name")"
    [ -n "$path" ] || die "package '$name' not found in the Termux repo"
    say "Downloading $name"
    mkdir -p "$WORK/$name"
    curl -fsSL "$REPO_URL/$path" -o "$WORK/$name/pkg.deb"
    ( cd "$WORK/$name" && ar x pkg.deb && for f in data.tar.*; do tar -xf "$f"; done )
}

P="data/data/com.termux/files/usr"

fetch_pkg proot
fetch_pkg libtalloc

mkdir -p "$DEST"
install -m 0755 "$WORK/proot/$P/bin/proot" "$DEST/libproot.so"
LOADER="$WORK/proot/$P/libexec/proot/loader"
[ -f "$LOADER" ] || die "proot loader not found in package"
install -m 0755 "$LOADER" "$DEST/libproot-loader.so"
TALLOC="$(ls "$WORK"/libtalloc/$P/lib/libtalloc.so.2* 2>/dev/null | head -1 || true)"
[ -n "$TALLOC" ] || die "libtalloc.so.2 not found in package"
install -m 0755 "$TALLOC" "$DEST/libtalloc.so"

# Android only extracts files named lib*.so, so rename the NEEDED entry in place
# ("libtalloc.so.2" -> "libtalloc.so", padded with NULs to keep every offset unchanged).
python3 - "$DEST/libproot.so" <<'PY'
import sys
p = sys.argv[1]
b = open(p, "rb").read()
old, new = b"libtalloc.so.2\x00", b"libtalloc.so\x00\x00\x00"
assert len(old) == len(new)
n = b.count(old)
if n:
    open(p, "wb").write(b.replace(old, new))
print(f"patched {n} NEEDED reference(s) in libproot.so")
PY

# Warn about any other non-system dependency of proot.
if command -v readelf >/dev/null 2>&1; then
    needed="$(readelf -d "$DEST/libproot.so" 2>/dev/null | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p')"
    for lib in $needed; do
        case "$lib" in
            libc.so|libm.so|libdl.so|liblog.so|libtalloc.so) ;;
            *) say "WARNING: proot also needs $lib; bundle it as lib${lib#lib}" ;;
        esac
    done
fi

say "Installed into $DEST:"
ls -l "$DEST"
say "Now build the APK: ./gradlew assembleDebug"
