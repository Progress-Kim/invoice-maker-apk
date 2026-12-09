#!/usr/bin/env python3
"""Draws the legacy launcher PNGs (API 24-25, which cannot use adaptive icons).

Design matches res/drawable/ic_launcher_foreground.xml: navy rounded square,
paper sheet, navy title rule, body rules, red stamp ring.
"""
import os
from PIL import Image, ImageDraw

NAVY = (39, 59, 89, 255)
PAPER = (247, 244, 236, 255)
RULE_NAVY = (39, 59, 89, 255)
RULE = (201, 194, 178, 255)
STAMP = (200, 62, 55, 255)

DENSITIES = {
    "mdpi": 48,
    "hdpi": 72,
    "xhdpi": 96,
    "xxhdpi": 144,
    "xxxhdpi": 192,
}

SS = 8  # supersampling


def draw(size):
    S = size * SS
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)

    # navy rounded background, full bleed
    d.rounded_rectangle([0, 0, S - 1, S - 1], radius=int(S * 0.22), fill=NAVY)

    # paper sheet: same proportions as the 108dp vector (x 29-79, y 26-82)
    px0, px1 = int(S * 29 / 108), int(S * 79 / 108)
    py0, py1 = int(S * 26 / 108), int(S * 82 / 108)
    d.rounded_rectangle([px0, py0, px1, py1], radius=int(S * 0.045), fill=PAPER)

    def stroke(points, color, width):
        d.line(points, fill=color, width=int(round(width)), joint="curve")
        r = width / 2.0
        for (x, y) in (points[0], points[-1]):
            d.ellipse([x - r, y - r, x + r, y + r], fill=color)

    def X(v):
        return S * v / 108.0

    def Y(v):
        return S * v / 108.0

    # title rule
    stroke([(X(36), Y(40)), (X(54), Y(40))], RULE_NAVY, S * 3.4 / 108)
    # body rules
    for x_end, y in ((64, 49), (58, 58), (50, 67), (46, 76)):
        stroke([(X(36), Y(y)), (X(x_end), Y(y))], RULE, S * 2.6 / 108)

    # stamp ring
    cx, cy = X(67), Y(68)
    r = S * 8.5 / 108
    w = max(1, int(round(S * 3.0 / 108)))
    d.ellipse([cx - r, cy - r, cx + r, cy + r], outline=STAMP, width=w)

    return img.resize((size, size), Image.LANCZOS)


def main():
    project = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    base = os.path.join(project, "app", "src", "main", "res")
    for density, size in DENSITIES.items():
        folder = os.path.join(base, "mipmap-" + density)
        os.makedirs(folder, exist_ok=True)
        path = os.path.join(folder, "ic_launcher.png")
        draw(size).save(path, "PNG", optimize=True)
        print("wrote", path, size)


if __name__ == "__main__":
    main()
