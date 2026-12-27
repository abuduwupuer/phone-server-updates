#!/usr/bin/env python3
"""v2.5.9 design render: admin WebView toolbar, light + dark.

Mirrors AdminWebActivity after the fix: status bar (36dp) kept clear
by stable insets, then a compact 56dp toolbar — back icon, title
(ellipsized), refresh + open-in-browser icons — hairline divider,
then the site admin page. Design render, not a device screenshot.
"""
import math
import os
from PIL import Image, ImageDraw, ImageFont

OUT = os.path.join(os.path.dirname(__file__), "..", "build", "outputs")
W, H = 1080, 1600
S = 3  # px per dp (360dp wide phone)
FONT_CANDIDATES = [
    "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
]


def font(size, bold=False):
    for p in FONT_CANDIDATES:
        if os.path.exists(p):
            return ImageFont.truetype(p, size, index=1 if bold else 0)
    return ImageFont.load_default()


def icon_back(d, cx, cy, u, color):
    w = max(2, int(1.7 * u))
    d.line([(cx + 3 * u, cy - 7.5 * u), (cx - 4.5 * u, cy),
            (cx + 3 * u, cy + 7.5 * u)], fill=color, width=w, joint="curve")


def icon_refresh(d, cx, cy, u, color):
    w = max(2, int(1.7 * u))
    r = 7.5 * u
    d.arc([cx - r, cy - r, cx + r, cy + r], start=-40, end=250,
          fill=color, width=w)
    # arrow head at top-right, matching UiKit ICON_REFRESH
    ax, ay = cx + 7.8 * u, cy - 7.8 * u
    d.line([(ax, ay), (ax - 0.2 * u, ay + 5.2 * u)], fill=color, width=w)
    d.line([(ax, ay), (ax - 5.2 * u, ay + 1.2 * u)], fill=color, width=w)


def icon_external(d, cx, cy, u, color):
    w = max(2, int(1.7 * u))
    # box
    d.rounded_rectangle([cx - 7.5 * u, cy - 4 * u, cx + 7.5 * u, cy + 7.5 * u],
                        radius=2 * u, outline=color, width=w)
    d.rectangle([cx - 1 * u, cy - 8 * u, cx + 8 * u, cy - 3 * u],
                fill=None)
    # arrow out of the top-right corner
    d.line([(cx + 2 * u, cy - 7.5 * u), (cx + 7.5 * u, cy - 7.5 * u),
            (cx + 7.5 * u, cy - 2 * u)], fill=color, width=w, joint="curve")
    d.line([(cx + 7.5 * u, cy - 7.5 * u), (cx - 1 * u, cy + 1 * u)],
           fill=color, width=w)


def render(dark):
    if dark:
        bg, card, text, muted = (18, 18, 18), (28, 28, 30), (242, 242, 242), (168, 168, 173)
        stroke = (58, 58, 60)
        page_bg = (16, 20, 28)
    else:
        bg, card, text, muted = (245, 245, 244), (255, 255, 255), (26, 26, 26), (95, 99, 104)
        stroke = (225, 225, 224)
        page_bg = (238, 242, 247)
    img = Image.new("RGB", (W, H), card)
    d = ImageDraw.Draw(img)

    # --- status bar (36dp): time left, vpn/5g/battery right ---
    sb = 36 * S
    d.text((16 * S, sb // 2), "15:21", font=font(15 * S), fill=text,
           anchor="lm")
    d.text((W - 16 * S, sb // 2), "VPN  5G  38%", font=font(13 * S),
           fill=text, anchor="rm")

    # --- toolbar (56dp) below the status bar ---
    ty = sb
    th = 56 * S
    cy = ty + th // 2
    u = S  # icon design unit: 24dp icon -> u = 1dp in px*S/… keep simple
    icon_back(d, 28 * S, cy, 1.6 * S, text)
    d.text((56 * S, cy), "后台首页", font=font(16 * S, bold=True),
           fill=text, anchor="lm")
    icon_refresh(d, W - 76 * S, cy, 1.6 * S, text)
    icon_external(d, W - 28 * S, cy, 1.6 * S, text)
    d.line([(0, ty + th), (W, ty + th)], fill=stroke, width=2)

    # --- site admin page below ---
    py = ty + th + 2
    d.rectangle([0, py, W, H], fill=page_bg)
    for i in range(3):
        yy = py + (28 + i * 6) * S
        d.line([(16 * S, yy), (32 * S, yy)], fill=text, width=2 * S)
    d.text((42 * S, py + 34 * S), "后台首页", font=font(16 * S),
           fill=text, anchor="lm")
    d.text((16 * S, py + 78 * S), "工作台", font=font(24 * S, bold=True),
           fill=text, anchor="lm")
    d.text((16 * S, py + 108 * S), "2026年12月25日 · admin",
           font=font(14 * S), fill=muted, anchor="lm")
    y = py + 140 * S
    for label, value, sub in [("今日订单", "0", "累计 0"),
                              ("今日收入", "¥0.00", "较昨日 持平"),
                              ("卡密库存", "0", "总计 0")]:
        d.rounded_rectangle([14 * S, y, W - 14 * S, y + 104 * S],
                            radius=12 * S, fill=card, outline=stroke, width=2)
        d.text((30 * S, y + 24 * S), label, font=font(14 * S), fill=muted,
               anchor="lm")
        d.text((30 * S, y + 56 * S), value, font=font(28 * S, bold=True),
               fill=text, anchor="lm")
        d.text((30 * S, y + 86 * S), sub, font=font(13 * S), fill=muted,
               anchor="lm")
        y += 118 * S
    return img


os.makedirs(OUT, exist_ok=True)
for dark, name in [(False, "ui-v259-admin-toolbar-light.png"),
                   (True, "ui-v259-admin-toolbar-dark.png")]:
    path = os.path.join(OUT, name)
    render(dark).save(path)
    print(path)
