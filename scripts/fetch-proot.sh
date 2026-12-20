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

P="data/data/com.termux/files/usr"

fetch_pkg() { # name -> extracts into $WORK/<name>/ (once)
    local name="$1" path
    [ -d "$WORK/$name" ] && return 0
    path="$(deb_path "$name")"
    [ -n "$path" ] || die "package '$name' not found in the Termux repo"
    say "Downloading $name"
    mkdir -p "$WORK/$name"
    curl -fsSL "$REPO_URL/$path" -o "$WORK/$name/pkg.deb"
    ( cd "$WORK/$name" && ar x pkg.deb && for f in data.tar.*; do tar -xf "$f"; done )
}

mkdir -p "$DEST"
fetch_pkg proot
install -m 0755 "$WORK/proot/$P/bin/proot" "$DEST/libproot.so"
LOADER="$WORK/proot/$P/libexec/proot/loader"
[ -f "$LOADER" ] || die "proot loader not found in package"
install -m 0755 "$LOADER" "$DEST/libproot-loader.so"

# Libraries Android already provides; everything else proot needs must ship in the APK.
SYSTEM=" libc.so libm.so libdl.so liblog.so libz.so libstdc++.so libandroid.so ${EXTRA_SYSTEM_LIBS:-} "
DONE=" "
: > "$WORK/renames"

needed() { readelf -d "$1" 2>/dev/null | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p'; }

copy_lib() { # soname, e.g. libtalloc.so.2 or libandroid-shmem.so
    local so="$1" pkg out f
    case "$DONE" in *" $so "*) return 0 ;; esac
    DONE="$DONE$so "
    pkg="${so%%.so*}"
    fetch_pkg "$pkg"
    f="$(ls "$WORK/$pkg/$P/lib/$so" 2>/dev/null | head -1 || true)"
    [ -n "$f" ] || f="$(ls "$WORK/$pkg/$P/lib/${pkg}.so"* 2>/dev/null | head -1 || true)"
    [ -n "$f" ] || die "$so not found in package $pkg"
    out="${pkg}.so"
    install -m 0755 "$f" "$DEST/$out"
    [ "$so" = "$out" ] || echo "$so $out" >> "$WORK/renames"
    say "Bundled $so as $out"
    resolve_needed "$DEST/$out"
}

resolve_needed() {
    local lib
    for lib in $(needed "$1"); do
        case "$SYSTEM" in *" $lib "*) ;; *) copy_lib "$lib" ;; esac
    done
}

if command -v readelf >/dev/null 2>&1; then
    resolve_needed "$DEST/libproot.so"
else
    say "readelf not found (Termux: pkg install binutils); bundling the known libraries"
    copy_lib libtalloc.so.2
    copy_lib libandroid-shmem.so
fi

# Android only extracts lib*.so, so versioned names ("libtalloc.so.2") are renamed in place.
# The NUL-padded replacement keeps every ELF offset unchanged.
python3 - "$WORK/renames" "$DEST" <<'PY'
import glob, os, sys
renames = [l.split() for l in open(sys.argv[1]) if l.strip()]
for path in glob.glob(os.path.join(sys.argv[2], "*.so")):
    b = open(path, "rb").read()
    n = 0
    for old, new in renames:
        o = old.encode() + b"\x00"
        w = new.encode() + b"\x00" * (len(o) - len(new))
        assert len(w) == len(o), (old, new)
        n += b.count(o)
        b = b.replace(o, w)
    if n:
        open(path, "wb").write(b)
        print(f"patched {n} NEEDED reference(s) in {os.path.basename(path)}")
PY

say "Installed into $DEST:"
ls -l "$DEST"
say "Now build the APK: ./gradlew assembleDebug"

