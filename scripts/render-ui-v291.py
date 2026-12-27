#!/usr/bin/env python3
"""v2.9.1 design renders: four bottom pages with small-tab rows,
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

LIGHT = dict(bg=(245, 245, 244), card=(255, 255, 255), stroke=(220, 220, 218),
             text=(30, 30, 30), muted=(110, 110, 108), chip=(238, 238, 236),
             sel=(51, 92, 125))
DARK = dict(bg=(18, 18, 18), card=(32, 32, 32), stroke=(58, 58, 58),
            text=(238, 238, 238), muted=(160, 160, 160), chip=(42, 42, 42),
            sel=(51, 92, 125))

PAGES = [
    ("首页", ["工作台", "网址", "向导"],
     [("网站正在运行", "自动发卡商城 · 别人能打开"),
      ("服务器工作台", "运行 2 小时 · 访问 128 次"),
      ("快捷操作", "上传 / 后台 / 复制网址 / 收款"),
      ("第 3 步：复制网址发给别人", "")]),
    ("网站", ["我的网站", "数据库", "域名", "备份"],
     [("我的网站", "自动发卡商城（当前）"),
      ("这个网站的设置", "名称 / 首页文件 / 访问密码"),
      ("PHP 设置", "版本 / 伪静态 / 定时任务")]),
    ("工具", ["收款", "运行环境", "文件", "记录"],
     [("收款系统", "微信 / 支付宝收款码已上传"),
      ("到账自动确认", "通知监听已开启")]),
    ("我的", ["常用", "检查", "帮助", "关于"],
     [("应用锁（可选）", "没开启，打开直接进"),
      ("换手机搬家", "导出搬家包 / 从旧手机导入"),
      ("软件更新", "当前 v2.9.1，已是最新")]),
]

def page(c, title, tabs, cards, nav_sel):
    img = Image.new("RGB", (W, H), c["bg"]); d = ImageDraw.Draw(img)
    d.text((24, 18), "9:41", font=font(20), fill=c["muted"])
    d.text((W - 110, 18), "5G  80%", font=font(20), fill=c["muted"])
    d.text((24, 64), "手机服务器", font=font(30, True), fill=c["text"])
    d.text((24, 108), "把这台手机变成网站服务器", font=font(19),
           fill=c["muted"])
    # small-tab row
    y = 152
    n = len(tabs); gap = 10; cw = (W - 48 - gap * (n - 1)) / n
    for i, t in enumerate(tabs):
        x = 24 + i * (cw + gap)
        fill = c["sel"] if i == 0 else c["chip"]
        d.rounded_rectangle([x, y, x + cw, y + 46], 23, fill=fill)
        col = (255, 255, 255) if i == 0 else c["muted"]
        tw = d.textlength(t, font=font(21, True))
        d.text((x + (cw - tw) / 2, y + 9), t, font=font(21, True), fill=col)
    y += 70
    for name, sub in cards:
        h = 108 if sub else 84
        d.rounded_rectangle([24, y, W - 24, y + h], 18, fill=c["card"],
                            outline=c["stroke"], width=1)
        d.text((48, y + 20), name, font=font(24, True), fill=c["text"])
        if sub:
            d.text((48, y + 58), sub, font=font(19), fill=c["muted"])
        y += h + 18
    # bottom nav
    d.rectangle([0, H - 92, W, H], fill=c["card"])
    d.line([(0, H - 92), (W, H - 92)], fill=c["stroke"], width=1)
    for i, t in enumerate(["首页", "网站", "工具", "我的"]):
        x = W / 4 * i + W / 8
        col = c["sel"] if i == nav_sel else c["muted"]
        if i == nav_sel and c is DARK:
            col = (143, 180, 214)
        d.ellipse([x - 11, H - 76, x + 11, H - 54], outline=col, width=3)
        tw = d.textlength(t, font=font(19, i == nav_sel))
        d.text((x - tw / 2, H - 46), t, font=font(19, i == nav_sel),
               fill=col)
    return img

for name, c in [("light", LIGHT), ("dark", DARK)]:
    sheet = Image.new("RGB", (W * 4 + 50, H + 20), (128, 128, 128))
    for i, (title, tabs, cards) in enumerate(PAGES):
        sheet.paste(page(c, title, tabs, cards, i),
                    (10 + i * (W + 10), 10))
    path = os.path.join(OUT, f"ui-v291-{name}.png")
    sheet.save(path)
    print(path)
