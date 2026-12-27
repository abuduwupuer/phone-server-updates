#!/usr/bin/env python3
"""v2.8 design renders: four tabs 首页/网站/工具/我的, light+dark.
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
             text=(30,30,30), muted=(110,110,108), primary=(51,92,125))
DARK = dict(bg=(18,18,18), card=(32,32,32), stroke=(58,58,58),
            text=(238,238,238), muted=(160,160,160), primary=(92,140,180))
NAV = ["首页", "网站", "工具", "我的"]

def wrap(d, text, f, maxw):
    lines, line = [], ""
    for ch in text:
        if d.textlength(line + ch, font=f) > maxw and line:
            lines.append(line); line = ch
        else:
            line += ch
    if line: lines.append(line)
    return lines

def card(d, c, y, title, body, btns=()):
    x0, x1 = 48, W - 48
    lines = wrap(d, body, font(40), x1 - x0 - 80) if body else []
    h = 110 + len(lines) * 56 + (96 if btns else 30)
    d.rounded_rectangle([x0, y, x1, y + h], 36, fill=c["card"],
                        outline=c["stroke"], width=2)
    d.text((x0 + 40, y + 30), title, font=font(44, True), fill=c["text"])
    yy = y + 100
    for ln in lines:
        d.text((x0 + 40, yy), ln, font=font(40), fill=c["muted"]); yy += 56
    if btns:
        bw = (x1 - x0 - 80 - 24 * (len(btns) - 1)) // len(btns)
        bx = x0 + 40
        for i, b in enumerate(btns):
            fill = c["primary"] if i == 0 else c["card"]
            col = (255,255,255) if i == 0 else c["text"]
            d.rounded_rectangle([bx, yy + 10, bx + bw, yy + 86], 24,
                                fill=fill, outline=c["stroke"], width=2)
            tw = d.textlength(b, font=font(38))
            d.text((bx + (bw - tw) / 2, yy + 28), b, font=font(38), fill=col)
            bx += bw + 24
    return y + h + 36

def page(c, sel, cards):
    img = Image.new("RGB", (W, H), c["bg"]); d = ImageDraw.Draw(img)
    d.text((48, 40), "9:41", font=font(40), fill=c["muted"])
    d.text((W - 220, 40), "5G  80%", font=font(40), fill=c["muted"])
    # header: aurora tile + title + version + 我的
    for i in range(96):
        t = i / 96
        col = (int(91 + (15-91)*t), int(75 + (181-75)*t), int(214 + (201-214)*t))
        d.line([(48 + i, 130), (48 + i, 226)], fill=col)
    d.rounded_rectangle([48, 130, 144, 226], 28, outline=c["bg"], width=2)
    d.text((176, 138), "手机服务器", font=font(56, True), fill=c["text"])
    d.text((176, 208), "服务器工作台  v2.8.0", font=font(36), fill=c["muted"])
    d.rounded_rectangle([W-200, 148, W-48, 224], 24, fill=c["card"],
                        outline=c["stroke"], width=2)
    d.text((W-158, 166), "我的", font=font(40), fill=c["text"])
    y = 280
    for title, body, btns in cards:
        y = card(d, c, y, title, body, btns)
        if y > H - 320: break
    # bottom nav
    d.rectangle([0, H-190, W, H], fill=c["card"])
    d.line([(0, H-190), (W, H-190)], fill=c["stroke"], width=2)
    for i, label in enumerate(NAV):
        cx = W * (2*i + 1) // 8
        col = c["primary"] if i == sel else c["muted"]
        if i == sel:
            d.rounded_rectangle([cx-90, H-172, cx+90, H-28], 30,
                                fill=c["bg"])
        d.ellipse([cx-16, H-150, cx+16, H-118], outline=col, width=5)
        tw = d.textlength(label, font=font(40, i == sel))
        d.text((cx - tw/2, H-104), label, font=font(40, i == sel), fill=col)
    return img

PAGES = {
 "home": (0, [
   ("「发卡商城」正在运行", "当前网站「发卡商城」· 已运行 3 小时 12 分钟。今天已有 128 次访问，收款 ¥36.50。", ("复制网址，发给别人",)),
   ("服务器工作台", "访问 128 · 今日收款 3 笔 ¥36.50 · 速度 210 毫秒（很快）· 数据 2.1 MB · 剩余空间 42 GB · 内存 62% · 电量 85% · 备份今天", ()),
   ("快捷操作", "启动/停止 · 上传源码 · 进入后台 · 复制网址 · 收款系统 · 备份恢复 · 开店向导 · 检查更新", ()),
   ("网站网址", "https://example.trycloudflare.com  扫一扫也能打开", ("复制网址", "发给别人", "自己先看看")),
   ("广告", "开个自己的发卡小店：客人付款后自动发货，钱直接到你自己账上。", ()),
 ]),
 "sites": (1, [
   ("我的网站", "发卡商城 · 当前。换新源码、进入后台、看数据库、备份都在这里。", ("上传源码 zip",)),
   ("发卡商城", "进入网站后台 / 看数据库 / 后台设置 / 文件", ("换新源码", "备份 / 恢复", "删除")),
   ("当前网站的详细设置", "这个网站的设置、PHP 设置、备份 / 换手机恢复。", ("保存站点设置",)),
   ("数据库（网站存数据的地方）", "表和数据、直接改数据、备份导入导出、连接信息。", ("刷新",)),
   ("固定网址（域名）与临时网址", "有自己的域名配固定网址；没有就用免费网址。", ("保存",)),
 ]),
 "tools": (2, [
   ("收款系统（上传收款码·自动确认）", "上传微信/支付宝收款码，顾客扫码付款自动发卡。", ("打开收款系统",)),
   ("数据库（MySQL）", "启动/停止、一键建库建用户、导入 SQL。", ("启动数据库",)),
   ("PHP 版本 / Java 网站", "按网站选运行环境，Java 项目自动构建启动。", ("查看",)),
   ("打开网站的方式（服务器引擎）", "自带 / Nginx / Lighttpd / Apache。", ("切换",)),
   ("传文件（FTP）· 代码编辑器", "传文件、改代码、Composer、发邮件、浏览器管理页。", ("打开",)),
   ("运行记录（日志）", "访问记录、外网开关、错误原因。", ("刷新记录", "清空记录")),
 ]),
 "mine": (3, [
   ("软件更新", "当前版本 v2.8.0。每天自动检查，有新版本会通知你。", ("检查更新", "更新设置")),
   ("广告与收入", "广告位招租或推广自己的商品，改 ad.json 就换广告。今天展示 12 次，点击 1 次。", ("填我的联系方式", "刷新广告内容")),
   ("稳定运行检查", "还差 2 项：后台一直运行、通知使用权。逐项点「去设置」。", ("通知开关", "展开 / 收起")),
   ("备份总览", "当前网站「发卡商城」，每天自动留一份整站备份。", ("去「网站」里备份 / 恢复",)),
   ("帮助", "新手引导、开店向导、常见问题。", ("新手开店向导",)),
   ("高级设置", "访问密码、开机自启、PHP 调试，一般不用改。", ("服务器高级设置",)),
   ("关于", "手机服务器 v2.8.0。覆盖安装保留全部网站和数据。", ()),
 ]),
}

os.makedirs(OUT, exist_ok=True)
for name, (sel, cards) in PAGES.items():
    for theme, c in (("light", LIGHT), ("dark", DARK)):
        page(c, sel, cards).save(os.path.join(OUT, f"ui-v28-{name}-{theme}.png"))
        print(name, theme)
