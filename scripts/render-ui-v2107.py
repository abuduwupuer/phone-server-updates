#!/usr/bin/env python3
"""v2.10.7 design render: dashboard visit tile (今日访问/总共),
light+dark, incl. large counts. Design render, not a screenshot.
Tile geometry mirrors MainActivity.buildDashboard: two cells per
row, name 12.5sp, value 15sp bold single line, note 11sp."""
import os
from PIL import Image, ImageDraw, ImageFont

OUT = os.path.join(os.path.dirname(__file__), "..", "build", "outputs")
W = 1080
FONTS = ["/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
         "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc"]


def font(size, bold=False):
    for p in FONTS:
        if os.path.exists(p):
            return ImageFont.truetype(p, size, index=1 if bold else 0)
    return ImageFont.load_default()


LIGHT = dict(bg=(245, 245, 244), card=(255, 255, 255),
             cell=(247, 247, 246), stroke=(220, 220, 218),
             text=(30, 30, 30), muted=(110, 110, 108))
DARK = dict(bg=(18, 18, 18), card=(32, 32, 32), cell=(40, 40, 40),
            stroke=(58, 58, 58), text=(238, 238, 238),
            muted=(160, 160, 160))

# dp scale: 1080px wide phone ~ 360dp -> 3px/dp
S = 3


def tile(d, c, x, y, w, name, value, note=None):
    h = (8 + 18 + 4 + 22 + (2 + 16 if note else 0) + 8) * S
    d.rounded_rectangle([x, y, x + w, y + h], 12 * S, fill=c["cell"],
                        outline=c["stroke"], width=2)
    tx = x + 12 * S
    d.text((tx, y + 8 * S), name, font=font(int(12.5 * S)),
           fill=c["muted"])
    vf = font(15 * S, True)
    vw = d.textlength(value, font=vf)
    assert vw <= w - 24 * S, f"value overflow: {value} {vw} > {w}"
    d.text((tx, y + (8 + 18 + 4) * S), value, font=vf, fill=c["text"])
    if note:
        d.text((tx, y + (8 + 18 + 4 + 22 + 2) * S), note,
               font=font(11 * S), fill=c["muted"])
    return h


def render(c, path):
    img = Image.new("RGB", (W, 900), c["bg"])
    d = ImageDraw.Draw(img)
    x0, x1 = 16*S, W - 16*S
    d.rounded_rectangle([x0, 48, x1, 852], 36, fill=c["card"],
                        outline=c["stroke"], width=2)
    d.text((x0 + 18*S, 84), "服务器工作台", font=font(46, True),
           fill=c["text"])
    cell_w = (x1 - x0 - 36*S - 10 * S) // 2
    y = 180
    h = tile(d, c, x0 + 18*S, y, cell_w, "今日 / 总访问",
             "128 · 总 1.2万", "不含图片样式文件")
    tile(d, c, x0 + 18*S + cell_w + 10 * S, y, cell_w, "今日收款",
         "3 笔 · ¥36.50")
    y += h + 10 * S
    h = tile(d, c, x0 + 18*S, y, cell_w, "今日 / 总访问",
             "9999 · 总 123万", "不含图片样式文件")
    tile(d, c, x0 + 18*S + cell_w + 10 * S, y, cell_w, "今日 / 总访问",
             "0 · 总 0", "不含图片样式文件")
    img.save(path)
    print(path)


os.makedirs(OUT, exist_ok=True)
render(LIGHT, os.path.join(OUT, "ui-v2107-visits-light.png"))
render(DARK, os.path.join(OUT, "ui-v2107-visits-dark.png"))
