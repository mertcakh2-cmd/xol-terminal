#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Copyright 2026 The Xol Terminal Authors
"""Generates the Xol logo (black background) and every Android launcher icon size.

    python3 tools/gen_logo.py            # writes docs/logo*.png and app/src/main/res icons

Needs Pillow only. The art is drawn from scratch with Catppuccin Mocha colors:
a gradient rounded-square "window" holding a prompt chevron and a peach cursor block.
"""
import os
import sys

from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")
DOCS = os.path.join(ROOT, "docs")
FONT = os.path.join(ROOT, "app", "src", "main", "assets", "xol", "font.ttf")
WALLPAPER = os.path.join(ROOT, "app", "src", "main", "assets", "rootfs-overlay", "common",
                         "usr", "share", "backgrounds", "xol.png")

MAUVE = (203, 166, 247)
BLUE = (137, 180, 250)
TEAL = (148, 226, 213)
PEACH = (250, 179, 135)
BLACK = (0, 0, 0, 255)
SS = 4  # supersampling factor


def lerp(a, b, t):
    return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))


def gradient(size):
    """Diagonal mauve -> blue -> teal gradient."""
    g = Image.new("RGB", (size, size))
    px = g.load()
    for y in range(size):
        for x in range(size):
            t = (x + y) / (2.0 * (size - 1))
            px[x, y] = lerp(MAUVE, BLUE, t * 2) if t < 0.5 else lerp(BLUE, TEAL, (t - 0.5) * 2)
    return g


def glyph(size, scale=1.0):
    """The mark on a transparent square canvas of `size` px. `scale` shrinks it for adaptive icons."""
    big = size * SS
    mask = Image.new("L", (big, big), 0)
    d = ImageDraw.Draw(mask)

    def u(v):  # unit (0..1) -> pixels, scaled around the center
        return big * (0.5 + (v - 0.5) * scale)

    stroke = int(big * 0.058 * scale)
    # window frame
    d.rounded_rectangle([u(0.09), u(0.09), u(0.91), u(0.91)], radius=int(big * 0.23 * scale),
                        outline=255, width=stroke)
    # title-bar dots
    r = big * 0.020 * scale
    for i, cx in enumerate((0.24, 0.31, 0.38)):
        d.ellipse([u(cx) - r, u(0.205) - r, u(cx) + r, u(0.205) + r], fill=255)
    # prompt chevron with round caps
    w = int(big * 0.092 * scale)
    pts = [(u(0.28), u(0.40)), (u(0.47), u(0.56)), (u(0.28), u(0.72))]
    d.line(pts, fill=255, width=w, joint="curve")
    for (x, y) in (pts[0], pts[2]):
        d.ellipse([x - w / 2, y - w / 2, x + w / 2, y + w / 2], fill=255)

    grad = gradient(big)
    out = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    out.paste(grad, (0, 0), mask)

    # cursor block in peach
    cur = Image.new("L", (big, big), 0)
    ImageDraw.Draw(cur).rounded_rectangle([u(0.54), u(0.64), u(0.74), u(0.725)],
                                          radius=int(big * 0.018 * scale), fill=255)
    out.paste(Image.new("RGB", (big, big), PEACH), (0, 0), cur)
    return out.resize((size, size), Image.LANCZOS)


def with_glow(g, radius_frac=0.035, strength=0.55):
    """Soft colored glow behind the glyph; looks best on black."""
    size = g.size[0]
    glow = g.filter(ImageFilter.GaussianBlur(size * radius_frac))
    r, gr, b, a = glow.split()
    a = a.point(lambda v: int(v * strength))
    glow = Image.merge("RGBA", (r, gr, b, a))
    base = Image.new("RGBA", g.size, (0, 0, 0, 0))
    base = Image.alpha_composite(base, glow)
    return Image.alpha_composite(base, g)


def on_black(g):
    bg = Image.new("RGBA", g.size, BLACK)
    return Image.alpha_composite(bg, g)


def rounded(img, frac=0.22):
    m = Image.new("L", img.size, 0)
    ImageDraw.Draw(m).rounded_rectangle([0, 0, img.size[0] - 1, img.size[1] - 1],
                                        radius=int(img.size[0] * frac), fill=255)
    out = Image.new("RGBA", img.size, (0, 0, 0, 0))
    out.paste(img, (0, 0), m)
    return out


def wordmark(height=640):
    """Icon + 'xol' lettering on black."""
    width = int(height * 3.2)
    img = Image.new("RGBA", (width, height), BLACK)
    icon = with_glow(glyph(int(height * 0.8)))
    img.alpha_composite(icon, (int(height * 0.12), int(height * 0.1)))
    try:
        font = ImageFont.truetype(FONT, int(height * 0.46))
    except OSError:
        font = ImageFont.load_default()
    tx = int(height * 1.05)
    # draw the text with the same gradient
    txt = Image.new("L", (width, height), 0)
    ImageDraw.Draw(txt).text((tx, height * 0.5), "xol", font=font, fill=255, anchor="lm")
    grad = gradient(max(width, height)).crop((0, 0, width, height))
    img.paste(grad, (0, 0), txt)
    sub = ImageFont.truetype(FONT, int(height * 0.075)) if os.path.exists(FONT) else font
    ImageDraw.Draw(img).text((tx + 4, height * 0.80), "UBUNTU  \u00b7  ROOTLESS  \u00b7  YOURS TO CONFIGURE",
                             font=sub, fill=(108, 112, 134, 255), anchor="lm")
    return img


def wallpaper(w=1920, h=1080):
    """Desktop wallpaper: Catppuccin crust-to-base gradient with the mark softly glowing in the middle."""
    top, bottom = (17, 17, 27), (30, 30, 46)
    img = Image.new("RGB", (w, h))
    px = img.load()
    for y in range(h):
        c = lerp(top, bottom, y / (h - 1))
        for x in range(w):
            px[x, y] = c
    img = img.convert("RGBA")
    mark = with_glow(glyph(int(h * 0.46)), 0.05, 0.7)
    faded = mark.copy()
    faded.putalpha(mark.getchannel("A").point(lambda v: int(v * 0.55)))
    img.alpha_composite(faded, ((w - mark.size[0]) // 2, (h - mark.size[1]) // 2 - int(h * 0.03)))
    return img.convert("RGB")


def save(img, *parts):
    p = os.path.join(*parts)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    img.save(p)
    print("wrote", os.path.relpath(p, ROOT))


def main():
    # README / store art
    mark = with_glow(glyph(1024))
    save(on_black(mark).convert("RGB"), DOCS, "logo.png")
    save(wordmark().convert("RGB"), DOCS, "logo-wordmark.png")

    # legacy launcher icons (square art on black, softly rounded)
    for name, px in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)):
        icon = rounded(on_black(with_glow(glyph(px * 4))).resize((px, px), Image.LANCZOS))
        save(icon, RES, f"mipmap-{name}", "ic_launcher.png")

    # adaptive icon foreground: 108dp canvas at xxxhdpi = 432px, art kept inside the 66% safe zone
    fg = glyph(432, scale=0.62)
    save(with_glow(fg, 0.03, 0.45), RES, "drawable-nodpi", "ic_launcher_foreground.png")

    # desktop wallpaper shipped inside the Ubuntu/Debian/Arch overlay
    os.makedirs(os.path.dirname(WALLPAPER), exist_ok=True)
    wallpaper().save(WALLPAPER, optimize=True)
    print("wrote", os.path.relpath(WALLPAPER, ROOT))

    # Play-style 512px icon for the README / releases
    save(rounded(on_black(with_glow(glyph(512))), 0.2), DOCS, "icon-512.png")


if __name__ == "__main__":
    sys.exit(main())
