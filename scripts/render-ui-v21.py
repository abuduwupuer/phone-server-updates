#!/usr/bin/env python3
"""
手机服务器 APP v2.1 UI 设计渲染图
- 780x1688 (约 390x844dp @2x), 六页 x 深/浅色 + 服务器页说明展开态(深色)
- 设计要点: 长说明默认折叠, 卡片标题旁统一「说明 ⌄」小胶囊按钮;
  实色卡面, 圆角约20dp(40px), 每卡一个主按钮, 状态胶囊徽章, 地址等宽行;
  深空蓝黑 / 雾蓝白, 青绿->蓝->紫强调渐变(仅主按钮).
可重复运行: python3 scripts/render-ui-v21.py
输出: build/outputs/ui-v21-{server,sites,database,domain,logs,tools}-{dark,light}.png
      build/outputs/ui-v21-expanded-dark.png
"""
import os
import subprocess
import sys

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "build", "outputs")

W, H = 780, 1688
MARGIN = 32                 # 页面左右边距
CARD_W = W - 2 * MARGIN     # 716
PAD = 36                    # 卡片内边距
INNER_X = MARGIN + PAD      # 68
INNER_W = CARD_W - 2 * PAD  # 644
CARD_R = 40                 # 约 20dp
NAV_TOP = H - 140           # 底部导航顶边
CONTENT_TOP = 214
CONTENT_BOTTOM = NAV_TOP - 24

# ---------------------------------------------------------------- 字体
def find_font(candidates, fc_query):
    for p in candidates:
        if os.path.exists(p):
            return p
    try:  # fc-list 兜底找中文可用字体
        out = subprocess.run(["fc-list", fc_query, "file"],
                             capture_output=True, text=True, timeout=10).stdout
        for line in out.splitlines():
            p = line.split(":")[0].strip()
            if os.path.exists(p):
                return p
    except Exception:
        pass
    raise SystemExit("找不到中文字体, 请安装 fonts-noto-cjk")

FONT_REG = find_font(
    ["/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
     "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc"],
    ":lang=zh:family=Noto Sans CJK SC")
FONT_BOLD = find_font(
    ["/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc",
     "/usr/share/fonts/truetype/noto/NotoSansCJK-Bold.ttc"],
    ":lang=zh:family=Noto Sans CJK SC:style=Bold")
FONT_MONO = find_font(
    ["/usr/share/fonts/truetype/noto/NotoSansMono-Regular.ttf",
     "/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf"],
    ":family=Noto Sans Mono")
# NotoSansCJK .ttc 内 SC 索引为 2, Mono CJK SC 索引为 7
IDX = 2 if FONT_REG.endswith(".ttc") else 0
IDX_B = 2 if FONT_BOLD.endswith(".ttc") else 0

_cache = {}
def F(size, bold=False, mono=False):
    key = (size, bold, mono)
    if key not in _cache:
        if mono:
            _cache[key] = ImageFont.truetype(FONT_MONO, size)
        elif bold:
            _cache[key] = ImageFont.truetype(FONT_BOLD, size, index=IDX_B)
        else:
            _cache[key] = ImageFont.truetype(FONT_REG, size, index=IDX)
    return _cache[key]

# ---------------------------------------------------------------- 主题
def hx(s):
    s = s.lstrip("#")
    return tuple(int(s[i:i + 2], 16) for i in (0, 2, 4))

THEMES = {
    "dark": dict(
        bg_top=hx("#070B16"), bg_bot=hx("#0D1730"),
        card=hx("#121E36"), card_border=hx("#24365E"),
        text=hx("#F2F6FF"), muted=hx("#A9BCDD"), faint=hx("#7186AB"),
        inset=hx("#0A1326"), inset_border=hx("#1E2F52"),
        teal=hx("#2DD4BF"), blue=hx("#38BDF8"), violet=hx("#A78BFA"),
        success=hx("#34D399"), warning=hx("#FBBF24"), danger=hx("#FB7185"),
        sec_bg=hx("#1A2A4A"), sec_border=hx("#2C4470"), sec_text=hx("#DCE8FF"),
        nav_bg=hx("#0A1224"), nav_border=hx("#1E2F52"),
        pill_bg=hx("#1A2A4A"), pill_border=hx("#2C4470"),
        glow_teal=(45, 212, 191, 46), glow_violet=(167, 139, 250, 40),
        shadow=None, divider=hx("#22345C"),
    ),
    "light": dict(
        bg_top=hx("#EAF0FA"), bg_bot=hx("#F7FAFF"),
        card=hx("#FFFFFF"), card_border=hx("#D9E4F5"),
        text=hx("#0E1B30"), muted=hx("#47597A"), faint=hx("#7A8CAE"),
        inset=hx("#EEF3FB"), inset_border=hx("#DCE6F4"),
        teal=hx("#0F766E"), blue=hx("#0369A1"), violet=hx("#6D28D9"),
        success=hx("#047857"), warning=hx("#B45309"), danger=hx("#BE123C"),
        sec_bg=hx("#EDF3FC"), sec_border=hx("#D3E0F2"), sec_text=hx("#1E3A5F"),
        nav_bg=hx("#FFFFFF"), nav_border=hx("#D9E4F5"),
        pill_bg=hx("#EEF3FB"), pill_border=hx("#D3E0F2"),
        glow_teal=(15, 118, 110, 30), glow_violet=(109, 40, 217, 26),
        shadow=(15, 40, 80, 20), divider=hx("#E3EBF7"),
    ),
}
GRAD = [hx("#0F766E"), hx("#0369A1"), hx("#6D28D9")]  # 青绿->蓝->紫
LOG_BG, LOG_TEXT, LOG_TIME = hx("#0A1120"), hx("#A5F3D0"), hx("#7C93B8")

def mix(a, b, t):
    return tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(3))

def tint(theme, color, t=0.16):
    return mix(theme["card"], color, t)

# ---------------------------------------------------------------- 基础绘制
class Page:
    def __init__(self, theme_name):
        self.t = THEMES[theme_name]
        self.img = self._background()
        self.d = ImageDraw.Draw(self.img, "RGBA")

    def _background(self):
        t = self.t
        img = Image.new("RGB", (W, H), t["bg_top"])
        d = ImageDraw.Draw(img)
        for y in range(H):
            d.line([(0, y), (W, y)], fill=mix(t["bg_top"], t["bg_bot"], y / H))
        glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        gd = ImageDraw.Draw(glow)
        gd.ellipse([W - 420, -260, W + 160, 320], fill=t["glow_teal"])
        gd.ellipse([-300, 220, 180, 700], fill=t["glow_violet"])
        img = Image.alpha_composite(img.convert("RGBA"),
                                    glow.filter(ImageFilter.GaussianBlur(90)))
        return img.convert("RGB")

    # 文本(带宽度断言, 防截断)
    def text(self, x, y, s, size=29, bold=False, color=None, anchor="la",
             mono=False, max_w=None):
        f = F(size, bold, mono)
        if max_w is not None:
            w = self.d.textlength(s, font=f)
            assert w <= max_w + 1, f"文本超宽 {w:.0f}>{max_w}: {s!r}"
        self.d.text((x, y), s, font=f, fill=color or self.t["text"], anchor=anchor)
        return self.d.textlength(s, font=f)

    def tw(self, s, size=29, bold=False, mono=False):
        return self.d.textlength(s, font=F(size, bold, mono))

    def rr(self, box, r, fill=None, outline=None, width=2):
        self.d.rounded_rectangle(box, radius=r, fill=fill,
                                 outline=outline, width=width)

    def line(self, pts, fill, width=4):
        self.d.line(pts, fill=fill, width=width, joint="curve")

# ---------------------------------------------------------------- 图标(矢量线条)
def icon(pg, name, cx, cy, s, color, lw=4, bg=None):
    d, h = pg.d, s / 2
    if name == "server":
        for dy in (-h * 0.52, h * 0.52):
            pg.rr([cx - h, cy + dy - s * 0.21, cx + h, cy + dy + s * 0.21],
                  8, outline=color, width=lw)
            d.ellipse([cx - h + 10, cy + dy - 4, cx - h + 18, cy + dy + 4], fill=color)
            pg.line([(cx - h + 28, cy + dy), (cx + h - 11, cy + dy)], color, lw - 1)
    elif name == "folder":
        pg.line([(cx - h, cy + h * 0.75), (cx - h, cy - h * 0.55),
                 (cx - h * 0.25, cy - h * 0.55), (cx + h * 0.1, cy - h * 0.15),
                 (cx + h, cy - h * 0.15), (cx + h, cy + h * 0.75),
                 (cx - h, cy + h * 0.75)], color, lw)
    elif name == "database":
        d.ellipse([cx - h * 0.85, cy - h, cx + h * 0.85, cy - h * 0.25],
                  outline=color, width=lw)
        pg.line([(cx - h * 0.85, cy - h * 0.62), (cx - h * 0.85, cy + h * 0.62)], color, lw)
        pg.line([(cx + h * 0.85, cy - h * 0.62), (cx + h * 0.85, cy + h * 0.62)], color, lw)
        d.arc([cx - h * 0.85, cy - h * 0.05, cx + h * 0.85, cy + h * 0.7],
              0, 180, fill=color, width=lw)
        d.arc([cx - h * 0.85, cy + h * 0.25, cx + h * 0.85, cy + h],
              0, 180, fill=color, width=lw)
    elif name == "globe":
        d.ellipse([cx - h, cy - h, cx + h, cy + h], outline=color, width=lw)
        d.ellipse([cx - h * 0.45, cy - h, cx + h * 0.45, cy + h],
                  outline=color, width=lw - 1)
        pg.line([(cx - h, cy), (cx + h, cy)], color, lw - 1)
    elif name == "list":
        for dy in (-h * 0.65, 0, h * 0.65):
            d.ellipse([cx - h, cy + dy - 4, cx - h + 8, cy + dy + 4], fill=color)
            pg.line([(cx - h + 18, cy + dy), (cx + h, cy + dy)], color, lw)
    elif name == "sliders":
        for dy, kx in ((-h * 0.62, -h * 0.28), (0, h * 0.38), (h * 0.62, -h * 0.05)):
            pg.line([(cx - h, cy + dy), (cx + h, cy + dy)], color, lw)
            d.ellipse([cx + kx - 9, cy + dy - 9, cx + kx + 9, cy + dy + 9],
                      fill=bg or pg.t["card"], outline=color, width=lw)
    elif name == "upload":
        pg.line([(cx, cy + h * 0.55), (cx, cy - h * 0.8)], color, lw + 1)
        pg.line([(cx - h * 0.5, cy - h * 0.3), (cx, cy - h * 0.85),
                 (cx + h * 0.5, cy - h * 0.3)], color, lw + 1)
        pg.line([(cx - h, cy + h * 0.45), (cx - h, cy + h), (cx + h, cy + h),
                 (cx + h, cy + h * 0.45)], color, lw)
    elif name == "play":
        d.polygon([(cx - h * 0.55, cy - h * 0.8), (cx - h * 0.55, cy + h * 0.8),
                   (cx + h * 0.85, cy)], fill=color)
    elif name == "copy":
        pg.rr([cx - h * 0.55, cy - h * 0.55, cx + h, cy + h], 6,
              outline=color, width=lw)
        pg.line([(cx - h, cy + h * 0.55), (cx - h, cy - h), (cx + h * 0.45, cy - h)],
                color, lw)
    elif name == "share":
        for dx, dy in ((-h * 0.65, 0), (h * 0.65, -h * 0.7), (h * 0.65, h * 0.7)):
            d.ellipse([cx + dx - 8, cy + dy - 8, cx + dx + 8, cy + dy + 8],
                      outline=color, width=lw)
        pg.line([(cx - h * 0.45, cy - 5), (cx + h * 0.45, cy - h * 0.55)], color, lw)
        pg.line([(cx - h * 0.45, cy + 5), (cx + h * 0.45, cy + h * 0.55)], color, lw)
    elif name == "pulse":
        pg.line([(cx - h, cy), (cx - h * 0.35, cy), (cx - h * 0.1, cy - h * 0.75),
                 (cx + h * 0.25, cy + h * 0.75), (cx + h * 0.5, cy), (cx + h, cy)],
                color, lw)
    elif name == "warn":
        pg.line([(cx, cy - h), (cx + h, cy + h * 0.8), (cx - h, cy + h * 0.8),
                 (cx, cy - h)], color, lw)
        pg.line([(cx, cy - h * 0.25), (cx, cy + h * 0.3)], color, lw + 1)
        d.ellipse([cx - 3, cy + h * 0.48, cx + 3, cy + h * 0.48 + 6], fill=color)
    elif name == "code":
        pg.line([(cx - h * 0.15, cy - h * 0.7), (cx - h, cy), (cx - h * 0.15, cy + h * 0.7)], color, lw + 1)
        pg.line([(cx + h * 0.15, cy - h * 0.7), (cx + h, cy), (cx + h * 0.15, cy + h * 0.7)], color, lw + 1)
    elif name == "table":
        pg.rr([cx - h, cy - h * 0.8, cx + h, cy + h * 0.8], 6, outline=color, width=lw)
        pg.line([(cx - h, cy - h * 0.2), (cx + h, cy - h * 0.2)], color, lw - 1)
        pg.line([(cx - h, cy + h * 0.3), (cx + h, cy + h * 0.3)], color, lw - 1)
        pg.line([(cx - h * 0.25, cy - h * 0.8), (cx - h * 0.25, cy + h * 0.8)], color, lw - 1)
    elif name == "book":
        pg.line([(cx - h * 0.8, cy - h), (cx + h * 0.8, cy - h), (cx + h * 0.8, cy + h),
                 (cx - h * 0.8, cy + h), (cx - h * 0.8, cy - h)], color, lw)
        pg.line([(cx - h * 0.42, cy - h), (cx - h * 0.42, cy + h)], color, lw - 1)
    elif name == "refresh":
        d.arc([cx - h, cy - h, cx + h, cy + h], -40, 290, fill=color, width=lw + 1)
        pg.line([(cx + h * 0.95, cy - h * 0.75), (cx + h * 0.45, cy - h * 0.72),
                 (cx + h * 0.72, cy - h * 0.25)], color, lw + 1)
    elif name == "pin":
        d.arc([cx - h * 0.72, cy - h, cx + h * 0.72, cy + h * 0.44], 140, 40,
              fill=color, width=lw)
        pg.line([(cx - h * 0.55, cy + h * 0.28), (cx, cy + h),
                 (cx + h * 0.55, cy + h * 0.28)], color, lw)
        d.ellipse([cx - 6, cy - h * 0.42, cx + 6, cy - h * 0.42 + 12], fill=color)
    elif name == "gear":
        d.ellipse([cx - h * 0.40, cy - h * 0.40, cx + h * 0.40, cy + h * 0.40],
                  outline=color, width=lw + 1)
        import math
        for i in range(8):
            a = i * math.pi / 4 + math.pi / 8
            pg.line([(cx + math.cos(a) * h * 0.58, cy + math.sin(a) * h * 0.58),
                     (cx + math.cos(a) * h * 0.92, cy + math.sin(a) * h * 0.92)],
                    color, lw + 3)
        d.ellipse([cx - 4, cy - 4, cx + 4, cy + 4], fill=color)
    elif name == "check":
        pg.line([(cx - h * 0.8, cy), (cx - h * 0.2, cy + h * 0.65),
                 (cx + h * 0.85, cy - h * 0.65)], color, lw + 1)

def chevron(pg, cx, cy, s, color, up=False, right=False, lw=4):
    if right:
        pg.line([(cx - s * 0.35, cy - s * 0.6), (cx + s * 0.4, cy),
                 (cx - s * 0.35, cy + s * 0.6)], color, lw)
    elif up:
        pg.line([(cx - s * 0.6, cy + s * 0.35), (cx, cy - s * 0.4),
                 (cx + s * 0.6, cy + s * 0.35)], color, lw)
    else:
        pg.line([(cx - s * 0.6, cy - s * 0.35), (cx, cy + s * 0.4),
                 (cx + s * 0.6, cy - s * 0.35)], color, lw)

# ---------------------------------------------------------------- 组件
def status_bar(pg):
    t = pg.t
    pg.text(44, 34, "9:41", 30, bold=True, anchor="lm")
    x = W - 44
    pg.rr([x - 52, 22, x, 46], 8, outline=t["muted"], width=3)   # 电池
    pg.rr([x - 47, 27, x - 14, 41], 4, fill=t["muted"])
    pg.d.rectangle([x + 3, 29, x + 7, 39], fill=t["muted"])
    for i in range(4):                                            # 信号
        bx = x - 178 + i * 13
        pg.d.rectangle([bx, 44 - (8 + i * 6), bx + 8, 44], fill=t["muted"])
    for r in (9, 17, 25):                                         # Wi-Fi
        pg.d.arc([x - 92 - r, 46 - r, x - 92 + r, 46 + r], 222, 318,
                 fill=t["muted"], width=4)
    pg.d.ellipse([x - 95, 42, x - 89, 48], fill=t["muted"])

def header(pg, title, subtitle):
    t = pg.t
    status_bar(pg)
    pg.text(MARGIN + 4, 96, title, 47, bold=True, anchor="la", max_w=470)
    pg.text(MARGIN + 4, 158, subtitle, 27, color=t["muted"], anchor="la", max_w=560)
    s = "v2.1.0"
    w = pg.tw(s, 25, mono=True) + 36
    x1 = W - MARGIN - 4
    pg.rr([x1 - w, 100, x1, 148], 24, fill=t["pill_bg"], outline=t["pill_border"])
    pg.text(x1 - w / 2, 124, s, 25, color=t["muted"], anchor="mm", mono=True)

def explain_pill(pg, right_x, cy, expanded=False):
    """卡片标题旁统一的「说明 ⌄/⌃」小胶囊按钮, 返回左边缘 x"""
    t = pg.t
    w, h = 122, 50
    x0 = right_x - w
    pg.rr([x0, cy - h / 2, right_x, cy + h / 2], h / 2,
          fill=t["pill_bg"], outline=t["pill_border"])
    pg.text(x0 + 20, cy, "说明", 26, color=t["muted"], anchor="lm")
    chevron(pg, right_x - 26, cy, 17, t["muted"], up=expanded)
    return x0

def badge(pg, right_x, cy, s, color, dot=True):
    """状态胶囊徽章, 返回左边缘 x"""
    t = pg.t
    w = pg.tw(s, 24, bold=True) + (52 if dot else 36)
    x0 = right_x - w
    pg.rr([x0, cy - 25, right_x, cy + 25], 25, fill=tint(t, color, 0.18))
    tx = x0 + 18
    if dot:
        pg.d.ellipse([tx, cy - 6, tx + 12, cy + 6], fill=color)
        tx += 22
    pg.text(tx, cy, s, 24, bold=True, color=color, anchor="lm")
    return x0

def card(pg, y, h, title, icon_name, accent, badge_text=None, badge_color=None,
         expanded=False, header_only=False):
    """画实色卡面 + 标题行(图标/标题/状态徽章/说明胶囊), 返回内容起始 y"""
    t = pg.t
    if t["shadow"]:
        sh = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        ImageDraw.Draw(sh).rounded_rectangle(
            [MARGIN, y + 8, MARGIN + CARD_W, y + h + 8], radius=CARD_R,
            fill=t["shadow"])
        pg.img.paste(Image.alpha_composite(pg.img.convert("RGBA"),
                     sh.filter(ImageFilter.GaussianBlur(10))).convert("RGB"), (0, 0))
        pg.d = ImageDraw.Draw(pg.img, "RGBA")
    pg.rr([MARGIN, y, MARGIN + CARD_W, y + h], CARD_R,
          fill=t["card"], outline=t["card_border"], width=2)
    cy = y + (h / 2 if header_only else 58)
    pg.rr([INNER_X, cy - 27, INNER_X + 54, cy + 27], 17, fill=tint(t, accent, 0.18))
    icon(pg, icon_name, INNER_X + 27, cy, 32, accent)
    pg.text(INNER_X + 72, cy, title, 34, bold=True, anchor="lm", max_w=330)
    rx = INNER_X + INNER_W
    rx = explain_pill(pg, rx, cy, expanded) - 14
    if badge_text:
        badge(pg, rx, cy, badge_text, badge_color or t["muted"])
    return y + 104

def gradient_button(pg, x, y, w, h, label, icon_name=None):
    grad = Image.new("RGB", (int(w), int(h)))
    gd = ImageDraw.Draw(grad)
    for i in range(int(w)):
        tt = i / max(w - 1, 1)
        c = mix(GRAD[0], GRAD[1], tt * 2) if tt < 0.5 else mix(GRAD[1], GRAD[2], (tt - 0.5) * 2)
        gd.line([(i, 0), (i, h)], fill=c)
    mask = Image.new("L", (int(w), int(h)), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, w, h], radius=28, fill=255)
    pg.img.paste(grad, (int(x), int(y)), mask)
    pg.d = ImageDraw.Draw(pg.img, "RGBA")
    tw = pg.tw(label, 32, bold=True)
    cx = x + w / 2
    if icon_name:
        icon(pg, icon_name, cx - tw / 2 - 30, y + h / 2, 30, (255, 255, 255))
        pg.text(cx + 16, y + h / 2, label, 32, bold=True,
                color=(255, 255, 255), anchor="mm", max_w=w - 110)
    else:
        pg.text(cx, y + h / 2, label, 32, bold=True,
                color=(255, 255, 255), anchor="mm", max_w=w - 60)

def secondary_button(pg, x, y, w, h, label, icon_name=None, danger=False):
    t = pg.t
    pg.rr([x, y, x + w, y + h], 28, fill=t["sec_bg"], outline=t["sec_border"])
    color = t["danger"] if danger else t["sec_text"]
    tw = pg.tw(label, 29, bold=True)
    cx = x + w / 2
    if icon_name:
        icon(pg, icon_name, cx - tw / 2 - 28, y + h / 2, 28, color)
        pg.text(cx + 15, y + h / 2, label, 29, bold=True, color=color,
                anchor="mm", max_w=w - 100)
    else:
        pg.text(cx, y + h / 2, label, 29, bold=True, color=color,
                anchor="mm", max_w=w - 40)

def button_row(pg, y, labels, h=78, gap=16):
    w = (INNER_W - gap * (len(labels) - 1)) / len(labels)
    for i, lb in enumerate(labels):
        secondary_button(pg, INNER_X + i * (w + gap), y, w, h, lb)
    return y + h

def address_row(pg, y, label, addr, h=74, copy=True, muted_addr=False):
    """地址等宽行: 标签 + 等宽地址 + 复制图标"""
    t = pg.t
    pg.rr([INNER_X, y, INNER_X + INNER_W, y + h], 22,
          fill=t["inset"], outline=t["inset_border"])
    pg.text(INNER_X + 24, y + h / 2, label, 25, color=t["faint"], anchor="lm")
    lx = INNER_X + 24 + pg.tw(label, 25) + 22
    is_cjk = any("\u4e00" <= ch <= "\u9fff" for ch in addr)
    pg.text(lx, y + h / 2, addr, 28, mono=not is_cjk, anchor="lm",
            color=t["muted"] if muted_addr else t["text"],
            max_w=INNER_X + INNER_W - lx - (64 if copy else 24))
    if copy:
        icon(pg, "copy", INNER_X + INNER_W - 36, y + h / 2, 30, t["faint"])
    return y + h

def reminder(pg, y, s, color=None):
    t = pg.t
    c = color or t["warning"]
    icon(pg, "warn", INNER_X + 16, y + 21, 30, c)
    pg.text(INNER_X + 46, y + 21, s, 27, color=t["muted"], anchor="lm",
            max_w=INNER_W - 46)
    return y + 42

def setting_row(pg, y, label, value, h=66, value_color=None, arrow=True):
    t = pg.t
    pg.text(INNER_X, y + h / 2, label, 29, anchor="lm", max_w=300)
    rx = INNER_X + INNER_W - (34 if arrow else 0)
    pg.text(rx, y + h / 2, value, 28, color=value_color or t["muted"],
            anchor="rm", max_w=320)
    if arrow:
        chevron(pg, INNER_X + INNER_W - 12, y + h / 2, 20, t["faint"], right=True)
    return y + h

def divider(pg, y):
    pg.d.line([(INNER_X, y), (INNER_X + INNER_W, y)], fill=pg.t["divider"], width=2)
    return y

def switch(pg, right_x, cy, on):
    t = pg.t
    w, h = 92, 52
    pg.rr([right_x - w, cy - h / 2, right_x, cy + h / 2], h / 2,
          fill=t["teal"] if on else t["sec_bg"],
          outline=None if on else t["sec_border"])
    kx = right_x - 28 if on else right_x - w + 28
    pg.d.ellipse([kx - 20, cy - 20, kx + 20, cy + 20], fill=(255, 255, 255))

def chips(pg, y, labels, selected, h=66, gap=14):
    t = pg.t
    w = (INNER_W - gap * (len(labels) - 1)) / len(labels)
    for i, lb in enumerate(labels):
        x = INNER_X + i * (w + gap)
        if i == selected:
            pg.rr([x, y, x + w, y + h], 22, fill=tint(t, t["teal"], 0.20),
                  outline=t["teal"], width=3)
            pg.text(x + w / 2, y + h / 2, lb, 28, bold=True,
                    color=t["teal"], anchor="mm", max_w=w - 24)
        else:
            pg.rr([x, y, x + w, y + h], 22, fill=t["inset"],
                  outline=t["inset_border"])
            pg.text(x + w / 2, y + h / 2, lb, 28, color=t["muted"],
                    anchor="mm", max_w=w - 24)
    return y + h

def nav(pg, selected):
    t = pg.t
    pg.d.rectangle([0, NAV_TOP, W, H], fill=t["nav_bg"])
    pg.d.line([(0, NAV_TOP), (W, NAV_TOP)], fill=t["nav_border"], width=2)
    items = [("server", "服务器"), ("folder", "站点"), ("database", "数据库"),
             ("globe", "域名"), ("list", "日志"), ("sliders", "工具")]
    cw = W / 6
    for i, (ic, lb) in enumerate(items):
        cx = cw * i + cw / 2
        if i == selected:
            pg.rr([cx - 52, NAV_TOP + 16, cx + 52, NAV_TOP + 76], 30,
                  fill=tint(t, t["teal"], 0.18))
            icon(pg, ic, cx, NAV_TOP + 46, 38, t["teal"], lw=5, bg=tint(t, t["teal"], 0.18))
            pg.text(cx, NAV_TOP + 104, lb, 25, bold=True, color=t["teal"], anchor="mm")
        else:
            icon(pg, ic, cx, NAV_TOP + 46, 38, t["faint"], lw=4, bg=t["nav_bg"])
            pg.text(cx, NAV_TOP + 104, lb, 25, color=t["faint"], anchor="mm")

def wrap(pg, s, size, max_w):
    lines, cur = [], ""
    for ch in s:
        if pg.tw(cur + ch, size) > max_w and cur:
            lines.append(cur)
            cur = ch
        else:
            cur += ch
    if cur:
        lines.append(cur)
    return lines

# ---------------------------------------------------------------- 六页
def page_server(pg, expanded=False):
    t = pg.t
    header(pg, "手机服务器", "随时随地，把手机变成网站服务器")
    gap = 10 if expanded else 22
    y = CONTENT_TOP - (16 if expanded else 0)

    # 状态卡
    h1 = 384 if expanded else 404
    cy = card(pg, y, h1, "服务器状态", "server", t["teal"])
    pg.d.ellipse([INNER_X, cy + 14, INNER_X + 20, cy + 34], fill=t["danger"])
    pg.text(INNER_X + 36, cy + 24, "已停止", 42, bold=True, anchor="lm")
    badge(pg, INNER_X + INNER_W, cy + 24, "本地模式", t["blue"])
    pg.text(INNER_X + 36, cy + 72, "当前站点 · 29网课模板", 27,
            color=t["muted"], anchor="lm", max_w=420)
    pg.text(INNER_X + INNER_W, cy + 72, "运行时长 00:00", 26,
            color=t["faint"], anchor="rm")
    sy = cy + 96
    stats = [("今日访问", "0"), ("PHP 版本", "8.3"), ("本地端口", "8080")]
    sw = (INNER_W - 24) / 3
    for i, (lb, v) in enumerate(stats):
        x = INNER_X + i * (sw + 12)
        pg.rr([x, sy, x + sw, sy + 84], 22, fill=t["inset"], outline=t["inset_border"])
        pg.text(x + sw / 2, sy + 28, v, 32, bold=True, anchor="mm")
        pg.text(x + sw / 2, sy + 62, lb, 23, color=t["faint"], anchor="mm")
    gradient_button(pg, INNER_X, sy + 100, INNER_W, 86, "启动服务器", "play")
    y += h1 + gap

    # 访问地址卡
    h2 = 348 if expanded else 368
    cy = card(pg, y, h2, "访问地址", "pin", t["blue"])
    ay = address_row(pg, cy, "本机", "http://127.0.0.1:8080", h=66 if expanded else 74)
    ay = address_row(pg, ay + 12, "局域网", "http://192.168.1.8:8080",
                     h=66 if expanded else 74)
    by = ay + (12 if expanded else 16)
    bh_btn = 76 if expanded else 80
    secondary_button(pg, INNER_X, by, 240, bh_btn, "复制地址", "copy")
    gradient_button(pg, INNER_X + 256, by, INNER_W - 256, bh_btn, "打开网站")
    y += h2 + gap

    # 外网访问卡(展开态按说明实际行数算卡高, 其余卡片略收紧以同屏放下)
    lines = wrap(pg, "开启后生成 https 公网网址，不用连同一个 Wi-Fi，任何人都能打开。"
                     "系统会在多条通道间自动切换；开启期间请保持 APP 在前台，不要关屏。",
                 24, INNER_W - 48) if expanded else []
    bh = len(lines) * 35 + 32 if expanded else 0
    h3 = 412 + (bh + 14 if expanded else 0)
    cy = card(pg, y, h3, "外网访问", "globe", t["violet"],
              badge_text="未开启", badge_color=t["warning"], expanded=expanded)
    ry = cy
    if expanded:
        pg.rr([INNER_X, ry, INNER_X + INNER_W, ry + bh], 22,
              fill=tint(t, t["violet"], 0.12), outline=t["inset_border"])
        for i, ln in enumerate(lines):
            pg.text(INNER_X + 24, ry + 16 + i * 35, ln, 24,
                    color=t["muted"], anchor="la", max_w=INNER_W - 48)
        ry += bh + 14
    ry = reminder(pg, ry, "开启前建议设置访问密码") + 12
    gradient_button(pg, INNER_X, ry, INNER_W, 86, "开启外网访问", "globe")
    ry += 86 + 14
    ry = button_row(pg, ry, ["复制", "分享", "域名设置"], h=76) + 10
    # 外网通道诊断(次级入口行)
    icon(pg, "pulse", INNER_X + 18, ry + 26, 34, t["blue"])
    pg.text(INNER_X + 48, ry + 26, "外网通道诊断", 28, color=t["sec_text"], anchor="lm")
    pg.text(INNER_X + INNER_W - 34, ry + 26, "连不上时点这里", 25,
            color=t["faint"], anchor="rm")
    chevron(pg, INNER_X + INNER_W - 12, ry + 26, 20, t["faint"], right=True)
    y += h3
    assert y <= CONTENT_BOTTOM, f"server 内容溢出 {y}>{CONTENT_BOTTOM}"
    nav(pg, 0)

def page_sites(pg):
    t = pg.t
    header(pg, "站点", "上传源码，一键部署你的网站")
    y = CONTENT_TOP
    # 上传源码
    cy = card(pg, y, 388, "上传网站源码", "upload", t["teal"])
    dz = [INNER_X, cy, INNER_X + INNER_W, cy + 158]
    # 虚线投放区
    import math
    pts = []
    r, (x0, y0, x1, y1) = 24, dz
    for cxr, cyr, a0 in [(x1 - r, y0 + r, -90), (x1 - r, y1 - r, 0),
                         (x0 + r, y1 - r, 90), (x0 + r, y0 + r, 180)]:
        for a in range(a0, a0 + 91, 6):
            pts.append((cxr + r * math.cos(math.radians(a)),
                        cyr + r * math.sin(math.radians(a))))
    # 按周长顺序重排: 上边->右上->右边->右下->下边->左下->左边->左上
    path = [(x0 + r + i, y0) for i in range(0, int(x1 - x0 - 2 * r), 4)]
    for a in range(-90, 1, 5):
        path.append((x1 - r + r * math.cos(math.radians(a)),
                     y0 + r + r * math.sin(math.radians(a))))
    path += [(x1, y0 + r + i) for i in range(0, int(y1 - y0 - 2 * r), 4)]
    for a in range(0, 91, 5):
        path.append((x1 - r + r * math.cos(math.radians(a)),
                     y1 - r + r * math.sin(math.radians(a))))
    path += [(x1 - r - i, y1) for i in range(0, int(x1 - x0 - 2 * r), 4)]
    for a in range(90, 181, 5):
        path.append((x0 + r + r * math.cos(math.radians(a)),
                     y1 - r + r * math.sin(math.radians(a))))
    path += [(x0, y1 - r - i) for i in range(0, int(y1 - y0 - 2 * r), 4)]
    for a in range(180, 271, 5):
        path.append((x0 + r + r * math.cos(math.radians(a)),
                     y0 + r + r * math.sin(math.radians(a))))
    dist = 0
    for i in range(1, len(path)):
        seg = math.hypot(path[i][0] - path[i - 1][0], path[i][1] - path[i - 1][1])
        if int(dist // 16) % 2 == 0:
            pg.d.line([path[i - 1], path[i]], fill=t["teal"], width=3)
        dist += seg
    icon(pg, "upload", W / 2, cy + 46, 44, t["teal"], lw=5)
    pg.text(W / 2, cy + 96, "选择 .zip 源码包", 31, bold=True, anchor="mm")
    pg.text(W / 2, cy + 130, "支持 PHP 站点 · 自动解压部署", 25,
            color=t["muted"], anchor="mm")
    gradient_button(pg, INNER_X, cy + 174, INNER_W, 86, "上传并部署", "upload")
    y += 388 + 22

    # 我的站点
    cy = card(pg, y, 372, "我的站点", "folder", t["blue"],
              badge_text="共 2 个", badge_color=t["blue"])
    rows = [("29网课模板", "/sites/wangke", True), ("默认站点", "/sites/default", False)]
    ry = cy
    for name, path_s, cur in rows:
        pg.text(INNER_X, ry + 26, name, 30, bold=True, anchor="lm", max_w=300)
        if cur:
            badge(pg, INNER_X + INNER_W, ry + 26, "当前站点", t["success"])
        else:
            pg.text(INNER_X + INNER_W - 34, ry + 26, "设为当前", 26,
                    color=t["blue"], anchor="rm")
            chevron(pg, INNER_X + INNER_W - 12, ry + 26, 20, t["faint"], right=True)
        pg.text(INNER_X, ry + 64, path_s, 25, mono=True, color=t["faint"], anchor="lm")
        ry += 88
        if name != rows[-1][0]:
            divider(pg, ry - 6)
    button_row(pg, ry + 8, ["新建站点", "备份站点"], h=76)
    y += 372 + 22

    # 当前站点设置
    cy = card(pg, y, 428, "当前站点设置", "gear", t["violet"])
    ry = setting_row(pg, cy, "站点名称", "29网课模板")
    divider(pg, ry)
    ry = setting_row(pg, ry, "运行目录", "/public")
    divider(pg, ry)
    ry = setting_row(pg, ry, "PHP 版本", "8.3")
    gradient_button(pg, INNER_X, ry + 16, INNER_W, 86, "保存设置")
    y += 428
    assert y <= CONTENT_BOTTOM, f"sites 内容溢出 {y}"
    nav(pg, 1)

def page_database(pg):
    t = pg.t
    header(pg, "数据库", "站点数据都在这里管理")
    y = CONTENT_TOP
    cy = card(pg, y, 396, "数据库管理", "database", t["teal"],
              badge_text="SQLite", badge_color=t["teal"])
    ay = address_row(pg, cy, "当前", "site.db", h=74)
    pg.text(INNER_X + INNER_W - 70, cy + 37, "2.4 MB", 25,
            color=t["faint"], anchor="rm")
    gradient_button(pg, INNER_X, ay + 16, INNER_W, 86, "新建数据库")
    button_row(pg, ay + 116, ["导入数据库", "导出数据库"], h=76)
    y += 396 + 22

    cy = card(pg, y, 420, "表和数据", "table", t["blue"],
              badge_text="12 张表", badge_color=t["blue"])
    ry = cy
    for name, cnt in [("users", "1,248 行"), ("orders", "386 行"), ("settings", "42 行")]:
        pg.text(INNER_X, ry + 33, name, 29, mono=True, anchor="lm", max_w=300)
        pg.text(INNER_X + INNER_W - 34, ry + 33, cnt, 27,
                color=t["muted"], anchor="rm")
        chevron(pg, INNER_X + INNER_W - 12, ry + 33, 20, t["faint"], right=True)
        ry += 66
        if name != "settings":
            divider(pg, ry)
    gradient_button(pg, INNER_X, ry + 16, INNER_W, 86, "浏览全部表")
    y += 420 + 22

    cy = card(pg, y, 388, "执行 SQL", "code", t["violet"])
    pg.rr([INNER_X, cy, INNER_X + INNER_W, cy + 104], 22, fill=LOG_BG)
    pg.text(INNER_X + 26, cy + 30, "SELECT * FROM users", 27, mono=True,
            color=LOG_TEXT, anchor="lm", max_w=INNER_W - 52)
    pg.text(INNER_X + 26, cy + 72, "LIMIT 20;", 27, mono=True,
            color=LOG_TEXT, anchor="lm")
    ry = reminder(pg, cy + 118, "修改数据前请先导出备份") + 12
    gradient_button(pg, INNER_X, ry, INNER_W, 86, "执行 SQL", "play")
    y += 388
    assert y <= CONTENT_BOTTOM, f"database 内容溢出 {y}"
    nav(pg, 2)

def page_domain(pg):
    t = pg.t
    header(pg, "域名", "让别人用网址打开你的站点")
    y = CONTENT_TOP
    cy = card(pg, y, 392, "域名与外网网址", "globe", t["teal"],
              badge_text="未开启", badge_color=t["warning"])
    ay = address_row(pg, cy, "外网", "开启外网后自动生成", h=74,
                     copy=False, muted_addr=True)
    ry = setting_row(pg, ay + 8, "外网状态", "未开启", h=62,
                     value_color=t["warning"])
    divider(pg, ry)
    ry = setting_row(pg, ry, "访问密码", "未设置", h=62, value_color=t["warning"])
    secondary_button(pg, INNER_X, ry + 14, 240, 80, "复制网址", "copy")
    gradient_button(pg, INNER_X + 256, ry + 14, INNER_W - 256, 80, "开启外网访问")
    y += 392 + 22

    cy = card(pg, y, 404, "免费网址", "share", t["blue"],
              badge_text="免费", badge_color=t["success"])
    pg.text(INNER_X, cy + 20, "不用买域名，自动生成 https 网址", 27,
            color=t["muted"], anchor="lm", max_w=INNER_W)
    ay = address_row(pg, cy + 48, "示例", "https://site29.example.net", h=74)
    gradient_button(pg, INNER_X, ay + 16, INNER_W, 86, "获取免费网址")
    button_row(pg, ay + 116, ["复制", "分享"], h=76)
    y += 404 + 22

    cy = card(pg, y, 396, "自定义域名", "gear", t["violet"],
              badge_text="待验证", badge_color=t["warning"])
    ay = address_row(pg, cy, "域名", "www.example.com", h=74, copy=False)
    ry = setting_row(pg, ay + 8, "DNS 解析状态", "待验证", h=62,
                     value_color=t["warning"])
    pg.text(INNER_X, ry + 18, "把域名 CNAME 解析到免费网址后点验证", 26,
            color=t["muted"], anchor="lm", max_w=INNER_W)
    gradient_button(pg, INNER_X, ry + 48, INNER_W, 86, "绑定域名")
    y += 396
    assert y <= CONTENT_BOTTOM, f"domain 内容溢出 {y}"
    nav(pg, 3)

def page_logs(pg):
    t = pg.t
    header(pg, "日志", "运行情况和问题排查")
    y = CONTENT_TOP
    cy = card(pg, y, 452, "运行日志", "list", t["teal"],
              badge_text="已停止", badge_color=t["danger"])
    pg.rr([INNER_X, cy, INNER_X + INNER_W, cy + 218], 22, fill=LOG_BG)
    logs = [("02:06:52", "数据库连接正常 (SQLite)", LOG_TEXT),
            ("02:06:55", "当前站点：29网课模板", LOG_TEXT),
            ("02:06:57", "Nginx 配置加载成功", LOG_TEXT),
            ("02:06:58", "PHP 8.3 已就绪", LOG_TEXT),
            ("02:07:11", "服务器已停止", hx("#FDA4AF"))]
    for i, (tm, msg, c) in enumerate(logs):
        ly = cy + 34 + i * 40
        pg.text(INNER_X + 24, ly, tm, 24, mono=True, color=LOG_TIME, anchor="lm")
        pg.text(INNER_X + 150, ly, msg, 25, color=c, anchor="lm",
                max_w=INNER_W - 174)
    by = cy + 234
    gradient_button(pg, INNER_X, by, INNER_W - 256, 80, "刷新日志", "refresh")
    secondary_button(pg, INNER_X + INNER_W - 240, by, 240, 80, "复制日志", "copy")
    y += 452 + 20

    cy = card(pg, y, 262, "外网通道诊断", "pulse", t["blue"],
              badge_text="未检测", badge_color=t["muted"])
    pg.text(INNER_X, cy + 20, "上次诊断：暂无记录", 27, color=t["muted"], anchor="lm")
    gradient_button(pg, INNER_X, cy + 48, INNER_W, 86, "开始诊断")
    y += 262 + 20

    cy = card(pg, y, 356, "日志设置", "gear", t["violet"])
    ry = cy
    for label, on in [("自动滚动到最新", True), ("保存日志文件", False)]:
        pg.text(INNER_X, ry + 33, label, 29, anchor="lm", max_w=400)
        switch(pg, INNER_X + INNER_W, ry + 33, on)
        ry += 66
        divider(pg, ry)
    ry = setting_row(pg, ry, "日志保留", "7 天", h=66)
    y += 356 + 20

    # 使用说明卡: 只有标题 + 说明按钮(长说明默认折叠)
    card(pg, y, 116, "使用说明", "book", t["teal"], header_only=True)
    y += 116
    assert y <= CONTENT_BOTTOM, f"logs 内容溢出 {y}"
    nav(pg, 4)

def page_tools(pg):
    t = pg.t
    header(pg, "工具", "数据库、PHP 与服务器引擎")
    y = CONTENT_TOP
    cy = card(pg, y, 268, "MariaDB", "database", t["teal"],
              badge_text="未启用", badge_color=t["muted"])
    pg.text(INNER_X, cy + 20, "MySQL 兼容数据库，需要时一键启用", 27,
            color=t["muted"], anchor="lm", max_w=INNER_W)
    gradient_button(pg, INNER_X, cy + 48, INNER_W, 86, "启用 MariaDB")
    y += 268 + 20

    cy = card(pg, y, 308, "PHP 版本", "code", t["blue"],
              badge_text="当前 8.3", badge_color=t["success"])
    ry = chips(pg, cy, ["7.4", "8.2", "8.3", "8.5"], selected=2)
    gradient_button(pg, INNER_X, ry + 16, INNER_W, 86, "应用 PHP 版本")
    y += 308 + 20

    cy = card(pg, y, 308, "服务器引擎", "server", t["violet"],
              badge_text="当前 Nginx", badge_color=t["success"])
    ry = chips(pg, cy, ["Nginx", "Apache", "lighttpd"], selected=0)
    gradient_button(pg, INNER_X, ry + 16, INNER_W, 86, "应用引擎设置")
    y += 308 + 20

    cy = card(pg, y, 300, "FTP 服务", "folder", t["teal"],
              badge_text="未开启", badge_color=t["muted"])
    ay = address_row(pg, cy, "地址", "ftp://192.168.1.8:2121", h=72)
    gradient_button(pg, INNER_X, ay + 16, INNER_W, 86, "开启 FTP 服务")
    y += 300
    assert y <= CONTENT_BOTTOM, f"tools 内容溢出 {y}"
    nav(pg, 5)

PAGES = [("server", page_server), ("sites", page_sites),
         ("database", page_database), ("domain", page_domain),
         ("logs", page_logs), ("tools", page_tools)]

def main():
    os.makedirs(OUT, exist_ok=True)
    print(f"字体: {FONT_REG} (index={IDX}) / {FONT_BOLD} (index={IDX_B}) / {FONT_MONO}")
    for name, fn in PAGES:
        for theme in ("dark", "light"):
            pg = Page(theme)
            fn(pg)
            path = os.path.join(OUT, f"ui-v21-{name}-{theme}.png")
            pg.img.save(path)
            print("saved", path, pg.img.size)
    pg = Page("dark")
    page_server(pg, expanded=True)
    path = os.path.join(OUT, "ui-v21-expanded-dark.png")
    pg.img.save(path)
    print("saved", path, pg.img.size)

if __name__ == "__main__":
    main()
