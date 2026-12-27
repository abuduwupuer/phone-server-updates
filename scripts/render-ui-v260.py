#!/usr/bin/env python3
"""v2.6.0 design render: easy home backup card + backup dialog.

Mirrors MainActivity showBackupDialog: restrained v2.5 palette, one
steady blue, neutral text, stacked plain-language buttons, latest
auto-backup line and anti-loss note. Design render, not a screenshot.
"""
import os
from PIL import Image, ImageDraw, ImageFont

OUT = os.path.join(os.path.dirname(__file__), "..", "build", "outputs")
W, H = 1080, 2880
S = 3
FONT_CANDIDATES = [
    "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
]


def font(size, bold=False):
    for p in FONT_CANDIDATES:
        if os.path.exists(p):
            return ImageFont.truetype(p, size, index=1 if bold else 0)
    return ImageFont.load_default()


def wrap(d, text, fnt, max_w):
    lines = []
    for para in text.split("\n"):
        line = ""
        for ch in para:
            if d.textlength(line + ch, font=fnt) > max_w and line:
                lines.append(line)
                line = ch
            else:
                line += ch
        lines.append(line)
    return lines


def render(dark):
    if dark:
        bg, card, text, muted = (18, 18, 18), (28, 28, 30), (242, 242, 242), (168, 168, 173)
        stroke, btn_bg = (58, 58, 60), (38, 38, 41)
    else:
        bg, card, text, muted = (245, 245, 244), (255, 255, 255), (26, 26, 26), (95, 99, 104)
        stroke, btn_bg = (225, 225, 224), (250, 250, 249)
    accent = (51, 92, 125)
    img = Image.new("RGB", (W, H), bg)
    d = ImageDraw.Draw(img)

    # status bar + header
    d.text((16 * S, 18 * S), "15:39", font=font(14 * S), fill=text, anchor="lm")
    d.text((W - 16 * S, 18 * S), "5G  38%", font=font(13 * S), fill=text, anchor="rm")
    d.rounded_rectangle([16 * S, 44 * S, 56 * S, 84 * S], radius=10 * S, fill=accent)
    d.text((36 * S, 64 * S), "服", font=font(18 * S, bold=True),
           fill=(255, 255, 255), anchor="mm")
    d.text((68 * S, 58 * S), "手机服务器", font=font(20 * S, bold=True),
           fill=text, anchor="lm")
    d.text((68 * S, 80 * S), "v2.6.0 · 三步把网站发给别人打开",
           font=font(12 * S), fill=muted, anchor="lm")

    # home admin/data card (behind dialog, top part visible)
    y = 104 * S
    d.rounded_rectangle([16 * S, y, W - 16 * S, y + 150 * S], radius=14 * S,
                        fill=card, outline=stroke, width=2)
    d.text((32 * S, y + 26 * S), "网站后台和数据", font=font(16 * S, bold=True),
           fill=text, anchor="lm")
    d.text((32 * S, y + 56 * S), "发卡商城的数据文件 · 356 KB · 37 张表",
           font=font(14 * S), fill=muted, anchor="lm")
    bx = 32 * S
    for label in ["进入网站后台", "看数据库", "后台设置"]:
        bw = int(d.textlength(label, font=font(14 * S))) + 28 * S
        d.rounded_rectangle([bx, y + 78 * S, bx + bw, y + 118 * S],
                            radius=10 * S, fill=btn_bg, outline=stroke, width=2)
        d.text((bx + bw // 2, y + 98 * S), label, font=font(14 * S),
               fill=text, anchor="mm")
        bx += bw + 10 * S
    d.rounded_rectangle([32 * S, y + 122 * S, W - 32 * S, y + 146 * S],
                        radius=10 * S, fill=btn_bg, outline=stroke, width=2)
    d.text((W // 2, y + 134 * S), "备份 / 恢复", font=font(14 * S),
           fill=text, anchor="mm")

    # dim + dialog
    overlay = Image.new("RGBA", (W, H), (0, 0, 0, 110))
    img.paste(Image.alpha_composite(img.convert("RGBA"), overlay).convert("RGB"), (0, 0))
    d = ImageDraw.Draw(img)
    dx0, dx1 = 24 * S, W - 24 * S
    dy = 268 * S
    d.rounded_rectangle([dx0, dy, dx1, H - 60 * S], radius=16 * S, fill=card)
    d.text((dx0 + 20 * S, dy + 30 * S), "「发卡商城」备份 / 恢复",
           font=font(17 * S, bold=True), fill=text, anchor="lm")
    yy = dy + 58 * S
    intro = ("整站备份包含网站文件、上传的图片和收款码、用户/订单/商品"
             "等全部数据和站点设置。\n最近自动备份：2026年12月25日 15:39"
             "（APP 内保留最近 5 份）。\n覆盖安装新版本不会丢数据；"
             "卸载 APP 或清除全部数据会丢，所以重要数据请导出一份"
             "存到手机「下载」或发给自己。")
    for line in wrap(d, intro, font(13.5 * S), dx1 - dx0 - 40 * S):
        d.text((dx0 + 20 * S, yy), line, font=font(13.5 * S), fill=muted,
               anchor="lm")
        yy += 17 * S
    yy += 6 * S
    buttons = [
        "导出整站备份（存到手机「下载」）",
        "发给自己留一份（微信 / 文件）",
        "导入备份恢复到这个网站",
        "导入备份恢复成一个新网站",
        "立即留一份自动备份",
        "单独导出 / 导入数据库",
    ]
    for label in buttons:
        d.rounded_rectangle([dx0 + 20 * S, yy, dx1 - 20 * S, yy + 36 * S],
                            radius=10 * S, fill=btn_bg, outline=stroke, width=2)
        d.text((dx0 + 36 * S, yy + 18 * S), label, font=font(14.5 * S),
               fill=text, anchor="lm")
        yy += 43 * S
    yy += 6 * S
    d.text((dx0 + 20 * S, yy), "自动备份（点一份恢复）",
           font=font(14 * S, bold=True), fill=text, anchor="lm")
    yy += 24 * S
    for label in ["恢复 · 12月25日 15:39 · 412 KB",
                  "恢复 · 12月24日 21:10 · 398 KB"]:
        d.rounded_rectangle([dx0 + 20 * S, yy, dx1 - 20 * S, yy + 36 * S],
                            radius=10 * S, fill=btn_bg, outline=stroke, width=2)
        d.text((dx0 + 36 * S, yy + 18 * S), label, font=font(13.5 * S),
               fill=text, anchor="lm")
        yy += 43 * S
    note = "备份里没有 APP 加密保存的密码和密钥，恢复后要重新填一次。备份文件里有全部数据，请像保管密码一样保管。"
    for line in wrap(d, note, font(12 * S), dx1 - dx0 - 40 * S):
        d.text((dx0 + 20 * S, yy + 8 * S), line, font=font(12 * S),
               fill=muted, anchor="lm")
        yy += 18 * S
    d.text((dx1 - 20 * S, H - 92 * S), "关闭", font=font(15 * S, bold=True),
           fill=accent, anchor="rm")
    return img


os.makedirs(OUT, exist_ok=True)
for dark, name in [(False, "ui-v260-backup-light.png"),
                   (True, "ui-v260-backup-dark.png")]:
    path = os.path.join(OUT, name)
    render(dark).save(path)
    print(path)
