#!/usr/bin/env python3
"""v2.5.5 launcher icon: user said the deep-ink icon was not pretty
and colorful is fine. Bright blue -> teal -> green diagonal
gradient, white phone outline with two server racks inside, amber
status dot. No letters, no glow, no glass. Generates legacy
density bitmaps + preview."""
import os
from PIL import Image, ImageDraw

ROOT = os.path.join(os.path.dirname(__file__), "..")
RES = os.path.join(ROOT, "app/src/main/res")
OUT = os.path.join(ROOT, "build/outputs")

WHITE = (255, 255, 255)
ACCENT = (251, 191, 36)  # amber status dot
MID = (15, 118, 110)     # deep teal rack detail
GRAD = [(37, 99, 235), (14, 165, 164), (34, 197, 94)]  # blue/teal/green


def gradient_bg(s):
    """Diagonal three-stop gradient, drawn small then upscaled."""
    n = 256
    small = Image.new("RGB", (n, n))
    px = small.load()
    for y in range(n):
        for x in range(n):
            t = (x + y) / (2 * (n - 1))
            if t < 0.5:
                a, b, u = GRAD[0], GRAD[1], t * 2
            else:
                a, b, u = GRAD[1], GRAD[2], (t - 0.5) * 2
            px[x, y] = tuple(round(a[i] + (b[i] - a[i]) * u)
                             for i in range(3))
    return small.resize((s, s), Image.BILINEAR)


def draw_icon(size):
    """Draw on the 108-unit adaptive-icon grid, supersampled."""
    ss = 4
    s = size * ss
    k = s / 108.0
    im = gradient_bg(s)
    d = ImageDraw.Draw(im)

    def rr(box, r, **kw):
        d.rounded_rectangle([v * k for v in box], radius=r * k, **kw)

    def circ(cx, cy, r, fill):
        d.ellipse([(cx - r) * k, (cy - r) * k, (cx + r) * k, (cy + r) * k], fill=fill)

    # phone outline (content stays inside the 66dp adaptive safe zone)
    rr((36, 25, 72, 83), 8, outline=WHITE, width=max(1, round(5 * k)))
    # two server racks
    for i, y in enumerate((37.5, 53)):
        rr((43.5, y, 64.5, y + 10.5), 3, fill=WHITE)
        circ(47.8, y + 5.25, 2.1, ACCENT if i == 0 else (110, 231, 183))
        rr((52.5, y + 4.1, 61.5, y + 6.4), 1.15, fill=MID)
    # home bar
    rr((50, 72.5, 58, 75), 1.25, fill=WHITE)
    return im.resize((size, size), Image.LANCZOS)


def round_mask(im):
    s = im.size[0]
    mask = Image.new("L", (s * 4, s * 4), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, s * 4, s * 4), fill=255)
    mask = mask.resize((s, s), Image.LANCZOS)
    out = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    out.paste(im, (0, 0), mask)
    return out


def squircle(im, frac=0.22):
    s = im.size[0]
    mask = Image.new("L", (s * 4, s * 4), 0)
    ImageDraw.Draw(mask).rounded_rectangle(
        (0, 0, s * 4, s * 4), radius=int(s * 4 * frac), fill=255)
    mask = mask.resize((s, s), Image.LANCZOS)
    out = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    out.paste(im, (0, 0), mask)
    return out


def main():
    densities = {"mdpi": 48, "hdpi": 72, "xhdpi": 96,
                 "xxhdpi": 144, "xxxhdpi": 192}
    for name, size in densities.items():
        folder = os.path.join(RES, "mipmap-" + name)
        os.makedirs(folder, exist_ok=True)
        icon = draw_icon(size)
        squircle(icon).save(os.path.join(folder, "ic_launcher.png"))
        round_mask(icon).save(os.path.join(folder, "ic_launcher_round.png"))
        print("wrote", name, size)

    # Preview sheet: large squircle + circle crop + desktop small sizes
    # on light and dark backgrounds.
    big = draw_icon(432)
    sheet = Image.new("RGB", (1280, 600), (245, 245, 244))
    d = ImageDraw.Draw(sheet)
    d.rectangle((640, 0, 1280, 600), fill=(24, 24, 24))
    for x0 in (0, 640):
        sq = squircle(big.resize((280, 280), Image.LANCZOS))
        sheet.paste(sq, (x0 + 30, 40), sq)
        ci = round_mask(big.resize((280, 280), Image.LANCZOS))
        sheet.paste(ci, (x0 + 330, 40), ci)
        for i, sz in enumerate((96, 72, 48)):
            small = squircle(big.resize((sz, sz), Image.LANCZOS))
            sheet.paste(small, (x0 + 40 + i * 130, 400), small)
            small_r = round_mask(big.resize((sz, sz), Image.LANCZOS))
            sheet.paste(small_r, (x0 + 40 + i * 130, 400 + 120), small_r)
    os.makedirs(OUT, exist_ok=True)
    path = os.path.join(OUT, "ui-v255-icon-preview.png")
    sheet.save(path)
    print("wrote", path)


if __name__ == "__main__":
    main()
