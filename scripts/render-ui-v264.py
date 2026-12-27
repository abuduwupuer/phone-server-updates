#!/usr/bin/env python3
"""v2.6.4 design renders: stable-run checklist card + notifications.
Design renders, not screenshots."""
import os
from PIL import Image, ImageDraw, ImageFont

OUT = os.path.join(os.path.dirname(__file__), "..", "build", "outputs")
W, H, S = 1080, 2400, 3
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

ITEMS = [
    (False, "允许后台一直运行（关电池优化）",
     "不开的话，息屏后系统可能把网站关掉，别人就打不开了。"),
    (True, "允许发通知", ""),
    (False, "打开通知使用权（收款自动确认）",
     "不开的话，顾客付了钱也自动确认不了，要你手动点。"),
    (False, "打开自启动和后台弹出",
     "不开的话，手机重启后网站不会自己起来。"),
    (True, "保持唤醒，Wi-Fi 不休眠", ""),
    (True, "允许后台使用流量", ""),
]

def render_checklist(dark):
    if dark:
        bg, card, text, muted = (18,18,18),(30,30,30),(240,240,240),(160,163,168)
        stroke = (52,52,52)
    else:
        bg, card, text, muted = (245,245,244),(255,255,255),(26,26,26),(95,99,104)
        stroke = (225,225,224)
    accent = (51,92,125)
    img = Image.new("RGB",(W,H),bg); d = ImageDraw.Draw(img)
    d.text((16*S,18*S),"16:52",font=font(14*S),fill=text,anchor="lm")
    d.text((W-16*S,18*S),"5G  44%",font=font(13*S),fill=text,anchor="rm")
    d.text((48,150),"手机服务器",font=font(20*S,True),fill=text,anchor="lm")
    d.text((W-48,150),"高级功能",font=font(13*S),fill=accent,anchor="rm")
    x0,y0,x1 = 36,230,W-36
    d.rounded_rectangle([x0,y0,x1,H-240],radius=36,fill=card,outline=stroke,width=3)
    x = x0+54; maxw = x1-x0-108; y = y0+70
    d.text((x,y),"稳定运行检查",font=font(15*S,True),fill=text,anchor="lm"); y+=84
    d.text((x,y),"让服务器稳定运行，还差 3 项",font=font(16*S,True),fill=text,anchor="lm"); y+=72
    for line in wrap(d,"心跳：网站运行中，别人打开延迟约 420 毫秒；收款监听未开启。",font(12*S),maxw):
        d.text((x,y),line,font=font(12*S),fill=muted,anchor="lm"); y+=54
    y+=22
    for ok,title,why in ITEMS:
        mark = "✓ " if ok else "× "
        d.text((x,y),mark+title+("（已开好）" if ok else ""),
               font=font(14*S,not ok),fill=muted if ok else text,anchor="lm")
        y+=64
        if not ok:
            for line in wrap(d,why,font(12*S),maxw):
                d.text((x+30,y),line,font=font(12*S),fill=muted,anchor="lm"); y+=54
            y+=10
            d.rounded_rectangle([x,y-34,x+300,y+34],radius=18,outline=accent,width=3)
            d.text((x+150,y),"去设置",font=font(13*S),fill=accent,anchor="mm")
            if "自启动" in title:
                d.rounded_rectangle([x+330,y-34,x+630,y+34],radius=18,outline=stroke,width=3)
                d.text((x+480,y),"我开好了",font=font(13*S),fill=text,anchor="mm")
            y+=96
    d.rounded_rectangle([x,y-34,x+360,y+34],radius=18,outline=stroke,width=3)
    d.text((x+180,y),"展开 / 收起",font=font(13*S),fill=text,anchor="mm")
    # bottom nav
    d.rectangle([0,H-170,W,H],fill=card)
    d.line([0,H-170,W,H-170],fill=stroke,width=3)
    for i,label in enumerate(["首页","我的网站","帮助"]):
        cx = W*(i*2+1)//6
        d.text((cx,H-85),label,font=font(13*S,i==0),
               fill=accent if i==0 else muted,anchor="mm")
    name = "ui-v264-checklist-%s.png" % ("dark" if dark else "light")
    img.save(os.path.join(OUT,name)); print(name)

def render_notify():
    bg, card, text, muted = (90,95,105),(245,245,245),(26,26,26),(95,99,104)
    img = Image.new("RGB",(W,H),bg); d = ImageDraw.Draw(img)
    d.text((48,180),"16:52",font=font(30*S,True),fill=(255,255,255),anchor="lm")
    d.text((48,320),"通知中心",font=font(20*S,True),fill=(255,255,255),anchor="lm")
    # aurora icon tile
    def icon(x,y,size):
        for i in range(size):
            t=i/size
            r=int(40+60*t); g=int(30+140*t); b=int(120+100*(1-t))
            d.line([x,y+i,x+size,y+i],fill=(r,g,b))
        # three slabs
        for k in range(3):
            sy=y+size//5+k*size//4
            d.rounded_rectangle([x+size//6,sy,x+size*5//6,sy+size//7],
                                radius=size//14,fill=(255,255,255))
    cards = [
        ("手机服务器运行中",
         "发卡商城 · 别人打开的网址已生成\n延迟约 420 毫秒 · 已运行 2 小时 15 分\n今日访问 36 次 · 今日收款 3 笔 ¥29.70\n收款监听正常 · 网站健康",
         ["复制网址","打开网站","停止"]),
        ("收款到账 ¥9.90",
         "微信收款已自动确认，已自动发卡，顾客能看到卡密了。", []),
        ("网址已自动换新",
         "原来的网址到期了，已换成新的，记得重新发给别人。", []),
    ]
    y=430
    for title,body,actions in cards:
        lines=[]
        for para in body.split("\n"):
            lines += wrap(d,para,font(12*S),W-36-240-60)
        h=150+len(lines)*58+(90 if actions else 30)
        d.rounded_rectangle([36,y,W-36,y+h],radius=36,fill=card)
        icon(84,y+42,120)
        d.text((240,y+78),title,font=font(15*S,True),fill=text,anchor="lm")
        d.text((W-84,y+78),"现在",font=font(12*S),fill=muted,anchor="rm")
        ly=y+150
        for line in lines:
            d.text((240,ly),line,font=font(12*S),fill=muted,anchor="lm"); ly+=58
        if actions:
            ax=240
            for a in actions:
                w=int(d.textlength(a,font=font(13*S)))+72
                d.rounded_rectangle([ax,ly-6,ax+w,ly+62],radius=18,
                                    outline=(200,200,200),width=3)
                d.text((ax+w//2,ly+28),a,font=font(13*S),
                       fill=(51,92,125),anchor="mm")
                ax+=w+30
        y+=h+36
    img.save(os.path.join(OUT,"ui-v264-notify.png")); print("ui-v264-notify.png")

if __name__ == "__main__":
    os.makedirs(OUT, exist_ok=True)
    render_checklist(False); render_checklist(True); render_notify()
