#!/usr/bin/env python3
"""手机服务器 APP v2.5 界面设计渲染图（非真机截图）。

克制专业工具风：中性灰阶底、单一低饱和主色、细边框卡片、
小字号严格层级、无渐变无发光、状态色只用小圆点。
简易三页（首页/我的网站/帮助）+ 高级六页（服务器/站点/数据库/
域名/日志/工具），深/浅色各一份。
可重复运行: python3 scripts/render-ui-v25.py
输出: build/outputs/ui-v25-{page}-{dark,light}.png
"""
import os, subprocess
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "build", "outputs")
W, H, M = 780, 1688, 32
CW = W - 2 * M

def find_font(cands, q):
    for p in cands:
        if os.path.exists(p):
            return p
    out = subprocess.run(["fc-list", q, "file"], capture_output=True,
                         text=True, timeout=10).stdout
    for line in out.splitlines():
        p = line.split(":")[0].strip()
        if os.path.exists(p):
            return p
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

def hx(s):
    return tuple(int(s[i:i + 2], 16) for i in (1, 3, 5))

# Mirrors core/UiPalette.java v2.5 exactly.
TH = {
    "light": dict(bg=hx("#F5F5F4"), card=hx("#FFFFFF"), inset=hx("#F0F0EF"),
                  border=hx("#DEDEDC"), text=hx("#1A1A1A"),
                  muted=hx("#5F6368"), primary=hx("#335C7D"),
                  accent=hx("#335C7D"), ok=hx("#2E7D4F"),
                  warn=hx("#9A6B1A"), bad=hx("#B03A3A"),
                  nav=hx("#FFFFFF"), logbg=hx("#1A1A1A"),
                  logtx=hx("#D8D8D8")),
    "dark": dict(bg=hx("#121212"), card=hx("#1C1C1E"), inset=hx("#262628"),
                 border=hx("#333335"), text=hx("#F2F2F2"),
                 muted=hx("#A8A8AD"), primary=hx("#335C7D"),
                 accent=hx("#8FB4D6"), ok=hx("#5FBF8F"),
                 warn=hx("#D9A441"), bad=hx("#E08A8A"),
                 nav=hx("#1C1C1E"), logbg=hx("#1A1A1A"),
                 logtx=hx("#D8D8D8")),
}

# Type scale at 2x: title 20sp, card 15.5, body 14, aux 12.5.
T_TITLE, T_CARD, T_BODY, T_AUX, T_NAV = 40, 31, 28, 25, 24

class Pg:
    def __init__(self, theme):
        self.t = TH[theme]
        self.img = Image.new("RGB", (W, H), self.t["bg"])
        self.d = ImageDraw.Draw(self.img, "RGBA")

    def text(self, x, y, s, size=T_BODY, bold=False, color=None,
             anchor="la", max_w=None):
        f = F(size, bold)
        if max_w is not None:
            w = self.d.textlength(s, font=f)
            assert w <= max_w + 1, f"文本超宽 {w:.0f}>{max_w}: {s!r}"
        self.d.text((x, y), s, font=f, fill=color or self.t["text"],
                    anchor=anchor)
        return self.d.textlength(s, font=f)

    def wrap(self, x, y, s, size=T_BODY, color=None, max_w=None, lh=1.45):
        max_w = max_w or (CW - 64)
        lines, cur = [], ""
        for ch in s:
            if ch == "\n":
                lines.append(cur); cur = ""; continue
            if self.d.textlength(cur + ch, font=F(size)) > max_w and cur:
                lines.append(cur); cur = ch
            else:
                cur += ch
        if cur:
            lines.append(cur)
        for ln in lines:
            self.text(x, y, ln, size, False, color or self.t["muted"],
                      max_w=max_w)
            y += int(size * lh)
        return y

    def rr(self, box, r, fill=None, outline=None, width=2):
        self.d.rounded_rectangle(box, radius=r, fill=fill,
                                 outline=outline, width=width)

    def card(self, y, h, title=None, help_toggle=True):
        self.rr([M, y, M + CW, y + h], 28, fill=self.t["card"],
                outline=self.t["border"])
        if title:
            self.text(M + 32, y + 26, title, T_CARD, True, max_w=CW - 220)
            if help_toggle:
                tw = self.d.textlength("说明", font=F(T_AUX))
                bx = M + CW - 32 - tw - 64
                self.rr([bx, y + 20, M + CW - 32, y + 68], 16,
                        fill=self.t["card"], outline=self.t["border"])
                self.text(bx + 18, y + 30, "说明", T_AUX, False,
                          self.t["muted"])
                cx = M + CW - 56
                self.d.line([(cx - 9, y + 38), (cx, y + 48), (cx + 9, y + 38)],
                            fill=self.t["muted"], width=4)
        return y + h

    def big_btn(self, y, label):
        self.rr([M, y, M + CW, y + 100], 24, fill=self.t["primary"])
        self.text(W // 2, y + 50, label, 30, True, (255, 255, 255),
                  anchor="mm", max_w=CW - 48)
        return y + 100

    def sec_btn(self, x, y, w, label):
        self.rr([x, y, x + w, y + 88], 20, fill=self.t["card"],
                outline=self.t["border"])
        self.text(x + w // 2, y + 44, label, T_BODY, False,
                  self.t["text"], anchor="mm", max_w=w - 24)
        return y + 88

    def sec_row(self, y, labels, inset=0):
        n = len(labels)
        gap = 16
        total = CW - 2 * inset
        w = (total - gap * (n - 1)) // n
        for i, lb in enumerate(labels):
            self.sec_btn(M + inset + i * (w + gap), y, w, lb)
        return y + 88

    def header(self, mode_label):
        # small primary logo tile
        self.rr([M, 48, M + 80, 128], 20, fill=self.t["primary"])
        for i, yy in enumerate((68, 94)):
            self.rr([M + 16, yy, M + 64, yy + 18], 5, fill=(255, 255, 255))
            self.d.ellipse([M + 22, yy + 5, M + 30, yy + 13],
                           fill=self.t["primary"])
            self.d.rectangle([M + 36, yy + 7, M + 56, yy + 11],
                             fill=self.t["primary"])
        self.text(M + 104, 52, "手机服务器", T_TITLE, True)
        tw = self.d.textlength("手机服务器", font=F(T_TITLE, True))
        vx = M + 104 + tw + 16
        self.rr([vx, 58, vx + 104, 100], 21, fill=self.t["inset"],
                outline=self.t["border"])
        self.text(vx + 52, 79, "v2.5.0", T_AUX, False, self.t["text"],
                  anchor="mm")
        self.text(M + 104, 104, "三步把网站发给别人打开", T_AUX, False,
                  self.t["muted"])
        bw = self.d.textlength(mode_label, font=F(T_BODY)) + 44
        self.sec_btn(W - M - bw, 56, bw, mode_label)

    def nav(self, labels, sel):
        y = H - 128
        self.d.rectangle([0, y, W, H], fill=self.t["nav"])
        self.d.line([(0, y), (W, y)], fill=self.t["border"], width=2)
        n = len(labels)
        iw = W / n
        for i, lb in enumerate(labels):
            cx = iw * i + iw / 2
            if i == sel:
                self.rr([cx - 56, y + 16, cx + 56, y + 112], 20,
                        fill=self.t["inset"])
            col = self.t["accent"] if i == sel else self.t["muted"]
            self.nav_glyph(lb, cx, y + 45, col)
            self.text(cx, y + 74, lb, T_NAV, i == sel, col, anchor="ma")

    def nav_glyph(self, label, cx, cy, col):
        d = self.d
        if label in ("服务器", "首页"):
            d.rounded_rectangle([cx - 17, cy - 15, cx + 17, cy - 2],
                                radius=5, outline=col, width=4)
            d.rounded_rectangle([cx - 17, cy + 3, cx + 17, cy + 16],
                                radius=5, outline=col, width=4)
            d.ellipse([cx - 11, cy - 11, cx - 5, cy - 5], fill=col)
            d.ellipse([cx - 11, cy + 7, cx - 5, cy + 13], fill=col)
        elif label in ("站点", "我的网站"):
            d.ellipse([cx - 16, cy - 16, cx + 16, cy + 16],
                      outline=col, width=4)
            d.line([(cx - 16, cy), (cx + 16, cy)], fill=col, width=3)
            d.ellipse([cx - 7, cy - 16, cx + 7, cy + 16],
                      outline=col, width=3)
        elif label == "数据库":
            d.ellipse([cx - 16, cy - 16, cx + 16, cy - 4],
                      outline=col, width=4)
            d.line([(cx - 16, cy - 10), (cx - 16, cy + 10)], fill=col, width=4)
            d.line([(cx + 16, cy - 10), (cx + 16, cy + 10)], fill=col, width=4)
            d.arc([cx - 16, cy + 4, cx + 16, cy + 16], 0, 180, fill=col, width=4)
        elif label == "域名":
            d.line([(cx - 6, cy + 6), (cx + 6, cy - 6)], fill=col, width=4)
            d.arc([cx - 2, cy - 17, cx + 17, cy + 2], -60, 160, fill=col, width=4)
            d.arc([cx - 17, cy - 2, cx + 2, cy + 17], 120, 340, fill=col, width=4)
        elif label == "日志":
            d.rounded_rectangle([cx - 13, cy - 17, cx + 13, cy + 17],
                                radius=4, outline=col, width=4)
            for dy in (-7, 0, 7):
                d.line([(cx - 7, cy + dy), (cx + 7, cy + dy)], fill=col, width=3)
        elif label == "工具":
            d.polygon([(cx + 3, cy - 17), (cx - 10, cy + 3), (cx - 1, cy + 3),
                       (cx - 3, cy + 17), (cx + 11, cy - 4), (cx + 1, cy - 4)],
                      outline=col, width=4)
        else:  # 帮助
            d.ellipse([cx - 16, cy - 16, cx + 16, cy + 16],
                      outline=col, width=4)
            self.text(cx, cy, "?", 30, True, col, anchor="mm")

    def dot(self, x, y, color):
        self.d.ellipse([x, y, x + 16, y + 16], fill=color)

    def save(self, name):
        path = os.path.join(OUT, name)
        self.img.save(path)
        print("saved", path)

EASY_NAV = ["首页", "我的网站", "帮助"]
ADV_NAV = ["服务器", "站点", "数据库", "域名", "日志", "工具"]

def status_card(pg, y, status, sub, dot_color, chip=None):
    h = 196 if sub else 150
    pg.rr([M, y, M + CW, y + h], 28, fill=pg.t["card"],
          outline=pg.t["border"])
    pg.dot(M + 36, y + 44, dot_color)
    pg.text(M + 68, y + 30, status, 34, True, max_w=CW - 320)
    if chip:
        tw = pg.d.textlength(chip, font=F(T_AUX)) + 36
        bx = M + CW - 32 - tw
        pg.rr([bx, y + 28, M + CW - 32, y + 72], 22, fill=pg.t["inset"],
              outline=pg.t["border"])
        pg.text(bx + tw / 2, y + 50, chip, T_AUX, False, pg.t["text"],
                anchor="mm")
    if sub:
        pg.wrap(M + 32, y + 96, sub, T_AUX, pg.t["muted"], max_w=CW - 64)
    return y + h

def addr_row(pg, y, caption, url):
    pg.text(M + 32, y, caption, T_AUX, False, pg.t["muted"])
    y += 40
    pg.rr([M + 32, y, M + CW - 32, y + 76], 20, fill=pg.t["inset"],
          outline=pg.t["border"])
    pg.text(M + 56, y + 38, url, 27, False, pg.t["text"], anchor="lm",
            max_w=CW - 112)
    return y + 76

def home(theme):
    pg = Pg(theme); pg.header("高级功能")
    y = status_card(pg, 176, "「我的网站」正在运行",
                    "1. 选源码   →   2. 点启动   →   ✓ 3. 复制网址",
                    pg.t["ok"]) + 24
    y = pg.big_btn(y, "复制网址，发给别人") + 20
    pg.wrap(M + 12, y, "别人不用连同一个 Wi-Fi 也能打开这个网址。",
            T_AUX, pg.t["muted"], max_w=CW - 24)
    y += 64
    top = y
    pg.card(y, 440, "网站网址", help_toggle=False)
    yy = addr_row(pg, y + 92, "别人打开的网址（不在同一 Wi-Fi 也能打开）",
                  "https://calm-river-42.trycloudflare.com")
    # QR placeholder: white frame, neutral modules
    qx, qy, qs = W // 2 - 90, yy + 24, 180
    pg.rr([qx - 16, qy - 16, qx + qs + 16, qy + qs + 16], 24,
          fill=(255, 255, 255), outline=pg.t["border"])
    import random
    random.seed(7)
    cell = qs // 21
    for r in range(21):
        for c in range(21):
            corner = (r < 7 and c < 7) or (r < 7 and c > 13) or (r > 13 and c < 7)
            if corner:
                on = r in (0, 6) or c in (0, 6) or (2 <= r <= 4 and 2 <= c <= 4) \
                    if c < 7 and r < 7 else random.random() < 0.5
            else:
                on = random.random() < 0.42
            if on:
                pg.d.rectangle([qx + c * cell, qy + r * cell,
                                qx + (c + 1) * cell - 1,
                                qy + (r + 1) * cell - 1], fill=(0, 0, 0))
    y = top + 440 + 24
    y = pg.sec_row(y, ["复制网址", "发给别人", "自己先看看"]) + 20
    y = pg.sec_row(y, ["打不开？检查一下", "停止网站"]) + 24
    pg.card(y, 320, "想自己调设置？", help_toggle=False)
    pg.wrap(M + 32, y + 92, "存数据的地方、固定网址、传文件、改代码都在高级功能里，不用也完全可以。",
            T_BODY, pg.t["muted"])
    pg.sec_btn(M + 32, y + 204, 300, "打开高级功能")
    pg.nav(EASY_NAV, 0)
    pg.save(f"ui-v25-home-{theme}.png")

def my_sites(theme):
    pg = Pg(theme); pg.header("高级功能")
    y = pg.big_btn(176, "放一个新网站进来（选源码 zip）") + 24
    pg.card(y, 470, "我的网站")
    yy = y + 100
    for name, meta, cur in [
            ("29网课模板", "608 个文件 · 16.0 MB · 可直接运行", True),
            ("示例站点", "12 个文件 · 0.4 MB · 可直接运行", False),
            ("roncoo-education", "904 个文件 · 39.0 MB · 可直接运行", False)]:
        pg.d.ellipse([M + 32, yy + 6, M + 72, yy + 46],
                     outline=pg.t["accent"] if cur else pg.t["muted"], width=4)
        pg.text(M + 88, yy, name, 30, True, max_w=CW - 320)
        if cur:
            tw = pg.d.textlength("当前", font=F(T_AUX)) + 36
            bx = M + CW - 32 - tw
            pg.rr([bx, yy, M + CW - 32, yy + 44], 22, fill=pg.t["inset"],
                  outline=pg.t["border"])
            pg.text(bx + tw / 2, yy + 22, "当前", T_AUX, False,
                    pg.t["text"], anchor="mm")
        pg.text(M + 88, yy + 48, meta, T_AUX, False, pg.t["muted"])
        yy += 116
        if name != "roncoo-education":
            pg.d.line([(M + 32, yy - 14), (M + CW - 32, yy - 14)],
                      fill=pg.t["border"], width=2)
    y += 470 + 24
    pg.card(y, 320, "换新源码", help_toggle=False)
    pg.wrap(M + 32, y + 92, "重新放源码会覆盖网站文件，但保留数据和数据库，不用怕丢。",
            T_BODY, pg.t["muted"])
    pg.sec_btn(M + 32, y + 204, 300, "选择源码 zip")
    pg.nav(EASY_NAV, 1)
    pg.save(f"ui-v25-my-sites-{theme}.png")

def help_page(theme):
    pg = Pg(theme); pg.header("高级功能")
    y = 176
    pg.card(y, 150, "遇到问题先看这里", help_toggle=False)
    pg.wrap(M + 32, y + 92, "点开问题看答案，还不行就截图发给帮你的人。",
            T_BODY, pg.t["muted"])
    y += 174
    qs = ["网址打不开怎么办？", "别人打不开，只有我能打开？",
          "打开是空白页？", "忘记网站后台密码？",
          "手机要一直开着吗？费电吗？", "网址为什么变了？"]
    for q in qs:
        pg.card(y, 104, None, help_toggle=False)
        pg.text(M + 32, y + 52, q, T_BODY, False, pg.t["text"],
                anchor="lm", max_w=CW - 140)
        pg.d.line([(M + CW - 66, y + 44), (M + CW - 54, y + 58),
                   (M + CW - 42, y + 44)], fill=pg.t["muted"], width=4)
        y += 124
    pg.nav(EASY_NAV, 2)
    pg.save(f"ui-v25-help-{theme}.png")

def server(theme):
    pg = Pg(theme); pg.header("简易模式")
    y = 176
    pg.rr([M, y, M + CW, y + 300], 28, fill=pg.t["card"],
          outline=pg.t["border"])
    pg.dot(M + 36, y + 44, pg.t["ok"])
    pg.text(M + 68, y + 30, "运行中", 36, True)
    chip = "同一 Wi-Fi + 别人也能打开"
    tw = pg.d.textlength(chip, font=F(T_AUX)) + 36
    bx = M + CW - 32 - tw
    pg.rr([bx, y + 28, M + CW - 32, y + 72], 22, fill=pg.t["inset"],
          outline=pg.t["border"])
    pg.text(bx + tw / 2, y + 50, chip, T_AUX, False, pg.t["text"],
            anchor="mm")
    pg.text(M + 32, y + 100, "当前站点：29网课模板（PHP 网站，608 个文件）",
            T_AUX, False, pg.t["muted"], max_w=CW - 64)
    stats = [("02:14:36", "运行时长"), ("1,248", "访问次数"),
             ("86.4 MB", "已发送")]
    sw = (CW - 64 - 32) // 3
    for i, (v, c) in enumerate(stats):
        x = M + 32 + i * (sw + 16)
        pg.rr([x, y + 156, x + sw, y + 268], 20, fill=pg.t["inset"])
        pg.text(x + sw // 2, y + 186, v, 32, True, pg.t["text"],
                anchor="ma")
        pg.text(x + sw // 2, y + 228, c, T_AUX - 2, False,
                pg.t["muted"], anchor="ma")
    y += 324
    y = pg.big_btn(y, "停止网站") + 20
    y = pg.big_btn(y, "放一个新网站进来（选源码 zip）") + 24
    pg.card(y, 430, "网站网址")
    yy = addr_row(pg, y + 92, "这台手机自己打开的网址",
                  "http://127.0.0.1:8080/")
    yy = addr_row(pg, yy + 24, "同一 Wi-Fi 的人打开的网址",
                  "http://192.168.1.10:8080/")
    y += 454
    y = pg.sec_row(y, ["复制网址", "自己先看看", "重新启动"]) + 24
    pg.card(y, 330, "让别人也能打开（不用同一 Wi-Fi）")
    pg.dot(M + 36, y + 112, pg.t["ok"])
    pg.text(M + 68, y + 98, "已开启", 30, True)
    pg.text(M + 32, y + 152, "开启前建议设置访问密码。", T_AUX, False,
            pg.t["muted"])
    yy = addr_row(pg, y + 196, "别人打开的网址",
                  "https://calm-river-42.trycloudflare.com")
    pg.nav(ADV_NAV, 0)
    pg.save(f"ui-v25-server-{theme}.png")

def sites(theme):
    pg = Pg(theme); pg.header("简易模式")
    y = pg.big_btn(176, "放一个新网站进来（选源码 zip）") + 24
    pg.card(y, 430, "我的站点")
    yy = y + 100
    for name, meta, cur in [
            ("29网课模板 · PHP", "608 个文件 · 16.0 MB · 可直接运行", True),
            ("roncoo-education · Java", "904 个文件 · 39.0 MB · 可直接运行", False)]:
        pg.d.ellipse([M + 32, yy + 6, M + 72, yy + 46],
                     outline=pg.t["accent"] if cur else pg.t["muted"], width=4)
        pg.text(M + 88, yy, name, 30, True, max_w=CW - 320)
        if cur:
            tw = pg.d.textlength("当前", font=F(T_AUX)) + 36
            bx = M + CW - 32 - tw
            pg.rr([bx, yy, M + CW - 32, yy + 44], 22, fill=pg.t["inset"],
                  outline=pg.t["border"])
            pg.text(bx + tw / 2, yy + 22, "当前", T_AUX, False,
                    pg.t["text"], anchor="mm")
        pg.text(M + 88, yy + 48, meta, T_AUX, False, pg.t["muted"])
        yy += 116
    pg.sec_row(y + 330, ["设为当前", "换新源码", "删除"], inset=32)
    y += 454
    pg.card(y, 520, "这个网站的设置")
    yy = y + 100
    for label, val in [("站点名称", "29网课模板"),
                       ("首页文件（留空自动找）", "index.php"),
                       ("自定义 404 页面文件", "")]:
        pg.text(M + 32, yy, label, T_AUX, False, pg.t["muted"])
        pg.rr([M + 32, yy + 40, M + CW - 32, yy + 116], 20,
              fill=pg.t["inset"], outline=pg.t["border"])
        if val:
            pg.text(M + 56, yy + 78, val, 29, False, pg.t["text"],
                    anchor="lm")
        yy += 140
    y += 544
    y = pg.big_btn(y, "保存站点设置") + 24
    pg.card(y, 220, "PHP 设置")
    pg.wrap(M + 32, y + 92, "版本 8.3 · 内存 256M · 上传上限 32M · 进程池开",
            T_BODY, pg.t["muted"])
    pg.sec_btn(M + 32, y + 140, 280, "打开 PHP 设置")
    pg.nav(ADV_NAV, 1)
    pg.save(f"ui-v25-sites-{theme}.png")

def database(theme):
    pg = Pg(theme); pg.header("简易模式")
    y = 176
    pg.card(y, 300, "数据库（网站存数据的地方）")
    pg.dot(M + 36, y + 112, pg.t["ok"])
    pg.text(M + 68, y + 98, "MariaDB 运行中", 30, True)
    pg.wrap(M + 32, y + 156, "只监听本机 127.0.0.1:3306，网站自动连接，不用填。",
            T_AUX, pg.t["muted"])
    pg.sec_row(y + 212, ["停止数据库", "一键建库建用户"], inset=32)
    y += 324
    pg.card(y, 560, "数据表")
    yy = y + 100
    for name, rows in [("qingka_wangke_user", "1,024 行"),
                       ("qingka_wangke_order", "3,512 行"),
                       ("qingka_wangke_goods", "128 行"),
                       ("qingka_wangke_config", "36 行")]:
        pg.text(M + 32, yy, name, 27, False, pg.t["text"], max_w=CW - 260)
        pg.text(M + CW - 32, yy, rows, T_AUX, False, pg.t["muted"],
                anchor="ra")
        yy += 72
        pg.d.line([(M + 32, yy - 16), (M + CW - 32, yy - 16)],
                  fill=pg.t["border"], width=2)
    pg.sec_row(y + 460, ["看数据", "执行 SQL", "备份"], inset=32)
    y += 584
    pg.card(y, 260, "SQLite 文件")
    pg.wrap(M + 32, y + 92, "confing/site.db · 12 张表 · 可直接看和改",
            T_BODY, pg.t["muted"])
    pg.sec_btn(M + 32, y + 164, 280, "打开浏览")
    pg.nav(ADV_NAV, 2)
    pg.save(f"ui-v25-database-{theme}.png")

def domain(theme):
    pg = Pg(theme); pg.header("简易模式")
    y = 176
    pg.card(y, 430, "固定网址（域名）与临时网址")
    # segmented control
    seg_y = y + 100
    half = (CW - 64 - 16) // 2
    pg.rr([M + 32, seg_y, M + 32 + half, seg_y + 84], 20,
          fill=pg.t["primary"])
    pg.text(M + 32 + half // 2, seg_y + 42, "没有域名", T_BODY, True,
            (255, 255, 255), anchor="mm")
    pg.rr([M + 48 + half, seg_y, M + CW - 32, seg_y + 84], 20,
          fill=pg.t["card"], outline=pg.t["border"])
    pg.text(M + 48 + half + half // 2, seg_y + 42, "我有域名", T_BODY,
            False, pg.t["text"], anchor="mm")
    pg.wrap(M + 32, seg_y + 116,
            "开启后自动生成临时网址，重启会变；有域名可配成固定网址。",
            T_AUX, pg.t["muted"])
    pg.sec_row(y + 304, ["开启并生成网址", "复制网址"], inset=32)
    y += 454
    pg.card(y, 430, "当前网址")
    yy = addr_row(pg, y + 92, "别人打开的网址",
                  "https://calm-river-42.trycloudflare.com")
    pg.wrap(M + 32, yy + 28, "通道：Pinggy · 还剩约 48 分钟，到期自动换新网址。",
            T_AUX, pg.t["muted"])
    pg.sec_row(y + 330, ["分享", "二维码", "检查连接"], inset=32)
    y += 454
    pg.card(y, 260, "域名设置")
    pg.wrap(M + 32, y + 92, "填域名和 Token 后网址固定不变。",
            T_BODY, pg.t["muted"])
    pg.sec_btn(M + 32, y + 164, 300, "填写域名和 Token")
    pg.nav(ADV_NAV, 3)
    pg.save(f"ui-v25-domain-{theme}.png")

def logs(theme):
    pg = Pg(theme); pg.header("简易模式")
    y = 176
    pg.card(y, 760, "运行记录（日志）")
    pg.rr([M + 32, y + 92, M + CW - 32, y + 620], 24, fill=pg.t["logbg"])
    lines = [
        "10:24:11  服务器已启动 http://127.0.0.1:8080/",
        "10:24:13  PHP 进程池就绪（4 个进程）",
        "10:24:15  MariaDB 已启动 127.0.0.1:3306",
        "10:25:02  GET / 200 · 2,490 B · 18ms",
        "10:25:03  GET /index/index 302 · 0 B",
        "10:25:04  GET /index/login 200 · 10,198 B",
        "10:26:40  外网已开启（Pinggy）",
        "10:31:18  GET /api.php?action=bootstrap 200",
        "10:32:55  定时任务已执行：清理过期订单",
    ]
    yy = y + 124
    for ln in lines:
        pg.text(M + 56, yy, ln, 24, False, pg.t["logtx"], max_w=CW - 112)
        yy += 52
    pg.sec_row(y + 648, ["刷新记录", "清空记录"], inset=32)
    y += 784
    pg.card(y, 240, "使用说明")
    pg.wrap(M + 32, y + 92,
            "访问记录、外网开关、错误原因都在这里。密码和 Token 不会写进日志。",
            T_BODY, pg.t["muted"])
    pg.nav(ADV_NAV, 4)
    pg.save(f"ui-v25-logs-{theme}.png")

def tools(theme):
    pg = Pg(theme); pg.header("简易模式")
    y = 176
    items = [
        ("服务器引擎", "自研引擎（默认）· 可切 Nginx / Apache / Lighttpd"),
        ("Java 网站", "JDK 17 · Maven · 多服务自动启动"),
        ("传文件（FTP）", "未开启 · 默认关，开启后用 FileZilla 连接"),
        ("代码编辑器", "改站点文件，保存前自动备份"),
        ("Composer", "一键安装 PHP 依赖"),
        ("邮件（SMTP）", "未配置 · PHP mail() 打通"),
        ("Web 管理界面", "只限本机打开，需令牌登录"),
    ]
    for title, desc in items:
        pg.card(y, 150, title)
        pg.text(M + 32, y + 92, desc, T_AUX, False, pg.t["muted"],
                max_w=CW - 64)
        y += 174
    pg.nav(ADV_NAV, 5)
    pg.save(f"ui-v25-tools-{theme}.png")

if __name__ == "__main__":
    os.makedirs(OUT, exist_ok=True)
    for theme in ("light", "dark"):
        home(theme); my_sites(theme); help_page(theme)
        server(theme); sites(theme); database(theme)
        domain(theme); logs(theme); tools(theme)
