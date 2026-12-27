#!/usr/bin/env python3
"""v2.6.6 design renders: beginner shop-opening guide.
Design renders, not screenshots."""
import os
from PIL import Image, ImageDraw, ImageFont

OUT = os.path.join(os.path.dirname(__file__), "..", "build", "outputs")
W, H = 1080, 2400
FONTS = ["/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
         "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc"]

def font(size, bold=False):
    for p in FONTS:
        if os.path.exists(p):
            return ImageFont.truetype(p, size, index=1 if bold else 0)
    return ImageFont.load_default()

def wrap(d, text, fnt, max_w):
    lines = []
    for para in text.split("\n"):
        line = ""
        for ch in para:
            if d.textlength(line + ch, font=fnt) > max_w and line:
                lines.append(line); line = ch
            else:
                line += ch
        lines.append(line)
    return lines

def rr(d, box, r, fill=None, outline=None, width=1):
    d.rounded_rectangle(box, radius=r, fill=fill, outline=outline, width=width)

LIGHT = dict(bg=(245,245,244), card=(255,255,255), stroke=(220,220,218),
             text=(30,30,30), muted=(110,110,108), primary=(51,92,125),
             btn_text=(255,255,255), track=(232,232,230))
DARK = dict(bg=(18,18,18), card=(32,32,32), stroke=(58,58,58),
            text=(238,238,238), muted=(160,160,160), primary=(92,140,180),
            btn_text=(255,255,255), track=(48,48,48))

def base(c):
    img = Image.new("RGB", (W, H), c["bg"])
    d = ImageDraw.Draw(img, "RGBA")
    d.rectangle([0, 0, W, H], fill=(0, 0, 0, 110))
    return img, d

def big_btn(d, c, x0, x1, y, label, filled=True):
    if filled:
        rr(d, [x0, y, x1, y + 132], 30, fill=c["primary"])
        col = c["btn_text"]
    else:
        rr(d, [x0, y, x1, y + 132], 30, fill=c["card"],
           outline=c["stroke"], width=3)
        col = c["text"]
    f = font(50, True)
    tw = d.textlength(label, font=f)
    d.text(((x0 + x1 - tw) / 2, y + 36), label, font=f, fill=col)
    return y + 132

def nav_row(d, c, x0, x1, y, labels):
    f = font(42)
    n = len(labels)
    bw = (x1 - x0 - (n - 1) * 24) // n
    for i, label in enumerate(labels):
        bx = x0 + i * (bw + 24)
        rr(d, [bx, y, bx + bw, y + 104], 52, fill=c["card"],
           outline=c["stroke"], width=3)
        tw = d.textlength(label, font=f)
        d.text((bx + (bw - tw) / 2, y + 28), label, font=f, fill=c["text"])
    return y + 104

def intro(c, path):
    img, d = base(c)
    x0, x1, y0, y1 = 90, W - 90, 560, 1780
    rr(d, [x0, y0, x1, y1], 42, fill=c["card"])
    cx = W // 2
    def center(text, y, f, col):
        tw = d.textlength(text, font=f)
        d.text((cx - tw / 2, y), text, font=f, fill=col)
    center("新手开店向导", y0 + 90, font(68, True), c["text"])
    center("3", y0 + 240, font(150, True), c["primary"])
    center("共 12 步，每步只做一件事", y0 + 480, font(46), c["muted"])
    center("已完成的会自动跳过，中途退出下次接着走", y0 + 560,
           font(42), c["muted"])
    center("已完成 0/12 步", y0 + 680, font(40), c["muted"])
    big_btn(d, c, x0 + 60, x1 - 60, y0 + 800, "直接开始", filled=False)
    img.save(path); print(path)

def question(c, path, kicker, title, body, primary, secondary,
             done_n, nav=("跳过这步", "先退出")):
    img, d = base(c)
    x0, x1, y0 = 90, W - 90, 430
    body_f = font(48)
    lines = wrap(d, body, body_f, x1 - x0 - 120)
    y1 = y0 + 640 + len(lines) * 72 + (170 if secondary else 0) + 220
    rr(d, [x0, y0, x1, y1], 42, fill=c["card"])
    # progress bar
    bx0, bx1, by = x0 + 60, x1 - 60, y0 + 60
    rr(d, [bx0, by, bx1, by + 22], 11, fill=c["track"])
    if done_n:
        rr(d, [bx0, by, bx0 + (bx1 - bx0) * done_n // 12, by + 22],
           11, fill=c["primary"])
    d.text((bx0, by + 44), f"已完成 {done_n}/12 步",
           font=font(38), fill=c["muted"])
    d.text((bx0, by + 150), kicker, font=font(40, True),
           fill=c["primary"])
    d.text((bx0, by + 220), title, font=font(72, True), fill=c["text"])
    ty = by + 350
    for ln in lines:
        d.text((bx0, ty), ln, font=body_f, fill=c["muted"]); ty += 72
    y = big_btn(d, c, bx0, bx1, ty + 50, primary, filled=True)
    if secondary:
        y = big_btn(d, c, bx0, bx1, y + 36, secondary, filled=False)
    nav_row(d, c, bx0, bx1, y + 44, list(nav))
    img.save(path); print(path)

def done(c, path):
    img, d = base(c)
    x0, x1, y0, y1 = 90, W - 90, 380, 2050
    rr(d, [x0, y0, x1, y1], 42, fill=c["card"])
    bx0, bx1 = x0 + 60, x1 - 60
    rr(d, [bx0, y0 + 60, bx1, y0 + 82], 11, fill=c["primary"])
    d.text((bx0, y0 + 104), "已完成 12/12 步", font=font(38),
           fill=c["muted"])
    d.text((bx0, y0 + 210), "完成", font=font(40, True),
           fill=c["primary"])
    d.text((bx0, y0 + 280), "开店准备完成", font=font(72, True),
           fill=c["text"])
    body = "下面是当前状态。以后在首页点「新手开店向导」可以随时再走一遍。"
    ty = y0 + 410
    for ln in wrap(d, body, font(48), bx1 - bx0):
        d.text((bx0, ty), ln, font=font(48), fill=c["muted"]); ty += 72
    rows = ["网站：发卡商城模板", "运行：正在运行",
            "网址：https://example.run.pinggy-free.link",
            "后台：已填账号，可自动登录",
            "收款：收款码已上传，自动确认已开",
            "备份：已有自动备份"]
    ty += 30
    for r in rows:
        for ln in wrap(d, r, font(44), bx1 - bx0):
            d.text((bx0, ty), ln, font=font(44), fill=c["text"])
            ty += 66
        ty += 14
    y = big_btn(d, c, bx0, bx1, ty + 40, "完成，回到首页", filled=True)
    y = big_btn(d, c, bx0, bx1, y + 36, "再走一遍", filled=False)
    nav_row(d, c, bx0, bx1, y + 44, ["上一步", "先退出"])
    img.save(path); print(path)

if __name__ == "__main__":
    os.makedirs(OUT, exist_ok=True)
    intro(LIGHT, os.path.join(OUT, "ui-v266-guide-intro-light.png"))
    question(LIGHT, os.path.join(OUT, "ui-v266-guide-q1-light.png"),
             "第 1 步 · 网站源码", "你有源码吗？",
             "有就上传源码 zip，APP 自动配好。没有就用内置的发卡商城模板，一键装好。",
             "有，上传源码 zip", "没有，用现成模板", 0)
    question(DARK, os.path.join(OUT, "ui-v266-guide-q1-dark.png"),
             "第 1 步 · 网站源码", "你有源码吗？",
             "有就上传源码 zip，APP 自动配好。没有就用内置的发卡商城模板，一键装好。",
             "有，上传源码 zip", "没有，用现成模板", 0)
    question(LIGHT, os.path.join(OUT, "ui-v266-guide-pay-light.png"),
             "第 11 步 · 收款", "你有收款码吗？",
             "有支付商户就去后台支付设置里配。没有就上传微信 / 支付宝个人收款码，自动同步到商城，客人扫码付款后自动发卡。",
             "上传个人收款码", "有商户，去后台配", 10,
             nav=("上一步", "跳过这步", "先退出"))
    done(DARK, os.path.join(OUT, "ui-v266-guide-done-dark.png"))
