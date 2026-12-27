#!/usr/bin/env python3
"""v2.6.5 design renders: update dialog + home update card.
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
             btn_text=(255,255,255), dim=(0,0,0))
DARK = dict(bg=(18,18,18), card=(32,32,32), stroke=(58,58,58),
            text=(238,238,238), muted=(160,160,160), primary=(92,140,180),
            btn_text=(255,255,255), dim=(0,0,0))

def dialog_image(c, path):
    img = Image.new("RGB", (W,H), c["bg"]); d = ImageDraw.Draw(img, "RGBA")
    # home behind, dimmed
    d.rectangle([0,0,W,H], fill=c["dim"]+(120,))
    x0,y0,x1 = 90, 520, W-90
    title_f, body_f, btn_f = font(56,True), font(44), font(46,True)
    body = ("当前 v2.6.5，新版本 v2.6.6，大小约 129 MB。\n\n"
            "这次更新：\n修了几个小问题，外网更快了。\n\n"
            "下载前会先自动备份你的网站，更新后网站、商品、订单都在，"
            "不用重新上传。下载完手机会弹出安装确认，点「安装」就行，"
            "这是安卓的规定，最后一下要你自己点。")
    lines = wrap(d, body, body_f, x1-x0-110)
    bh = len(lines)*64 + 40
    y1 = y0 + 130 + bh + 150
    rr(d,[x0,y0,x1,y1],42,fill=c["card"])
    d.text((x0+55,y0+48),"有新版本 v2.6.6",font=title_f,fill=c["text"])
    ty=y0+150
    for ln in lines:
        d.text((x0+55,ty),ln,font=body_f,fill=c["muted"]); ty+=64
    by=y1-130
    w1=d.textlength("下载并安装",font=btn_f); w2=d.textlength("以后再说",font=btn_f)
    d.text((x1-55-w1,by),"下载并安装",font=btn_f,fill=c["primary"])
    d.text((x1-55-w1-50-w2,by),"以后再说",font=btn_f,fill=c["primary"])
    img.save(path); print(path)

def card_image(c, path):
    img = Image.new("RGB", (W,H), c["bg"]); d = ImageDraw.Draw(img)
    d.text((56,90),"手机服务器",font=font(60,True),fill=c["text"])
    rr(d,[470,84,640,150],33,fill=c["card"],outline=c["stroke"],width=2)
    d.text((505,98),"v2.6.5",font=font(40),fill=c["primary"])
    x0,x1,y0=48,W-48,300
    rr(d,[x0,y0,x1,y0+560],42,fill=c["card"],outline=c["stroke"],width=2)
    d.text((x0+48,y0+44),"软件更新",font=font(50,True),fill=c["text"])
    body=("当前版本 v2.6.5。已填好更新地址，APP 每天自己检查，"
          "有新版本会通知你，点开就能下载安装。")
    ty=y0+140
    for ln in wrap(d,body,font(44),x1-x0-96):
        d.text((x0+48,ty),ln,font=font(44),fill=c["muted"]); ty+=64
    by=y0+400
    rr(d,[x0+48,by,x0+470,by+104],26,fill=c["primary"])
    d.text((x0+150,by+26),"检查更新",font=font(46,True),fill=c["btn_text"])
    rr(d,[x0+510,by,x0+880,by+104],26,fill=c["card"],outline=c["stroke"],width=2)
    d.text((x0+610,by+26),"更新设置",font=font(46,True),fill=c["text"])
    # progress card below
    y2=y0+640
    rr(d,[x0,y2,x1,y2+380],42,fill=c["card"],outline=c["stroke"],width=2)
    d.text((x0+48,y2+44),"更新到 v2.6.6",font=font(50,True),fill=c["text"])
    d.text((x0+48,y2+140),"正在下载新版本 42%（54 MB / 129 MB）",
           font=font(42),fill=c["muted"])
    rr(d,[x0+48,y2+240,x1-48,y2+268],14,fill=c["stroke"])
    rr(d,[x0+48,y2+240,x0+48+int((x1-x0-96)*0.42),y2+268],14,fill=c["primary"])
    img.save(path); print(path)

os.makedirs(OUT, exist_ok=True)
dialog_image(LIGHT, os.path.join(OUT,"ui-v265-update-dialog-light.png"))
card_image(DARK, os.path.join(OUT,"ui-v265-update-card-dark.png"))
