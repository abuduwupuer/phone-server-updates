#!/usr/bin/env python3
"""v4.2.1: user-supplied artwork -> launcher + notification icons.

Source: ~/workspace/user/files/1000081635_8_ay7k.png (1254x1254 JPEG
bytes, full-bleed rounded-square art on black corners).

Outputs (all densities):
- mipmap-*/ic_launcher.png       rounded-corner alpha mask
- mipmap-*/ic_launcher_round.png circle alpha mask
- drawable-nodpi/ic_launcher_bg  blurred zoom of the art (opaque)
- drawable-nodpi/ic_launcher_fg  art at 76% centered, rounded mask,
  so adaptive-icon masks crop only a sliver of the edges and the
  WeChat/Alipay/shield details stay visible. No monochrome layer
  (vivo green-tile saga, see ic_launcher.xml comment).
- drawable-*/ic_stat_server.png  opaque full-color art for the
  notification small/large icon fallback paths.

The workbench hero default and brand logo render @mipmap/ic_launcher,
so they pick up the new art automatically.
"""
import pathlib
from PIL import Image, ImageDraw, ImageFilter

ROOT = pathlib.Path(__file__).resolve().parent.parent
RES = ROOT / "app/src/main/res"
SRC = pathlib.Path.home() / "workspace/user/files/1000081635_8_ay7k.png"

src = Image.open(SRC).convert("RGB")
side = min(src.size)
src = src.crop(((src.width - side) // 2, (src.height - side) // 2,
                (src.width + side) // 2, (src.height + side) // 2))


def rounded_mask(size, radius_ratio=0.22):
    mask = Image.new("L", (size * 4, size * 4), 0)
    d = ImageDraw.Draw(mask)
    d.rounded_rectangle([0, 0, size * 4 - 1, size * 4 - 1],
                        radius=int(size * 4 * radius_ratio), fill=255)
    return mask.resize((size, size), Image.LANCZOS)


def circle_mask(size):
    mask = Image.new("L", (size * 4, size * 4), 0)
    d = ImageDraw.Draw(mask)
    d.ellipse([0, 0, size * 4 - 1, size * 4 - 1], fill=255)
    return mask.resize((size, size), Image.LANCZOS)


def art(size, mask=None):
    im = src.resize((size, size), Image.LANCZOS).convert("RGBA")
    if mask is not None:
        im.putalpha(mask(size))
    return im


for density, size in [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96),
                      ("xxhdpi", 144), ("xxxhdpi", 192)]:
    art(size, rounded_mask).save(
        RES / f"mipmap-{density}/ic_launcher.png", optimize=True)
    art(size, circle_mask).save(
        RES / f"mipmap-{density}/ic_launcher_round.png", optimize=True)

for density, size in [("mdpi", 24), ("hdpi", 36), ("xhdpi", 48),
                      ("xxhdpi", 72), ("xxxhdpi", 96)]:
    # Opaque everywhere: a transparent/white silhouette is what vivo
    # recolored onto its green tile in earlier rounds.
    art(size).save(RES / f"drawable-{density}/ic_stat_server.png",
                   optimize=True)

# Adaptive layers, 432x432 (108dp @ xxxhdpi).
bg = src.resize((432, 432), Image.LANCZOS).filter(
    ImageFilter.GaussianBlur(24)).convert("RGB")
# Darken slightly so the foreground art pops.
bg = Image.blend(bg, Image.new("RGB", (432, 432), (4, 10, 40)), 0.35)
bg.save(RES / "drawable-nodpi/ic_launcher_bg.png", optimize=True)

fg = Image.new("RGBA", (432, 432), (0, 0, 0, 0))
inner = int(432 * 0.76)
fg.alpha_composite(art(inner, rounded_mask),
                   ((432 - inner) // 2, (432 - inner) // 2))
fg.save(RES / "drawable-nodpi/ic_launcher_fg.png", optimize=True)
print("icons written")
