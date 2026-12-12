#!/usr/bin/env python3
"""Generate RnnDrive app icons (cloud + lightning, blue-purple gradient).

Binary icons are regenerated from this script so they never need to be
committed by hand. Requires Pillow: pip install pillow
"""
import pathlib
from PIL import Image, ImageDraw

S = 1024
img = Image.new("RGB", (S, S))
px = img.load()
c1, c2 = (14, 165, 233), (124, 58, 237)
for y in range(S):
    for x in range(0, S, 4):
        t = (x + y) / (2 * S)
        col = tuple(int(c1[i] + (c2[i] - c1[i]) * t) for i in range(3))
        for dx in range(4):
            px[x + dx, y] = col

mask = Image.new("L", (S, S), 0)
ImageDraw.Draw(mask).rounded_rectangle([0, 0, S - 1, S - 1], radius=230, fill=255)
out = Image.new("RGBA", (S, S), (0, 0, 0, 0))
out.paste(img, (0, 0), mask)
d = ImageDraw.Draw(out)
d.rounded_rectangle([10, 10, S - 11, S - 11], radius=222, outline=(255, 255, 255, 46), width=6)
cloud = (255, 255, 255, 255)
d.ellipse([230, 360, 560, 690], fill=cloud)
d.ellipse([430, 280, 760, 610], fill=cloud)
d.ellipse([600, 400, 860, 680], fill=cloud)
d.rounded_rectangle([230, 500, 860, 700], radius=100, fill=cloud)
d.rounded_rectangle([300, 620, 790, 660], radius=20, fill=(226, 232, 255, 255))
bolt = [(560, 430), (430, 680), (545, 680), (480, 860), (700, 590), (580, 590), (660, 430)]
d.polygon(bolt, fill=(253, 224, 71, 255), outline=(255, 255, 255, 255), width=10)

icons = pathlib.Path(__file__).resolve().parent.parent / "app" / "src-tauri" / "icons"
for f in icons.rglob("*.png"):
    with Image.open(f) as old:
        size = old.size
    out.resize(size, Image.LANCZOS).save(f)
    print(f, size)
for name in ("icon.ico", "logo.ico"):
    out.save(icons / name, sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])
try:
    out.save(icons / "icon.icns")
except Exception as e:  # icns is desktop-only; Android does not need it
    print("icns skipped:", e)
