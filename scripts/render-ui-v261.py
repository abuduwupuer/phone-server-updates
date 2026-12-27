#!/usr/bin/env python3
"""v2.6.1 design renders: APP 收款系统 dialog + customer scan-pay page.
Design renders, not screenshots."""
import os, random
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

def fake_qr(d, x, y, size, seed=7):
    rnd = random.Random(seed)
    n = 25; cell = size / n
    d.rounded_rectangle([x-14, y-14, x+size+14, y+size+14], radius=24,
                        fill=(255,255,255), outline=(220,220,220), width=3)
    for i in range(n):
        for j in range(n):
            if rnd.random() < 0.44:
                d.rectangle([x+i*cell, y+j*cell, x+(i+1)*cell, y+(j+1)*cell],
                            fill=(20,20,20))
    for cx, cy in [(0,0),(n-7,0),(0,n-7)]:
        d.rectangle([x+cx*cell, y+cy*cell, x+(cx+7)*cell, y+(cy+7)*cell], fill=(20,20,20))
        d.rectangle([x+(cx+1)*cell, y+(cy+1)*cell, x+(cx+6)*cell, y+(cy+6)*cell], fill=(255,255,255))
        d.rectangle([x+(cx+2)*cell, y+(cy+2)*cell, x+(cx+5)*cell, y+(cy+5)*cell], fill=(20,20,20))

def render_pay_system():
    bg, card, text, muted = (245,245,244),(255,255,255),(26,26,26),(95,99,104)
    accent, stroke = (51,92,125),(225,225,224)
    img = Image.new("RGB",(W,H),bg); d = ImageDraw.Draw(img)
    d.text((16*S,18*S),"15:56",font=font(14*S),fill=text,anchor="lm")
    d.text((W-16*S,18*S),"5G  38%",font=font(13*S),fill=text,anchor="rm")
    # dialog card
    x0,y0,x1 = 36,120,W-36
    d.rounded_rectangle([x0,y0,x1,H-60],radius=36,fill=card,outline=stroke,width=3)
    x = x0+54; maxw = x1-x0-108; y = y0+70
    d.text((x,y),"收款系统（上传收款码·自动确认）",font=font(17*S,True),fill=text,anchor="lm"); y+=90
    for line in wrap(d,"在这里上传你的微信/支付宝收款码，顾客下单或充值时就会出现这个二维码，付款到账后自动确认、自动发卡/加余额。",font(13*S),maxw):
        d.text((x,y),line,font=font(13*S),fill=muted,anchor="lm"); y+=58
    y+=30
    d.text((x,y),"① 上传收款码",font=font(15*S,True),fill=text,anchor="lm"); y+=80
    # two QR slots
    slot_w = (maxw-36)//2
    for i,(label,color) in enumerate([("微信收款码",(22,163,74)),("支付宝收款码",(2,119,255))]):
        sx = x + i*(slot_w+36)
        d.rounded_rectangle([sx,y,sx+slot_w,y+slot_w],radius=24,fill=(250,250,249),outline=stroke,width=3)
        fake_qr(d, sx+slot_w//2-130, y+30, 260, seed=7+i*13)
        d.text((sx+slot_w//2,y+slot_w-120),label,font=font(14*S,True),fill=color,anchor="mm")
        d.text((sx+slot_w//2,y+slot_w-60),"更换 · 删除",font=font(12*S),fill=muted,anchor="mm")
    y += slot_w+50
    d.rounded_rectangle([x,y,x+maxw,y+110],radius=20,fill=(250,250,249),outline=stroke,width=3)
    d.text((x+36,y+55),"收款人姓名：张三",font=font(14*S),fill=text,anchor="lm")
    d.rounded_rectangle([x1-54-220,y+18,x1-54-36,y+92],radius=18,fill=accent)
    d.text((x1-54-128,y+55),"保存",font=font(14*S,True),fill=(255,255,255),anchor="mm")
    y+=150
    d.text((x,y),"✓ 已同步到「发卡商城」（微信、支付宝收款码）",font=font(13*S),fill=(22,163,74),anchor="lm"); y+=90
    d.text((x,y),"② 自动确认",font=font(15*S,True),fill=text,anchor="lm"); y+=80
    for line in ["状态：监听中，收到到账通知会自动确认订单",
                 "绑定网站：发卡商城",
                 "密钥已生成（填到商城后台一次即可）"]:
        d.text((x,y),line,font=font(13*S),fill=muted,anchor="lm"); y+=58
    y+=20
    for i,label in enumerate(["开通知使用权","测试回调","保活设置"]):
        bx = x + i*((maxw-48)//3+24)
        bw = (maxw-48)//3
        d.rounded_rectangle([bx,y,bx+bw,y+100],radius=20,fill=(250,250,249),outline=stroke,width=3)
        d.text((bx+bw//2,y+50),label,font=font(13*S),fill=text,anchor="mm")
    y+=160
    d.text((x,y),"③ 收款记录",font=font(15*S,True),fill=text,anchor="lm"); y+=80
    d.text((x,y),"今日收款：3 笔 · ¥59.97",font=font(14*S,True),fill=text,anchor="lm"); y+=64
    for line in ["[15:41:02] 微信到账 ¥19.99 → 已自动确认发卡",
                 "[14:58:37] 支付宝到账 ¥20.01 → 已自动确认发卡",
                 "[14:20:11] 微信到账 ¥19.97 → 已自动确认发卡"]:
        d.text((x,y),line,font=font(12*S),fill=muted,anchor="lm"); y+=54
    img.save(os.path.join(OUT,"ui-v261-pay-system.png"))

def render_scan_page():
    bg, card, text, muted = (245,245,244),(255,255,255),(26,26,26),(95,99,104)
    accent, red = (51,92,125),(185,28,28)
    img = Image.new("RGB",(W,H),bg); d = ImageDraw.Draw(img)
    d.text((16*S,18*S),"15:56",font=font(14*S),fill=text,anchor="lm")
    d.text((W-16*S,18*S),"5G  38%",font=font(13*S),fill=text,anchor="rm")
    x0,y0,x1 = 48,130,W-48
    d.rounded_rectangle([x0,y0,x1,H-80],radius=36,fill=card,outline=(225,225,224),width=3)
    cx = W//2; y = y0+110
    d.text((cx,y),"扫码付款",font=font(20*S,True),fill=text,anchor="mm"); y+=120
    d.text((cx,y),"¥19.99",font=font(34*S,True),fill=red,anchor="mm"); y+=110
    d.rounded_rectangle([cx-170,y-45,cx+170,y+45],radius=20,fill=(250,250,249),outline=(225,225,224),width=3)
    d.text((cx,y),"复制金额",font=font(13*S),fill=accent,anchor="mm"); y+=120
    # steps
    steps = "1 选微信/支付宝  2 扫码付这个金额  3 付完自动到账"
    d.text((cx,y),steps,font=font(12*S),fill=muted,anchor="mm"); y+=90
    # warn box
    d.rounded_rectangle([x0+54,y,x1-54,y+190],radius=24,fill=(254,242,242),outline=(254,202,202),width=3)
    for i,line in enumerate(["必须付 ¥19.99，多一分少一分都无法自动到账！",
                             "请在 09:32 内付款，超时金额失效。收款人：张三"]):
        d.text((cx,y+55+i*70),line,font=font(13*S, i==0),fill=red,anchor="mm")
    y+=260
    # tabs
    for i,(label,sel) in enumerate([("微信收款码",True),("支付宝收款码",False)]):
        bx = cx-330+i*350
        d.rounded_rectangle([bx,y,bx+310,y+100],radius=20,
                            fill=accent if sel else (250,250,249),
                            outline=accent if sel else (225,225,224),width=3)
        d.text((bx+155,y+50),label,font=font(14*S,True),
               fill=(255,255,255) if sel else text,anchor="mm")
    y+=170
    fake_qr(d, cx-330, y, 660, seed=7)
    y+=760
    d.text((cx,y),"长按保存二维码，或用另一台手机扫码",font=font(12*S),fill=muted,anchor="mm"); y+=80
    d.text((cx,y),"付款后本页会自动跳转查看卡密",font=font(12*S),fill=muted,anchor="mm")
    img.save(os.path.join(OUT,"ui-v261-scan-pay.png"))

if __name__ == "__main__":
    render_pay_system(); render_scan_page(); print("done")
