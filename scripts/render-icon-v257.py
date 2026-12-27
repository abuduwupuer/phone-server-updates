#!/usr/bin/env python3
"""v2.5.7 launcher icon: deep polish of candidate A (server stack +
orbit) after user said 'optimize A a thousand times'. Rendered at
2048 and downsampled for silky edges. Refinements vs v2.5.6 A:
richer aurora (multi-layer glow, silk light bands, dither noise,
vignette), glass slabs with top/side light, rim highlight, inter-
layer shadow + ambient reflection, glowing inset slot and status
dots, tapered gradient orbit ring with correct front/back occlusion
and a comet head with trail, tuned composition/safe zone."""
import math
import os
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.join(os.path.dirname(__file__), "..")
RES = os.path.join(ROOT, "app/src/main/res")
OUT = os.path.join(ROOT, "build/outputs")
S = 2048
CX = CY = S // 2


def lerp(a, b, t):
    return tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(3))


def aurora_bg():
    """Deep indigo base + screen-blended aurora blobs + silk bands."""
    y, x = np.mgrid[0:S, 0:S].astype(np.float32)
    img = np.zeros((S, S, 3), np.float32)
    base_top = np.array([16, 14, 54], np.float32)     # deep violet
    base_bot = np.array([4, 26, 48], np.float32)      # deep teal-navy
    t = (y / S)[..., None]
    img[:] = base_top * (1 - t) + base_bot * t
    blobs = [
        (300, 200, 900, (104, 62, 235), 0.95),    # violet top-left
        (1820, 560, 860, (26, 96, 240), 0.95),    # blue right
        (1560, 1880, 980, (0, 186, 196), 0.90),   # cyan bottom-right
        (220, 1820, 700, (38, 44, 150), 0.80),    # indigo bottom-left
        (1024, 1024, 760, (40, 80, 220), 0.55),   # center halo
        (1500, 240, 520, (150, 70, 220), 0.45),   # magenta kiss top-right
    ]
    for cx, cy, r, color, strength in blobs:
        d2 = ((x - cx) ** 2 + (y - cy) ** 2) / (r * r)
        fall = np.exp(-d2 * 2.2) * strength
        col = np.array(color, np.float32)
        img = 255 - (255 - img) * (1 - fall[..., None] * col / 255)
    # silk light bands: two flowing diagonal ribbons of light
    for phase, amp, width, color, strength in [
            (0.0, 130, 300, (120, 200, 255), 0.20),
            (2.4, 170, 460, (170, 140, 255), 0.13)]:
        center = 0.30 * S + 0.55 * x + amp * np.sin(x / S * 4.2 + phase)
        band = np.exp(-((y - center) ** 2) / (2 * width ** 2)) * strength
        col = np.array(color, np.float32)
        img = 255 - (255 - img) * (1 - band[..., None] * col / 255)
    # vignette for depth
    d = np.sqrt(((x - CX) / (0.78 * S)) ** 2 + ((y - CY) / (0.78 * S)) ** 2)
    img *= (1 - 0.34 * np.clip(d - 0.55, 0, 1) ** 2)[..., None]
    # dither noise against banding
    rng = np.random.default_rng(257)
    img += rng.normal(0, 1.6, (S, S, 1)).astype(np.float32)
    return Image.fromarray(np.clip(img, 0, 255).astype(np.uint8), "RGB")


def glow_dot(canvas, cx, cy, r, color):
    layer = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    for rr, alpha in [(r * 3.4, 46), (r * 2.2, 80), (r * 1.45, 120)]:
        d.ellipse((cx - rr, cy - rr, cx + rr, cy + rr),
                  fill=color + (alpha,))
    layer = layer.filter(ImageFilter.GaussianBlur(r * 0.9))
    canvas.alpha_composite(layer)
    d = ImageDraw.Draw(canvas)
    d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=(255, 255, 255, 255))
    d.ellipse((cx - r * 0.66, cy - r * 0.66, cx + r * 0.66, cy + r * 0.66),
              fill=color + (255,))
    hr = r * 0.30
    d.ellipse((cx - r * 0.34 - hr, cy - r * 0.38 - hr,
               cx - r * 0.34 + hr, cy - r * 0.38 + hr),
              fill=(255, 255, 255, 235))


def slab(canvas, cx, cy, w, h, top, mid, bottom, dot_color, slot_color):
    """Glass server slab: depth shadow, 3-stop body gradient, diagonal
    sheen, top highlight, cyan rim light, inset glowing slot."""
    x0, y0, x1, y1 = cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2
    rad = h * 0.36
    # soft cast shadow + colored ambient reflection below
    shadow = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    sd = ImageDraw.Draw(shadow)
    sd.rounded_rectangle((x0 + 10, y0 + 44, x1 + 10, y1 + 44),
                         radius=rad, fill=(2, 4, 26, 165))
    sd.rounded_rectangle((x0 + 60, y1 - 6, x1 - 60, y1 + 66),
                         radius=36, fill=bottom + (70,))
    canvas.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(38)))
    # body gradient (top light -> mid -> saturated bottom)
    body = Image.new("RGB", (S, S))
    bd = ImageDraw.Draw(body)
    for i in range(int(h)):
        tt = i / h
        col = lerp(top, mid, tt / 0.45) if tt < 0.45 else \
            lerp(mid, bottom, (tt - 0.45) / 0.55)
        bd.line((x0, y0 + i, x1, y0 + i), fill=col)
    # diagonal silk sheen across the body
    sheen = Image.new("L", (S, S), 0)
    ImageDraw.Draw(sheen).polygon(
        [(x0 + w * 0.08, y1), (x0 + w * 0.42, y0),
         (x0 + w * 0.66, y0), (x0 + w * 0.34, y1)], fill=44)
    sheen = sheen.filter(ImageFilter.GaussianBlur(46))
    body = Image.composite(Image.new("RGB", (S, S), (225, 240, 255)),
                           body, sheen)
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle((x0, y0, x1, y1),
                                           radius=rad, fill=255)
    canvas.paste(body, (0, 0), mask)
    d = ImageDraw.Draw(canvas, "RGBA")
    # glass highlight on upper half
    hl = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ImageDraw.Draw(hl).rounded_rectangle(
        (x0 + 14, y0 + 10, x1 - 14, y0 + h * 0.54),
        radius=rad * 0.82, fill=(255, 255, 255, 40))
    hl = hl.filter(ImageFilter.GaussianBlur(18))
    hl.putalpha(Image.composite(hl.split()[3],
                                Image.new("L", (S, S), 0), mask))
    canvas.alpha_composite(hl)
    d = ImageDraw.Draw(canvas, "RGBA")
    # edge: bright top rim fading to cyan bottom rim light
    d.rounded_rectangle((x0, y0, x1, y1), radius=rad,
                        outline=(255, 255, 255, 150), width=5)
    d.line((x0 + rad, y1 - 3, x1 - rad, y1 - 3),
           fill=(150, 245, 255, 200), width=6)
    # inset slot with glowing core line
    sx0, sx1, sy = cx - w * 0.10, cx + w * 0.36, cy
    d.rounded_rectangle((sx0, sy - 17, sx1, sy + 17), radius=17,
                        fill=(10, 22, 74, 120))
    d.rounded_rectangle((sx0 + 12, sy - 6, sx1 - 12, sy + 6), radius=6,
                        fill=slot_color + (235,))
    # vent dots right side
    for i in range(3):
        vx = cx + w * 0.405
        vy = cy - 34 + i * 34
        d.ellipse((vx - 9, vy - 9, vx + 9, vy + 9),
                  fill=(255, 255, 255, 110))
    glow_dot(canvas, cx - w * 0.335, cy, 36, dot_color)


def orbit(canvas, front):
    """Tapered gradient orbit ring; front half drawn over the stack,
    back half behind it. Comet head + trail on the front arc."""
    rx, ry, ang = 786, 272, math.radians(-16)
    ca, sa = math.cos(ang), math.sin(ang)
    steps = 360
    layer = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    prev = None
    for i in range(steps + 1):
        t = i / steps * 2 * math.pi
        is_front = math.sin(t) > 0
        px = CX + rx * math.cos(t) * ca - ry * math.sin(t) * sa
        py = CY + rx * math.cos(t) * sa + ry * math.sin(t) * ca
        if prev is not None and is_front == front:
            # width/alpha taper: thin at left tip, bold front-right
            taper = 0.45 + 0.55 * (0.5 + 0.5 * math.cos(t - 0.7))
            width = max(4, int(30 * taper)) if front else \
                max(3, int(20 * taper))
            col = lerp((150, 130, 255), (80, 235, 255),
                       0.5 + 0.5 * math.cos(t - 2.4))
            alpha = 255 if front else 175
            d.line((prev[0], prev[1], px, py), fill=col + (alpha,),
                   width=width)
            d.ellipse((px - width / 2, py - width / 2,
                       px + width / 2, py + width / 2),
                      fill=col + (alpha,))
        prev = (px, py)
    glow = layer.filter(ImageFilter.GaussianBlur(30))
    canvas.alpha_composite(glow)
    canvas.alpha_composite(layer)
    if front:
        # comet head at front-right with fading trail behind it
        head_t = 0.62
        for k in range(26, -1, -1):
            t = head_t - k * 0.022
            px = CX + rx * math.cos(t) * ca - ry * math.sin(t) * sa
            py = CY + rx * math.cos(t) * sa + ry * math.sin(t) * ca
            r = 30 * (1 - k / 30) + 4
            a = int(200 * (1 - k / 27))
            trail = Image.new("RGBA", (S, S), (0, 0, 0, 0))
            ImageDraw.Draw(trail).ellipse(
                (px - r, py - r, px + r, py + r),
                fill=(170, 245, 255, a))
            canvas.alpha_composite(
                trail.filter(ImageFilter.GaussianBlur(r * 0.7)))
        hx = CX + rx * math.cos(head_t) * ca - ry * math.sin(head_t) * sa
        hy = CY + rx * math.cos(head_t) * sa + ry * math.sin(head_t) * ca
        glow_dot(canvas, hx, hy, 34, (140, 240, 255))


def foreground():
    """Stack + orbit on transparency (adaptive-icon fg layer)."""
    canvas = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    # halo behind stack
    halo = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ImageDraw.Draw(halo).ellipse((CX - 720, CY - 640, CX + 720, CY + 640),
                                 fill=(70, 130, 255, 66))
    canvas.alpha_composite(halo.filter(ImageFilter.GaussianBlur(190)))
    orbit(canvas, front=False)
    slab(canvas, CX, 706, 962, 262, (232, 242, 255), (96, 140, 242),
         (44, 66, 214), (44, 232, 196), (120, 245, 220))
    slab(canvas, CX, 1024, 1064, 282, (240, 248, 255), (110, 156, 250),
         (54, 86, 228), (92, 205, 255), (150, 225, 255))
    slab(canvas, CX, 1346, 962, 262, (226, 238, 255), (86, 128, 236),
         (36, 60, 202), (255, 186, 84), (255, 214, 150))
    orbit(canvas, front=True)
    glow_dot(canvas, 356, 1308, 24, (196, 168, 255))
    glow_dot(canvas, 1712, 640, 20, (150, 235, 255))
    return canvas


def round_mask(im):
    s = im.size[0]
    mask = Image.new("L", (s * 4, s * 4), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, s * 4, s * 4), fill=255)
    mask = mask.resize((s, s), Image.LANCZOS)
    out = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    out.paste(im, (0, 0), mask)
    return out


def squircle(im, frac=0.225):
    s = im.size[0]
    mask = Image.new("L", (s * 4, s * 4), 0)
    ImageDraw.Draw(mask).rounded_rectangle(
        (0, 0, s * 4, s * 4), radius=int(s * 4 * frac), fill=255)
    mask = mask.resize((s, s), Image.LANCZOS)
    out = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    out.paste(im, (0, 0), mask)
    return out


def main():
    os.makedirs(OUT, exist_ok=True)
    bg = aurora_bg()
    fg = foreground()
    full = bg.convert("RGBA")
    full.alpha_composite(fg)
    full_rgb = full.convert("RGB")
    # master + big preview
    full_rgb.save(os.path.join(OUT, "ui-v257-icon-master.png"))
    squircle(full_rgb.resize((768, 768), Image.LANCZOS)).save(
        os.path.join(OUT, "ui-v257-icon-big.png"))
    # old vs new comparison sheet
    old = Image.open(os.path.join(OUT, "ui-v256-icon-a-stack.png")) \
        .convert("RGBA").resize((512, 512), Image.LANCZOS)
    new = squircle(full_rgb.resize((512, 512), Image.LANCZOS))
    sheet = Image.new("RGB", (1720, 980), (240, 240, 244))
    sheet.paste(old, (40, 40), old)
    sheet.paste(new, (592, 40), new)
    circ = round_mask(full_rgb.resize((512, 512), Image.LANCZOS))
    sheet.paste(circ, (1144, 40), circ)
    d = ImageDraw.Draw(sheet)
    d.rectangle((0, 600, 1720, 980), fill=(20, 20, 26))
    for j, sz in enumerate((144, 96, 64, 48)):
        x = 70 + j * 400
        so = squircle(old.resize((sz, sz), Image.LANCZOS))
        sheet.paste(so, (x, 640), so)
        sm = squircle(full_rgb.resize((sz, sz), Image.LANCZOS))
        sheet.paste(sm, (x + 170, 640), sm)
        sm2 = round_mask(full_rgb.resize((sz, sz), Image.LANCZOS))
        sheet.paste(sm2, (x + 170, 820), sm2)
    sheet.save(os.path.join(OUT, "ui-v257-icon-compare.png"))
    print("wrote previews")
    # legacy density bitmaps
    for name, size in {"mdpi": 48, "hdpi": 72, "xhdpi": 96,
                       "xxhdpi": 144, "xxxhdpi": 192}.items():
        folder = os.path.join(RES, "mipmap-" + name)
        os.makedirs(folder, exist_ok=True)
        icon = full_rgb.resize((size, size), Image.LANCZOS)
        squircle(icon).save(os.path.join(folder, "ic_launcher.png"))
        round_mask(icon).save(os.path.join(folder, "ic_launcher_round.png"))
        print("wrote", name, size)
    # adaptive layers 432px; fg art scaled into safe zone
    nodpi = os.path.join(RES, "drawable-nodpi")
    os.makedirs(nodpi, exist_ok=True)
    bg.resize((432, 432), Image.LANCZOS).save(
        os.path.join(nodpi, "ic_launcher_bg.png"))
    fg_small = fg.resize((432, 432), Image.LANCZOS)
    fg_layer = Image.new("RGBA", (432, 432), (0, 0, 0, 0))
    inner = fg_small.resize((372, 372), Image.LANCZOS)
    fg_layer.paste(inner, (30, 30), inner)
    fg_layer.save(os.path.join(nodpi, "ic_launcher_fg.png"))
    print("wrote adaptive bitmap layers")


if __name__ == "__main__":
    main()
