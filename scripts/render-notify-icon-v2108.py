#!/usr/bin/env python3
"""v2.10.8 notification small icon: FULL-COLOR opaque tile.

History: v2.10.2 shipped a white-on-transparent silhouette PNG and
v2.10.6 claimed a baked blue tile, but the PNG pixels were still
white+transparent only. The user's vivo OriginOS shade renders a
monochrome silhouette on its own green tile (setColor ignored), so
the notification kept showing green. This time the icon is the
aurora launcher artwork composited onto an opaque blue-purple
gradient: every pixel has real blue/purple color, alpha is 255
everywhere, there is no silhouette for the shade to recolor.
"""
import collections
import pathlib

from PIL import Image

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC = ROOT / "app/src/main/res/mipmap-xxxhdpi/ic_launcher.png"
DENSITIES = {"mdpi": 24, "hdpi": 36, "xhdpi": 48,
             "xxhdpi": 72, "xxxhdpi": 96}


def master(size=384):
    # Diagonal blue-purple -> cyan gradient (aurora palette).
    top = (27, 32, 99)      # deep indigo
    mid = (51, 80, 212)     # aurora blue
    bot = (14, 124, 156)    # teal-cyan
    img = Image.new("RGB", (size, size))
    px = img.load()
    for y in range(size):
        for x in range(size):
            t = (x + y) / (2 * (size - 1))
            if t < 0.5:
                a, b, u = top, mid, t * 2
            else:
                a, b, u = mid, bot, (t - 0.5) * 2
            px[x, y] = tuple(round(a[i] + (b[i] - a[i]) * u)
                             for i in range(3))
    icon = Image.open(SRC).convert("RGBA").resize(
        (size, size), Image.LANCZOS)
    img.paste(icon, (0, 0), icon)
    return img.convert("RGBA")  # alpha 255 everywhere


def stats(path):
    im = Image.open(path).convert("RGBA")
    data = list(im.getdata())
    alpha = collections.Counter(p[3] for p in data)
    opaque = [p for p in data if p[3] == 255]
    blue_purple = sum(1 for r, g, b, a in opaque if b > g and b > r)
    green_dom = sum(1 for r, g, b, a in opaque
                    if g > r + 30 and g > b + 30)
    avg = tuple(round(sum(p[i] for p in opaque) / len(opaque))
                for i in range(3))
    common = collections.Counter(opaque).most_common(3)
    print(f"{path.name} {im.size[0]}x{im.size[1]} alpha={dict(alpha)} "
          f"avgRGB={avg} blue/purple-dominant="
          f"{blue_purple}/{len(opaque)} green-dominant={green_dom} "
          f"top={[(c[:3], n) for c, n in common]}")


def main():
    m = master()
    for density, px in DENSITIES.items():
        out = (ROOT / f"app/src/main/res/drawable-{density}"
               / "ic_stat_server.png")
        m.resize((px, px), Image.LANCZOS).save(out)
        stats(out)


if __name__ == "__main__":
    main()
