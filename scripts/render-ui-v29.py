#!/usr/bin/env python3
"""v2.9 design renders: local account login/register, light+dark.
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

LIGHT = dict(bg=(245,245,244), card=(255,255,255), stroke=(220,220,218),
             text=(30,30,30), muted=(110,110,108), primary=(51,92,125),
             input=(255,255,255))
DARK = dict(bg=(18,18,18), card=(32,32,32), stroke=(58,58,58),
            text=(238,238,238), muted=(160,160,160), primary=(92,140,180),
            input=(28,28,28))

def wrap(d, text, f, maxw):
    lines, line = [], ""
    for ch in text:
        if d.textlength(line + ch, font=f) > maxw and line:
            lines.append(line); line = ch
        else:
            line += ch
    if line: lines.append(line)
    return lines

def field(d, c, y, hint):
    d.rounded_rectangle([72, y, W-72, y+118], 28, fill=c["input"],
                        outline=c["stroke"], width=2)
    d.text((108, y+36), hint, font=font(42), fill=c["muted"])
    return y + 150

def page(c, mode):
    img = Image.new("RGB", (W, H), c["bg"]); d = ImageDraw.Draw(img)
    d.text((48, 40), "9:41", font=font(40), fill=c["muted"])
    d.text((W-220, 40), "5G  80%", font=font(40), fill=c["muted"])
    # aurora logo tile centered
    x0, y0, s = W//2-96, 200, 192
    for i in range(s):
        t = i / s
        col = (int(91 + (15-91)*t), int(75 + (181-75)*t),
               int(214 + (201-214)*t))
        d.line([(x0+i, y0), (x0+i, y0+s)], fill=col)
    d.rounded_rectangle([x0, y0, x0+s, y0+s], 44, outline=c["bg"], width=3)
    for i, yy in enumerate([y0+52, y0+92, y0+132]):
        d.rounded_rectangle([x0+38, yy, x0+s-38, yy+26], 10,
                            fill=(255,255,255))
    t = "手机服务器"
    d.text(((W-d.textlength(t, font=font(58, True)))/2, 440), t,
           font=font(58, True), fill=c["text"])
    sub = "登录后继续用你的网站" if mode == "login" else "先注册一个本机账号"
    d.text(((W-d.textlength(sub, font=font(40)))/2, 530), sub,
           font=font(40), fill=c["muted"])
    y = 630
    if mode == "register":
        note = "你原来的网站和数据都还在。先注册一个本机账号，以后打开 APP 先登录，网站照常运行。"
        lines = wrap(d, note, font(40), W-216)
        h = 56 + len(lines)*58
        d.rounded_rectangle([72, y, W-72, y+h], 32, fill=c["card"],
                            outline=c["stroke"], width=2)
        yy = y + 28
        for ln in lines:
            d.text((108, yy), ln, font=font(40), fill=c["text"]); yy += 58
        y += h + 40
        for hint in ["昵称（显示的名字）", "账号（字母、数字，3 到 24 个）",
                     "密码（至少 6 位）", "再填一次密码",
                     "手机号或邮箱（可不填，只存本机）"]:
            y = field(d, c, y, hint)
        d.text((72, y+4), "找回问题（忘记密码时靠它）", font=font(40),
               fill=c["muted"]); y += 66
        y = field(d, c, y, "你小时候住的城市叫什么？")
        y = field(d, c, y, "找回问题的答案（记牢）")
        btn = "注册并进入"
    else:
        y = field(d, c, y, "xiaobu")
        y = field(d, c, y, "密码")
        btn = "登录"
    d.rounded_rectangle([72, y+16, W-72, y+172], 36, fill=c["primary"])
    d.text(((W-d.textlength(btn, font=font(46, True)))/2, y+66), btn,
           font=font(46, True), fill=(255,255,255))
    y += 220
    if mode == "login":
        d.rounded_rectangle([72, y, 360, y+104], 28, fill=c["card"],
                            outline=c["stroke"], width=2)
        d.text((140, y+30), "忘记密码", font=font(42), fill=c["text"])
        y += 150
    note = ("这是单机账号：只存在这台手机里，不用服务器，也不用联网。"
            "换手机不会自动跟过去，密码忘了只能靠找回问题，所以答案要记牢。")
    for ln in wrap(d, note, font(38), W-144):
        d.text((72, y), ln, font=font(38), fill=c["muted"]); y += 56
    return img

os.makedirs(OUT, exist_ok=True)
for mode in ("login", "register"):
    for name, c in (("light", LIGHT), ("dark", DARK)):
        path = os.path.join(OUT, f"ui-v29-{mode}-{name}.png")
        page(c, mode).save(path)
        print(path)
