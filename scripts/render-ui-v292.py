#!/usr/bin/env python3
"""v2.9.2 design renders: record page empty vs with entries,
light+dark. Design renders, not screenshots."""
import os
from PIL import Image, ImageDraw, ImageFont

OUT = os.path.join(os.path.dirname(__file__), "..", "build", "outputs")
W, H = 540, 1200
FONTS = ["/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
         "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc"]

def font(size, bold=False):
    for p in FONTS:
        if os.path.exists(p):
            return ImageFont.truetype(p, size, index=1 if bold else 0)
    return ImageFont.load_default()

LIGHT = dict(bg=(245,245,244), card=(255,255,255), stroke=(220,220,218),
             text=(30,30,30), muted=(110,110,108), chip=(238,238,236),
             sel=(51,92,125), code=(250,250,249))
DARK = dict(bg=(18,18,18), card=(32,32,32), stroke=(58,58,58),
            text=(238,238,238), muted=(160,160,160), chip=(42,42,42),
            sel=(51,92,125), code=(24,24,24))

def page(c, lines, toggle):
    img = Image.new("RGB", (W, H), c["bg"]); d = ImageDraw.Draw(img)
    d.text((24, 18), "9:41", font=font(20), fill=c["muted"])
    d.text((W-110, 18), "5G  80%", font=font(20), fill=c["muted"])
    d.text((24, 64), "手机服务器", font=font(30, True), fill=c["text"])
    d.text((24, 108), "把这台手机变成网站服务器", font=font(19), fill=c["muted"])
    tabs = ["收款", "运行环境", "文件", "记录"]
    y = 152; gap = 10; cw = (W-48-gap*3)/4
    for i, t in enumerate(tabs):
        x = 24 + i*(cw+gap)
        fill = c["sel"] if i == 3 else c["chip"]
        d.rounded_rectangle([x, y, x+cw, y+46], 23, fill=fill)
        col = (255,255,255) if i == 3 else c["muted"]
        tw = d.textlength(t, font=font(21, True))
        d.text((x+(cw-tw)/2, y+9), t, font=font(21, True), fill=col)
    y += 70
    # log card height follows content: title + code box + buttons
    code_h = 20 + len(lines)*30
    card_h = 64 + code_h + 76
    d.rounded_rectangle([24, y, W-24, y+card_h], 18, fill=c["card"],
                        outline=c["stroke"], width=1)
    d.text((48, y+20), "运行记录（日志）", font=font(24, True), fill=c["text"])
    cy = y + 64
    d.rounded_rectangle([48, cy, W-48, cy+code_h], 14, fill=c["code"],
                        outline=c["stroke"], width=1)
    for i, line in enumerate(lines):
        d.text((68, cy+12+i*30), line, font=font(19), fill=c["text"])
    by = cy + code_h + 16
    labels = ["刷新记录"] + ([toggle] if toggle else []) + ["清空记录"]
    bw = (W-96-(len(labels)-1)*12)/len(labels)
    for i, t in enumerate(labels):
        x = 48 + i*(bw+12)
        d.rounded_rectangle([x, by, x+bw, by+44], 12, fill=c["chip"])
        tw = d.textlength(t, font=font(19))
        d.text((x+(bw-tw)/2, by+9), t, font=font(19), fill=c["text"])
    d.rectangle([0, H-92, W, H], fill=c["card"])
    d.line([(0, H-92), (W, H-92)], fill=c["stroke"], width=1)
    for i, t in enumerate(["首页", "网站", "工具", "我的"]):
        x = W/4*i + W/8
        col = c["sel"] if i == 2 else c["muted"]
        if i == 2 and c is DARK: col = (143,180,214)
        d.ellipse([x-11, H-76, x+11, H-54], outline=col, width=3)
        tw = d.textlength(t, font=font(19, i == 2))
        d.text((x-tw/2, H-46), t, font=font(19, i == 2), fill=col)
    return img

EMPTY = ["暂无记录"]
FULL = ["[12-25 21:02:11] 服务器已启动",
        "[12-25 21:02:14] 外网网址已生成",
        "[12-25 21:03:02] 访问 / 200",
        "[12-25 21:03:09] 访问 /admin 200",
        "[12-25 21:04:31] 收款到账 ¥9.91",
        "[12-25 21:05:00] 访问 /order 200",
        "[12-25 21:06:12] 自动备份完成",
        "[12-25 21:07:45] 访问 / 200"]

for name, c in [("light", LIGHT), ("dark", DARK)]:
    sheet = Image.new("RGB", (W*2+12, H), (128,128,128))
    sheet.paste(page(c, EMPTY, None), (0, 0))
    sheet.paste(page(c, FULL, "展开全部 80 条"), (W+12, 0))
    path = os.path.join(OUT, f"ui-v292-log-{name}.png")
    sheet.save(path)
    print(path)
