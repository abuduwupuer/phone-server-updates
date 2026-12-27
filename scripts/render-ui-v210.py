#!/usr/bin/env python3
"""v2.10 design renders: payment setup checklist (missing vs all
green) + workbench quick grid, light+dark. Design renders, not
screenshots; copy mirrors PaySetupCore."""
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


LIGHT = dict(bg=(245, 245, 244), card=(255, 255, 255),
             stroke=(220, 220, 218), text=(30, 30, 30),
             muted=(110, 110, 108), chip=(238, 238, 236),
             sel=(51, 92, 125), ok=(46, 125, 50), bad=(176, 60, 48))
DARK = dict(bg=(18, 18, 18), card=(32, 32, 32), stroke=(58, 58, 58),
            text=(238, 238, 238), muted=(160, 160, 160),
            chip=(42, 42, 42), sel=(51, 92, 125),
            ok=(102, 187, 106), bad=(229, 115, 115))


def wrap(d, text, f, width):
    lines, cur = [], ""
    for ch in text:
        if d.textlength(cur + ch, font=f) > width and cur:
            lines.append(cur)
            cur = ch
        else:
            cur += ch
    if cur:
        lines.append(cur)
    return lines


def header(d, c, title, sub):
    d.text((24, 18), "9:41", font=font(20), fill=c["muted"])
    d.text((W - 110, 18), "5G  80%", font=font(20), fill=c["muted"])
    d.text((24, 64), title, font=font(30, True), fill=c["text"])
    d.text((24, 108), sub, font=font(19), fill=c["muted"])


def bottom_nav(d, c, sel=0):
    d.rectangle([0, H - 92, W, H], fill=c["card"])
    d.line([0, H - 92, W, H - 92], fill=c["stroke"])
    for i, t in enumerate(["首页", "网站", "工具", "我的"]):
        x = 24 + i * (W - 48) / 4
        col = c["sel"] if i == sel else c["muted"]
        tw = d.textlength(t, font=font(21, i == sel))
        d.text((x + ((W - 48) / 4 - tw) / 2, H - 58),
               t, font=font(21, i == sel), fill=col)


def chip(d, c, x, y, w, label):
    d.rounded_rectangle([x, y, x + w, y + 44], 12, fill=c["chip"])
    tw = d.textlength(label, font=font(19))
    d.text((x + (w - tw) / 2, y + 9), label, font=font(19),
           fill=c["text"])


ITEMS_MISSING = [
    (True, "上传微信收款码（已开好）", None),
    (False, "上传支付宝收款码", ["去上传", "我不用这个"]),
    (False, "允许读取到账通知（通知使用权）", ["去开启"]),
    (True, "打开收款监听开关（已开好）", None),
    (True, "绑定你的商城网站（已开好）", None),
    (False, "密钥填到商城后台并测试通过", ["测试回调"]),
    (False, "微信里打开收款到账通知",
     ["打开微信", "看步骤", "我开好了"]),
    (False, "支付宝里打开收款到账通知",
     ["打开支付宝", "看步骤", "我开好了"]),
]
ITEMS_GREEN = [
    (True, t, None) for t in [
        "上传微信收款码（已开好）", "上传支付宝收款码（已开好）",
        "允许读取到账通知（通知使用权）（已开好）",
        "打开收款监听开关（已开好）", "绑定你的商城网站（已开好）",
        "密钥填到商城后台并测试通过（已开好）",
        "微信里打开收款到账通知（已开好）",
        "支付宝里打开收款到账通知（已开好）",
        "允许这个 APP 发通知（已开好）",
        "允许后台一直运行（关电池优化）（已开好）",
        "允许自启动和后台弹出（已开好）",
        "网站正在运行（已开好）",
        "别人能打开的网址已生成（已开好）"]]


def pay_page(c, title, items, note):
    img = Image.new("RGB", (W, H), c["bg"])
    d = ImageDraw.Draw(img)
    header(d, c, "收款系统", "上传收款码 · 自动确认")
    y = 156
    d.rounded_rectangle([24, y, W - 24, H - 116], 18, fill=c["card"],
                        outline=c["stroke"], width=1)
    y += 22
    d.text((48, y), "收款开通检查", font=font(24, True), fill=c["text"])
    y += 42
    for ln in wrap(d, title, font(21, True), W - 96):
        d.text((48, y), ln, font=font(21, True), fill=c["text"])
        y += 32
    for ln in wrap(d, note, font(18), W - 96):
        d.text((48, y), ln, font=font(18), fill=c["muted"])
        y += 27
    y += 6
    for ok, label, btns in items:
        mark = "✓ " if ok else "× "
        col = c["muted"] if ok else c["text"]
        for i, ln in enumerate(wrap(d, mark + label, font(19), W - 96)):
            d.text((48, y), ln, font=font(19), fill=col)
            y += 28
        if btns:
            bw = (W - 96 - (len(btns) - 1) * 10) / len(btns)
            for i, b in enumerate(btns):
                chip(d, c, 48 + i * (bw + 10), y + 2, bw, b)
            y += 56
        if y > H - 190:
            d.text((48, y), "…往下还有几项，逐项开好",
                   font=font(18), fill=c["muted"])
            break
    bottom_nav(d, c, 2)
    return img


def workbench(c):
    img = Image.new("RGB", (W, H), c["bg"])
    d = ImageDraw.Draw(img)
    header(d, c, "手机服务器", "把这台手机变成网站服务器")
    y = 156
    d.rounded_rectangle([24, y, W - 24, y + 150], 18, fill=c["card"],
                        outline=c["stroke"], width=1)
    d.text((48, y + 20), "发卡商城 运行中", font=font(24, True),
           fill=c["text"])
    for i, ln in enumerate(wrap(
            d, "收款还没开通完，还差 8 项，先做：上传支付宝收款码。"
               "点「收款系统」逐项开好。", font(19), W - 96)):
        d.text((48, y + 62 + i * 28), ln, font=font(19),
               fill=c["muted"])
    y += 174
    d.text((24, y), "快捷按钮（点哪个直接开哪个）",
           font=font(22, True), fill=c["text"])
    y += 44
    labels = ["启动网站", "上传源码", "进入后台", "复制网址",
              "收款系统", "备份恢复", "开店向导", "检查更新"]
    cw = (W - 48 - 30) / 4
    for i, t in enumerate(labels):
        x = 24 + (i % 4) * (cw + 10)
        yy = y + (i // 4) * 104
        d.rounded_rectangle([x, yy, x + cw, yy + 92], 16,
                            fill=c["card"], outline=c["stroke"],
                            width=1)
        tw = d.textlength(t, font=font(20))
        d.text((x + (cw - tw) / 2, yy + 32), t, font=font(20),
               fill=c["text"])
    y += 232
    notes = ["收款系统 → 直接弹收款窗（开通检查在最上面）",
             "检查更新 → 直接开始检查，有新版弹下载",
             "备份恢复 → 直接弹备份窗",
             "复制网址 → 直接复制，并说明别人能不能打开"]
    for n in notes:
        for ln in wrap(d, "· " + n, font(19), W - 48):
            d.text((24, y), ln, font=font(19), fill=c["muted"])
            y += 29
        y += 4
    bottom_nav(d, c, 0)
    return img


def main():
    os.makedirs(OUT, exist_ok=True)
    jobs = [
        ("v210-pay-missing-light.png", pay_page(
            LIGHT, "收款开通检查，还差 8 项（已完成 5/13 项）",
            ITEMS_MISSING,
            "只上传收款码还不能自动确认，下面每一项都要开好。")),
        ("v210-pay-missing-dark.png", pay_page(
            DARK, "收款开通检查，还差 8 项（已完成 5/13 项）",
            ITEMS_MISSING,
            "只上传收款码还不能自动确认，下面每一项都要开好。")),
        ("v210-pay-green-light.png", pay_page(
            LIGHT, "收款已开通，可自动确认（已完成 13/13 项）",
            ITEMS_GREEN,
            "再自己测一笔 0.01 元，自动发卡才算真的通。")),
        ("v210-pay-green-dark.png", pay_page(
            DARK, "收款已开通，可自动确认（已完成 13/13 项）",
            ITEMS_GREEN,
            "再自己测一笔 0.01 元，自动发卡才算真的通。")),
        ("v210-workbench-light.png", workbench(LIGHT)),
        ("v210-workbench-dark.png", workbench(DARK)),
    ]
    for name, img in jobs:
        img.save(os.path.join(OUT, name))
        print(name)


if __name__ == "__main__":
    main()
