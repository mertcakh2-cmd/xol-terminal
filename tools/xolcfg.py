#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Copyright 2026 The Xol Terminal Authors
"""Validate a .xol config folder (the one the app reads from ~/.xol).

    python3 tools/xolcfg.py                      # checks the defaults shipped in the app
    python3 tools/xolcfg.py ~/.xol               # checks your own folder (inside Ubuntu or Termux)

Exit status is 1 when something is wrong, so it can run in CI.
"""
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_DIR = os.path.join(HERE, "..", "app", "src", "main", "assets", "xol")

HEX = re.compile(r"^#[0-9a-fA-F]{6}$")
NAMED_KEYS = {
    "ESC", "TAB", "CTRL", "ALT", "ENTER", "BKSP", "UP", "DOWN", "LEFT", "RIGHT", "HOME", "END",
    "PGUP", "PGDN", "INS", "DEL", "KEYBOARD", "PASTE", "COPY", *(f"F{i}" for i in range(1, 13)),
}
THEME_KEYS = ["background", "foreground", "cursor", "selection", "selection.text",
              *(f"color{i}" for i in range(16))]


def read_props(path):
    props = {}
    with open(path, encoding="utf-8") as f:
        for n, raw in enumerate(f, 1):
            line = raw.strip()
            if not line or line.startswith("#") or line.startswith("!"):
                continue
            if "=" not in line:
                raise ValueError(f"{os.path.basename(path)}:{n}: expected key=value, got {line!r}")
            k, v = line.split("=", 1)
            props[k.strip()] = v.strip()
    return props


def check(folder):
    errors, warnings = [], []

    def need(name):
        p = os.path.join(folder, name)
        if not os.path.isfile(p):
            errors.append(f"missing {name}")
            return None
        try:
            return read_props(p) if name.endswith(".properties") else p
        except ValueError as e:
            errors.append(str(e))
            return None

    xol = need("xol.properties")
    colors = need("colors.properties")
    keypad = need("keypad.properties")
    font = need(os.path.join("font.ttf"))

    if xol is not None:
        size = xol.get("font.size", "14")
        if not size.isdigit() or not 6 <= int(size) <= 40:
            errors.append(f"xol.properties: font.size must be 6-40, got {size!r}")
        if xol.get("cursor.style", "block") not in ("block", "bar", "underline"):
            errors.append("xol.properties: cursor.style must be block, bar or underline")
        if xol.get("volume.down", "CTRL").upper() not in ("CTRL", "ALT", "ESC", "TAB", "NONE"):
            errors.append("xol.properties: volume.down must be CTRL, ALT, ESC, TAB or NONE")
        if xol.get("distro", "ubuntu") not in ("ubuntu", "debian", "arch"):
            errors.append("xol.properties: distro must be ubuntu, debian or arch")
        for k, v in xol.items():
            if k == "desktop.environment" or k.startswith("desktop.environment."):
                if v not in ("auto", "xfce", "gnome", "sway", "hyprland"):
                    errors.append(f"xol.properties: {k} must be auto, xfce, gnome, sway or hyprland")
                if v == "hyprland" and k.endswith((".ubuntu", ".debian")):
                    errors.append(f"xol.properties: {k}=hyprland is only offered on Arch")
        res = xol.get("desktop.resolution", "1280x720")
        if not re.fullmatch(r"\d{3,4}x\d{3,4}", res):
            errors.append(f"xol.properties: desktop.resolution must look like 1280x720, got {res!r}")
        port = xol.get("desktop.port", "6080")
        if not port.isdigit() or not 1024 <= int(port) <= 65535:
            errors.append("xol.properties: desktop.port must be 1024-65535")
        ff = xol.get("font.file", "font.ttf")
        if not os.path.isfile(os.path.join(folder, ff)):
            errors.append(f"xol.properties: font.file {ff!r} does not exist in the folder")

    # extra themes live in themes/*.properties and are merged under colors.properties
    extra = {}
    tdir = os.path.join(folder, "themes")
    if os.path.isdir(tdir):
        for fn in sorted(os.listdir(tdir)):
            if fn.endswith(".properties"):
                try:
                    extra.update(read_props(os.path.join(tdir, fn)))
                except ValueError as e:
                    errors.append(str(e))

    if colors is not None:
        colors = {**extra, **colors}
        theme = colors.get("theme", "mocha")
        known = {k.split(".", 1)[0] for k in colors if "." in k and k != "theme"}
        if theme not in known and theme not in ("mocha", "nova"):
            errors.append(f"colors.properties: theme={theme!r} has no '{theme}.*' keys")
        for t in sorted(known):
            for k in THEME_KEYS:
                key = f"{t}.{k}"
                if key not in colors:
                    warnings.append(f"colors.properties: {key} missing (falls back to the built-in value)")
                elif not HEX.match(colors[key]):
                    errors.append(f"colors.properties: {key}={colors[key]!r} is not #rrggbb")

    if keypad is not None:
        rows = {k: v for k, v in keypad.items() if re.fullmatch(r"row\.[1-8]", k)}
        if not rows:
            errors.append("keypad.properties: no row.N lines")
        custom = {m.group(1) for k in keypad if (m := re.fullmatch(r"key\.(.+)\.(?:label|send)", k))}
        for k, v in rows.items():
            for tok in v.split():
                if len(tok) > 1 and tok not in NAMED_KEYS and tok not in custom:
                    warnings.append(f"keypad.properties: {k}: {tok!r} is not a built-in or custom key "
                                    "(it will be typed literally)")

    if font:
        with open(font, "rb") as f:
            magic = f.read(4)
        if magic not in (b"\x00\x01\x00\x00", b"true", b"OTTO", b"ttcf"):
            errors.append("font.ttf does not look like a TrueType/OpenType font")

    return errors, warnings


def main():
    folder = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else DEFAULT_DIR)
    errors, warnings = check(folder)
    for w in warnings:
        print("warning:", w)
    for e in errors:
        print("error:  ", e)
    print(f"{folder}: {len(errors)} error(s), {len(warnings)} warning(s)")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
