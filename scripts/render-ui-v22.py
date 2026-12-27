#!/usr/bin/env python3
"""手机服务器 APP v2.2 简易模式设计渲染图（非真机截图）
三页（首页/我的网站/帮助）x 深/浅色 + 首页向导三状态（深色）。
可重复运行: python3 scripts/render-ui-v22.py
输出: build/outputs/ui-v22-{home,sites,help}-{dark,light}.png
      build/outputs/ui-v22-wizard-step{1,2,3}-dark.png
"""
import os, subprocess
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "build", "outputs")
W, H, M = 780, 1688, 36
CW = W - 2 * M

def find_font(cands, q):
    for p in cands:
        if os.path.exists(p): return p
    out = subprocess.run(["fc-list", q, "file"], capture_output=True,
                         text=True, timeout=10).stdout
    for line in out.splitlines():
        p = line.split(":")[0].strip()
        if os.path.exists(p): return p
    raise SystemExit("找不到中文字体")

REG = find_font(["/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
                 "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc"],
                ":lang=zh:family=Noto Sans CJK SC")
BOLD = find_font(["/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc",
                  "/usr/share/fonts/truetype/noto/NotoSansCJK-Bold.ttc"],
                 ":lang=zh:family=Noto Sans CJK SC:style=Bold")
IDX = 2 if REG.endswith(".ttc") else 0
_cache = {}
def F(size, bold=False):
    k = (size, bold)
    if k not in _cache:
        _cache[k] = ImageFont.truetype(BOLD if bold else REG, size, index=IDX)
    return _cache[k]

def hx(s): return tuple(int(s[i:i+2], 16) for i in (1, 3, 5))
TH = {
 "dark": dict(bg1=hx("#070B16"), bg2=hx("#0D1730"), card=hx("#121E36"),
   border=hx("#24365E"), text=hx("#F2F6FF"), muted=hx("#A9BCDD"),
   inset=hx("#0A1326"), sec=hx("#1A2A4A"), secb=hx("#2C4470"),
   sect=hx("#DCE8FF"), blue=hx("#38BDF8"), green=hx("#34D399"),
   warn=hx("#FBBF24"), nav=hx("#0A1224")),
 "light": dict(bg1=hx("#EAF0FA"), bg2=hx("#F7FAFF"), card=hx("#FFFFFF"),
   border=hx("#D9E4F5"), text=hx("#0E1B30"), muted=hx("#47597A"),
   inset=hx("#EEF3FB"), sec=hx("#EDF3FC"), secb=hx("#D3E0F2"),
   sect=hx("#1E3A5F"), blue=hx("#0369A1"), green=hx("#047857"),
   warn=hx("#B45309"), nav=hx("#FFFFFF")),
}
def mix(a, b, t): return tuple(round(a[i] + (b[i]-a[i])*t) for i in range(3))

class Pg:
    def __init__(self, theme):
        self.t = TH[theme]
        img = Image.new("RGB", (W, H), self.t["bg1"])
        d = ImageDraw.Draw(img)
        for y in range(H):
            d.line([(0, y), (W, y)], fill=mix(self.t["bg1"], self.t["bg2"], y/H))
        glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        gd = ImageDraw.Draw(glow)
        gd.ellipse([W-420, -260, W+160, 320], fill=(45, 212, 191, 42))
        gd.ellipse([-300, 220, 180, 700], fill=(167, 139, 250, 36))
        self.img = Image.alpha_composite(
            img.convert("RGBA"), glow.filter(ImageFilter.GaussianBlur(90))
        ).convert("RGB")
        self.d = ImageDraw.Draw(self.img, "RGBA")
    def text(self, x, y, s, size=29, bold=False, color=None, anchor="la", max_w=None):
        f = F(size, bold)
        if max_w is not None:
            w = self.d.textlength(s, font=f)
            assert w <= max_w + 1, f"文本超宽 {w:.0f}>{max_w}: {s!r}"
        self.d.text((x, y), s, font=f, fill=color or self.t["text"], anchor=anchor)
        return self.d.textlength(s, font=f)
    def wrap(self, x, y, s, size=28, color=None, max_w=None, lh=1.45, bold=False):
        max_w = max_w or (CW - 72)
        lines, cur = [], ""
        for ch in s:
            if ch == "\n":
                lines.append(cur); cur = ""; continue
            if self.d.textlength(cur + ch, font=F(size, bold)) > max_w and cur:
                lines.append(cur); cur = ch
            else:
                cur += ch
        if cur: lines.append(cur)
        for ln in lines:
            self.text(x, y, ln, size, bold, color or self.t["muted"], max_w=max_w)
            y += int(size * lh)
        return y
    def rr(self, box, r, fill=None, outline=None, width=2):
        self.d.rounded_rectangle(box, radius=r, fill=fill, outline=outline, width=width)
    def card(self, y, h, title=None):
        self.rr([M, y, M+CW, y+h], 40, fill=self.t["card"], outline=self.t["border"])
        if title:
            self.text(M+36, y+30, title, 31, True, max_w=CW-72)
        return y + h
    def big_btn(self, y, label, color=hx("#1565C0")):
        self.rr([M, y, M+CW, y+104], 36, fill=color)
        self.text(W//2, y+52, label, 34, True, (255, 255, 255),
                  anchor="mm", max_w=CW-40)
        return y + 104
    def sec_btn(self, x, y, w, label):
        self.rr([x, y, x+w, y+84], 30, fill=self.t["sec"], outline=self.t["secb"])
        self.text(x+w//2, y+42, label, 27, False, self.t["sect"],
                  anchor="mm", max_w=w-24)
    def header(self):
        self.rr([M, 56, M+96, 152], 30, fill=hx("#1565C0"))
        # server glyph
        for dy in (82, 116):
            self.rr([M+22, dy, M+74, dy+22], 8, outline=(255,255,255), width=4)
            self.d.ellipse([M+30, dy+7, M+38, dy+15], fill=(255,255,255))
        self.text(M+120, 62, "手机服务器", 44, True, max_w=300)
        self.rr([M+344, 70, M+466, 118], 24, fill=self.t["sec"], outline=self.t["secb"])
        self.text(M+405, 94, "v2.2.0", 25, True, self.t["blue"], anchor="mm")
        self.text(M+120, 122, "三步把网站发给别人打开", 26, False, self.t["muted"])
        self.sec_btn(W-M-168, 66, 168, "高级功能")
    def nav(self, sel):
        y = H - 156
        self.rr([M, y, M+CW, y+124], 44, fill=self.t["nav"], outline=self.t["border"])
        labels = ["首页", "我的网站", "帮助"]
        iw = CW / 3
        ix = M + iw * sel + iw/2
        self.rr([ix-92, y+14, ix+92, y+110], 36, fill=hx("#1565C0"))
        for i, lb in enumerate(labels):
            cx = M + iw*i + iw/2
            col = (255,255,255) if i == sel else self.t["muted"]
            if i == 0:
                for dy in (-26, 2):
                    self.rr([cx-24, y+42+dy, cx+24, y+62+dy], 7, outline=col, width=4)
            elif i == 1:
                self.d.ellipse([cx-24, y+18, cx+24, y+66], outline=col, width=4)
                self.d.line([(cx-24, y+42), (cx+24, y+42)], fill=col, width=3)
            else:
                self.d.line([(cx-20, y+30), (cx-6, y+54), (cx+22, y+20)],
                            fill=col, width=6, joint="curve")
            self.text(cx, y+94, lb, 25, i == sel, col, anchor="mm")
    def save(self, name):
        os.makedirs(OUT, exist_ok=True)
        self.img.save(os.path.join(OUT, name))
        print(name)

def hero(pg, y, status, steps, dot):
    # gradient-ish hero
    grad = Image.new("RGB", (CW, 196))
    gd = ImageDraw.Draw(grad)
    for i in range(196):
        gd.line([(0, i), (CW, i)], fill=mix(hx("#0F766E"), hx("#6D28D9"), i/196))
    mask = Image.new("L", (CW, 196), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, CW, 196], radius=44, fill=255)
    pg.img.paste(grad, (M, y), mask)
    pg.d = ImageDraw.Draw(pg.img, "RGBA")
    # repaint interior gradient clipped by rounded rect approximation:
    pg.d.ellipse([M+36, y+44, M+62, y+70], fill=dot)
    pg.wrap(M+84, y+34, status, 34, (255,255,255), max_w=CW-130, lh=1.3, bold=True)
    pg.text(M+36, y+140, steps, 27, False, (235,245,255), max_w=CW-72)
    return y + 196

def home(theme, state):
    pg = Pg(theme); pg.header()
    data = {
      1: ("还没放网站进来，先选你的源码 zip。",
          "1. 选源码 zip   →   2. 点启动   →   3. 复制网址发给别人",
          pg.t["warn"], "第 1 步：选择源码 zip",
          "选好以后 APP 会自己解压、自己配好，你什么都不用填。"),
      2: ("「我的网站」已经放好了，还没启动。",
          "✓ 选源码 zip   →   2. 点启动   →   3. 复制网址发给别人",
          pg.t["warn"], "第 2 步：启动网站",
          "点一下就能打开网站，不用填任何设置。"),
      3: ("「我的网站」正在运行，别人可以用下面的网址打开。",
          "✓ 选源码 zip   →   ✓ 点启动   →   3. 复制网址发给别人",
          pg.t["green"], "复制网址，发给别人",
          "把网址发给别人，对方用浏览器就能打开。这台手机要一直开机、联网。"),
    }[state]
    y = hero(pg, 196, data[0], data[1], data[2]) + 28
    y = pg.big_btn(y, data[3]) + 22
    y = pg.wrap(M+10, y, data[4], 27, max_w=CW-20) + 18
    if state == 3:
        y2 = pg.card(y, 470, "网站网址")
        pg.text(M+36, y+92, "别人打开的网址（不在同一 Wi-Fi 也能打开）",
                25, False, pg.t["muted"], max_w=CW-72)
        pg.rr([M+36, y+140, M+CW-36, y+216], 24, fill=pg.t["inset"],
              outline=pg.t["border"])
        pg.text(M+56, y+178, "https://calm-river-42.trycloudflare.com",
                26, True, pg.t["blue"], anchor="lm", max_w=CW-112)
        # QR placeholder blocks
        qx, qy, qs = W//2-84, y+240, 168
        pg.rr([qx-10, qy-10, qx+qs+10, qy+qs+10], 16, fill=(255,255,255))
        import random; random.seed(7)
        cell = qs//12
        for r in range(12):
            for c in range(12):
                if random.random() < 0.45:
                    pg.d.rectangle([qx+c*cell, qy+r*cell,
                                    qx+(c+1)*cell-2, qy+(r+1)*cell-2],
                                   fill=(10,16,32))
        y = y2 + 24
        bw = (CW - 32)//3
        for i, lb in enumerate(["复制网址", "发给别人", "自己先看看"]):
            pg.sec_btn(M + i*(bw+16), y, bw, lb)
        y += 108
    bw = (CW - 16)//2
    pg.sec_btn(M, y, bw, "打不开？检查一下")
    pg.sec_btn(M+bw+16, y, bw, "停止网站")
    y += 112
    if state != 3:
        pg.card(y, 264, "想自己调设置？")
        pg.wrap(M+36, y+92, "存数据的地方、固定网址、传文件、改代码这些都在高级功能里，不用也完全可以。",
                27, max_w=CW-72)
        pg.sec_btn(M+36, y+168, 240, "打开高级功能")
    pg.nav(0)
    return pg

def sites(theme):
    pg = Pg(theme); pg.header()
    y = pg.big_btn(196, "放一个新网站进来", hx("#2E7D32")) + 20
    y = pg.wrap(M+10, y, "选源码 zip 就行，剩下的 APP 自己配好。", 27,
                max_w=CW-20) + 20
    pg.card(y, 560, "我的网站")
    yy = y + 104
    for name, cur in [("我的网站", True), ("示例网站", False)]:
        pg.rr([M+36, yy, M+CW-36, yy+196], 36, fill=pg.t["inset"],
              outline=pg.t["border"])
        pg.text(M+64, yy+28, name, 31, True, max_w=360)
        if cur:
            pg.rr([M+CW-220, yy+24, M+CW-64, yy+74], 25,
                  fill=mix(pg.t["card"], pg.t["green"], 0.18))
            pg.text(M+CW-142, yy+49, "正在用这个", 24, True,
                    pg.t["green"], anchor="mm")
        pg.text(M+64, yy+84, "可以正常打开", 25, False, pg.t["muted"])
        bw = (CW-72-32)//3
        for i, lb in enumerate(["正在用这个" if cur else "用这个网站",
                                "换新源码", "删除"]):
            pg.sec_btn(M+36+i*(bw+16), yy+124, bw, lb)
        yy += 224
    pg.nav(1)
    return pg

def help_page(theme):
    pg = Pg(theme); pg.header()
    y = 196
    pg.card(y, 240, "第一次用？")
    pg.wrap(M+36, y+92, "三步：选源码 zip、点启动、复制网址发给别人。", 28,
            max_w=CW-72)
    pg.sec_btn(M+36, y+152, 300, "再看一遍新手引导")
    y += 268
    qs = ["网址打不开怎么办？", "我能打开，别人打不开？", "网站打开是空白的？",
          "忘记网站后台密码了？", "手机要一直开着吗？", "费电吗？会不会很烫？",
          "网址为什么每次都不一样？"]
    pg.card(y, 104 + len(qs)*104, "常见问题")
    yy = y + 100
    for q in qs:
        pg.sec_btn(M+36, yy, CW-72, "")
        pg.text(M+64, yy+42, q, 28, False, pg.t["sect"], anchor="lm",
                max_w=CW-180)
        pg.d.line([(M+CW-80, yy+34), (M+CW-64, yy+50), (M+CW-48, yy+34)],
                  fill=pg.t["muted"], width=4, joint="curve")
        yy += 104
    pg.nav(2)
    return pg

if __name__ == "__main__":
    for theme in ("dark", "light"):
        home(theme, 3).save(f"ui-v22-home-{theme}.png")
        sites(theme).save(f"ui-v22-sites-{theme}.png")
        help_page(theme).save(f"ui-v22-help-{theme}.png")
    for st in (1, 2, 3):
        home("dark", st).save(f"ui-v22-wizard-step{st}-dark.png")
