#!/usr/bin/env python3
"""v2.5.6 launcher icon: user said the v2.5.5 icon image and colors
were wrong and asked for tech feel + silky smoothness. Three
candidates rendered with PIL (aurora mesh gradients, glow, glossy
slabs); candidate A (glowing server stack + orbit ring on deep
indigo-violet-cyan aurora) is installed. B/C kept as previews."""
import math
import os
from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.join(os.path.dirname(__file__), "..")
RES = os.path.join(ROOT, "app/src/main/res")
OUT = os.path.join(ROOT, "build/outputs")
S = 1024


def lerp(a, b, t):
    return tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(3))


def mesh_bg(base, blobs):
    """Aurora mesh: colored radial blobs blurred over a deep base."""
    im = Image.new("RGB", (S, S), base)
    layer = Image.new("RGB", (S, S), (0, 0, 0))
    d = ImageDraw.Draw(layer)
    for (cx, cy, r, color) in blobs:
        d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=color)
    layer = layer.filter(ImageFilter.GaussianBlur(190))
    # screen-blend blobs over base
    px_a, px_b = im.load(), layer.load()
    for y in range(0, S, 2):
        for x in range(0, S, 2):
            a, b = px_a[x, y], px_b[x, y]
            c = tuple(255 - (255 - a[i]) * (255 - b[i]) // 255 for i in range(3))
            px_a[x, y] = px_a[x + 1, y] = px_a[x, y + 1] = px_a[x + 1, y + 1] = c
    # diagonal silk sheen
    sheen = Image.new("L", (S, S), 0)
    sd = ImageDraw.Draw(sheen)
    sd.polygon([(0, 0), (S * 0.75, 0), (S * 0.25, S), (0, S)], fill=26)
    sheen = sheen.filter(ImageFilter.GaussianBlur(120))
    white = Image.new("RGB", (S, S), (210, 225, 255))
    return Image.composite(white, im, sheen)


def glow_dot(im, cx, cy, r, color, halo=3.2):
    layer = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    hr = r * halo
    d.ellipse((cx - hr, cy - hr, cx + hr, cy + hr), fill=color + (110,))
    layer = layer.filter(ImageFilter.GaussianBlur(r * 1.1))
    im.paste(layer, (0, 0), layer)
    d = ImageDraw.Draw(im)
    d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=(255, 255, 255))
    d.ellipse((cx - r * 0.62, cy - r * 0.62, cx + r * 0.62, cy + r * 0.62),
              fill=color)


def slab(im, cx, cy, w, h, top, bottom, dot_color):
    """Glossy rounded server slab with shadow, top highlight, slot."""
    x0, y0, x1, y1 = cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2
    rad = h * 0.34
    shadow = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ImageDraw.Draw(shadow).rounded_rectangle(
        (x0, y0 + 16, x1, y1 + 16), radius=rad, fill=(2, 6, 24, 150))
    shadow = shadow.filter(ImageFilter.GaussianBlur(22))
    im.paste(shadow, (0, 0), shadow)
    # vertical gradient body clipped to rounded rect
    body = Image.new("RGB", (S, S))
    bd = ImageDraw.Draw(body)
    for i in range(int(h)):
        bd.line((x0, y0 + i, x1, y0 + i), fill=lerp(top, bottom, i / h))
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle((x0, y0, x1, y1), radius=rad, fill=255)
    im.paste(body, (0, 0), mask)
    d = ImageDraw.Draw(im, "RGBA")
    # glass highlight band on upper half
    hl = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ImageDraw.Draw(hl).rounded_rectangle(
        (x0 + 6, y0 + 5, x1 - 6, y0 + h * 0.52), radius=rad * 0.8,
        fill=(255, 255, 255, 52))
    hl = hl.filter(ImageFilter.GaussianBlur(10))
    im.paste(hl, (0, 0), Image.composite(hl.split()[3], Image.new("L", (S, S), 0), mask))
    d = ImageDraw.Draw(im, "RGBA")
    d.rounded_rectangle((x0, y0, x1, y1), radius=rad,
                        outline=(255, 255, 255, 90), width=3)
    # slot line
    sy = cy
    d.rounded_rectangle((cx - w * 0.08, sy - 7, cx + w * 0.34, sy + 7),
                        radius=7, fill=(20, 40, 110, 90))
    glow_dot(im, cx - w * 0.32, cy, 17, dot_color)


def orbit_ring(im, cx, cy, rx, ry, angle, color, width=13, arc=(0, 360)):
    ring = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(ring)
    d.arc((cx - rx, cy - ry, cx + rx, cy + ry), arc[0], arc[1],
          fill=color + (255,), width=width)
    ring = ring.rotate(angle, center=(cx, cy), resample=Image.BICUBIC)
    glow = ring.filter(ImageFilter.GaussianBlur(16))
    im.paste(glow, (0, 0), glow)
    im.paste(ring, (0, 0), ring)


def candidate_a():
    """Aurora indigo/violet/cyan + glossy 3-slab server stack + orbit."""
    im = mesh_bg((10, 14, 38), [
        (170, 120, 430, (88, 60, 220)),    # violet top-left
        (880, 300, 400, (24, 90, 230)),    # blue right
        (760, 920, 460, (0, 170, 190)),    # cyan bottom-right
        (140, 880, 330, (30, 40, 140)),    # deep indigo bottom-left
    ])
    orbit_ring(im, 512, 512, 392, 150, -18, (94, 220, 255), 12, (15, 345))
    slab(im, 512, 356, 470, 128, (228, 238, 255), (72, 102, 232), (52, 230, 200))
    slab(im, 512, 512, 520, 138, (238, 246, 255), (86, 118, 242), (96, 200, 255))
    slab(im, 512, 672, 470, 128, (222, 234, 255), (62, 92, 222), (255, 190, 90))
    # front arc of orbit passing before the stack (depth)
    orbit_ring(im, 512, 512, 392, 150, -18, (140, 235, 255), 12, (15, 165))
    glow_dot(im, 858, 372, 20, (120, 240, 255))
    glow_dot(im, 180, 640, 13, (190, 160, 255))
    return im


def candidate_b():
    """Dark navy + glowing core sphere, orbit rings, circuit nodes."""
    im = mesh_bg((6, 10, 30), [
        (512, 470, 420, (30, 70, 200)),
        (120, 140, 320, (70, 40, 170)),
        (920, 880, 380, (0, 140, 170)),
    ])
    # core sphere with radial light
    core = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    cd = ImageDraw.Draw(core)
    for r in range(210, 0, -4):
        t = 1 - r / 210
        col = lerp((40, 90, 230), (170, 240, 255), t ** 1.6)
        cd.ellipse((512 - r, 500 - r, 512 + r, 500 + r), fill=col + (255,))
    glow = core.filter(ImageFilter.GaussianBlur(60))
    im.paste(glow, (0, 0), glow)
    im.paste(core, (0, 0), core)
    # server slots across the core
    d = ImageDraw.Draw(im, "RGBA")
    for i, y in enumerate((428, 500, 572)):
        w = 300 - abs(i - 1) * 56
        d.rounded_rectangle((512 - w / 2, y - 17, 512 + w / 2, y + 17),
                            radius=17, fill=(8, 18, 52, 120))
        glow_dot(im, 512 - w / 2 + 42, y, 12,
                 [(52, 230, 200), (140, 220, 255), (255, 190, 90)][i])
    orbit_ring(im, 512, 500, 400, 158, -20, (110, 225, 255), 11)
    orbit_ring(im, 512, 500, 400, 158, 24, (170, 150, 255), 9, (30, 330))
    glow_dot(im, 880, 330, 18, (130, 240, 255))
    glow_dot(im, 150, 700, 13, (190, 160, 255))
    return im


def candidate_c():
    """Silk light ribbons sweeping into layered server strata."""
    im = mesh_bg((12, 10, 40), [
        (200, 180, 420, (110, 60, 230)),
        (860, 240, 380, (30, 110, 240)),
        (700, 920, 440, (0, 190, 200)),
    ])
    ribbons = [
        (330, (150, 120, 255), (90, 200, 255)),
        (500, (90, 170, 255), (60, 240, 215)),
        (670, (70, 140, 250), (120, 255, 205)),
    ]
    for cy, c0, c1 in ribbons:
        layer = Image.new("RGBA", (S, S), (0, 0, 0, 0))
        d = ImageDraw.Draw(layer)
        pts_top, pts_bot = [], []
        for x in range(150, 875, 8):
            t = (x - 150) / 724
            wave = math.sin(t * math.pi) * -46 + math.sin(t * math.pi * 2) * 12
            thick = 34 + math.sin(t * math.pi) * 52
            pts_top.append((x, cy + wave - thick / 2))
            pts_bot.append((x, cy + wave + thick / 2))
        d.polygon(pts_top + pts_bot[::-1], fill=c1 + (255,))
        wash = Image.new("RGBA", (S, S), (0, 0, 0, 0))
        wd = ImageDraw.Draw(wash)
        for x in range(150, 875, 4):
            t = (x - 150) / 724
            wd.line((x, 0, x, S), fill=c0 + (int(235 * (1 - t)),))
        wash.putalpha(Image.composite(wash.split()[3],
                      Image.new("L", (S, S), 0), layer.split()[3]))
        layer.alpha_composite(wash)
        glow = layer.filter(ImageFilter.GaussianBlur(26))
        im.paste(glow, (0, 0), glow)
        im.paste(layer, (0, 0), layer)
        glow_dot(im, 262, cy - 26, 15, (160, 245, 255))
    return im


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


def preview(cands, path):
    sheet = Image.new("RGB", (1500, 760), (242, 242, 244))
    d = ImageDraw.Draw(sheet)
    d.rectangle((0, 520, 1500, 760), fill=(22, 22, 26))
    for i, im in enumerate(cands):
        x = 40 + i * 490
        sq = squircle(im.resize((330, 330), Image.LANCZOS))
        sheet.paste(sq, (x, 30), sq)
        ci = round_mask(im.resize((330, 330), Image.LANCZOS))
        sheet.paste(ci, (x + 140, 30), ci) if False else None
        for j, sz in enumerate((96, 64, 48)):
            sm = squircle(im.resize((sz, sz), Image.LANCZOS))
            sheet.paste(sm, (x + j * 130, 400), sm)
            sm2 = round_mask(im.resize((sz, sz), Image.LANCZOS))
            sheet.paste(sm2, (x + j * 130, 560), sm2)
    sheet.save(path)
    print("wrote", path)


def main():
    os.makedirs(OUT, exist_ok=True)
    cands = [candidate_a(), candidate_b(), candidate_c()]
    names = ["a-stack", "b-core", "c-ribbon"]
    for im, name in zip(cands, names):
        squircle(im.resize((512, 512), Image.LANCZOS)).save(
            os.path.join(OUT, f"ui-v256-icon-{name}.png"))
    preview(cands, os.path.join(OUT, "ui-v256-icon-candidates.png"))

    chosen = cands[0]
    # Legacy density bitmaps (full-bleed art, launcher masks it)
    densities = {"mdpi": 48, "hdpi": 72, "xhdpi": 96,
                 "xxhdpi": 144, "xxxhdpi": 192}
    for name, size in densities.items():
        folder = os.path.join(RES, "mipmap-" + name)
        os.makedirs(folder, exist_ok=True)
        icon = chosen.resize((size, size), Image.LANCZOS)
        squircle(icon).save(os.path.join(folder, "ic_launcher.png"))
        round_mask(icon).save(os.path.join(folder, "ic_launcher_round.png"))
        print("wrote", name, size)

    # Adaptive layers as high-res bitmaps: background = aurora field,
    # foreground = stack + orbit on transparency, both 432px (108dp
    # at xxxhdpi). Re-render foreground-only by drawing candidate A
    # art and using its own alpha via a transparent-canvas variant.
    bg = mesh_bg((10, 14, 38), [
        (170, 120, 430, (88, 60, 220)), (880, 300, 400, (24, 90, 230)),
        (760, 920, 460, (0, 170, 190)), (140, 880, 330, (30, 40, 140)),
    ])
    fg = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    # draw stack art onto transparent canvas: reuse candidate A over
    # transparent by temporarily compositing helpers on RGBA base
    base = Image.new("RGB", (S, S), (0, 0, 0))
    orbit_ring(base, 512, 512, 392, 150, -18, (94, 220, 255), 12, (15, 345))
    slab(base, 512, 356, 470, 128, (228, 238, 255), (72, 102, 232), (52, 230, 200))
    slab(base, 512, 512, 520, 138, (238, 246, 255), (86, 118, 242), (96, 200, 255))
    slab(base, 512, 672, 470, 128, (222, 234, 255), (62, 92, 222), (255, 190, 90))
    orbit_ring(base, 512, 512, 392, 150, -18, (140, 235, 255), 12, (15, 165))
    glow_dot(base, 858, 372, 20, (120, 240, 255))
    # alpha from luminance (art is bright on black)
    alpha = base.convert("L").point(lambda v: min(255, v * 2))
    fg = base.convert("RGBA")
    fg.putalpha(alpha)
    nodpi = os.path.join(RES, "drawable-nodpi")
    os.makedirs(nodpi, exist_ok=True)
    bg.resize((432, 432), Image.LANCZOS).save(
        os.path.join(nodpi, "ic_launcher_bg.png"))
    fg.resize((432, 432), Image.LANCZOS).save(
        os.path.join(nodpi, "ic_launcher_fg.png"))
    print("wrote adaptive bitmap layers")

    # Final preview of installed icon
    preview([chosen], os.path.join(OUT, "ui-v256-icon-preview.png"))


if __name__ == "__main__":
    main()
