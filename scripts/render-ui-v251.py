#!/usr/bin/env python3
"""手机服务器 APP v2.5.1 简易模式上传入口渲染图（非真机截图）。

验证修复：简易首页无站点/有站点未启动/运行中三状态都有常驻
「上传源码 zip / 上传新源码 zip」入口；「我的网站」页顶部同样
常驻。沿用 v2.5 克制设计（中性灰阶、单主色、细边框）。
可重复运行: python3 scripts/render-ui-v251.py
输出: build/outputs/ui-v251-{home-empty,home-stopped,home-running,my-sites}-{dark,light}.png
"""
import importlib.util
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
spec = importlib.util.spec_from_file_location(
    "v25", os.path.join(ROOT, "scripts", "render-ui-v25.py"))
v25 = importlib.util.module_from_spec(spec)
spec.loader.exec_module(v25)

Pg, M, W, H, CW = v25.Pg, v25.M, v25.W, v25.H, v25.CW
T_BODY, T_AUX, T_TITLE = v25.T_BODY, v25.T_AUX, v25.T_TITLE
EASY_NAV = v25.EASY_NAV


def header251(self, mode_label):
    self.rr([M, 48, M + 80, 128], 20, fill=self.t["primary"])
    for yy in (68, 94):
        self.rr([M + 16, yy, M + 64, yy + 18], 5, fill=(255, 255, 255))
        self.d.ellipse([M + 22, yy + 5, M + 30, yy + 13],
                       fill=self.t["primary"])
        self.d.rectangle([M + 36, yy + 7, M + 56, yy + 11],
                         fill=self.t["primary"])
    self.text(M + 104, 52, "手机服务器", T_TITLE, True)
    tw = self.d.textlength("手机服务器", font=v25.F(T_TITLE, True))
    vx = M + 104 + tw + 16
    self.rr([vx, 58, vx + 116, 100], 21, fill=self.t["inset"],
            outline=self.t["border"])
    self.text(vx + 58, 79, "v2.5.1", T_AUX, False, self.t["text"],
              anchor="mm")
    self.text(M + 104, 104, "三步把网站发给别人打开", T_AUX, False,
              self.t["muted"])
    bw = self.d.textlength(mode_label, font=v25.F(T_BODY)) + 44
    self.sec_btn(W - M - bw, 56, bw, mode_label)


Pg.header = header251


def outline_btn(pg, y, label):
    """Persistent upload entry: full-width secondary, hairline."""
    pg.rr([M, y, M + CW, y + 100], 24, fill=pg.t["card"],
          outline=pg.t["border"], width=3)
    pg.text(W // 2, y + 50, label, 30, True, pg.t["text"],
            anchor="mm", max_w=CW - 48)
    return y + 100


def home(theme, state):
    pg = Pg(theme)
    pg.header("高级功能")
    if state == "empty":
        status, steps, dot = ("还没放网站进来，先选你的源码 zip。",
                              "1. 选源码 zip   →   2. 点启动   →   "
                              "3. 复制网址发给别人", pg.t["warn"])
        primary = "第 1 步：选择源码 zip"
        hint = "选好以后 APP 会自己解压、自己配好，你什么都不用填。"
        upload = "上传源码 zip"
    elif state == "stopped":
        status, steps, dot = ("「29网课模板」已经放好了，还没启动。",
                              "✓ 选源码 zip   →   2. 点启动   →   "
                              "3. 复制网址发给别人", pg.t["warn"])
        primary = "第 2 步：启动网站"
        hint = "点一下就能打开网站，不用填任何设置。"
        upload = "上传新源码 zip"
    else:
        status, steps, dot = ("「29网课模板」正在运行，别人可以用下面的网址打开。",
                              "✓ 选源码 zip   →   ✓ 点启动   →   "
                              "3. 复制网址发给别人", pg.t["ok"])
        primary = "复制网址，发给别人"
        hint = "把网址发给别人，对方用浏览器就能打开。这台手机要一直开机、联网。"
        upload = "上传新源码 zip"
    # Status card with wrapping status sentence (real TextView wraps).
    pg.rr([M, 176, M + CW, 176 + 230], 28, fill=pg.t["card"],
          outline=pg.t["border"])
    pg.dot(M + 36, 220, dot)
    pg.wrap(M + 68, 204, status, 32, pg.t["text"], max_w=CW - 132)
    pg.wrap(M + 32, 176 + 150, steps, T_AUX, pg.t["muted"],
            max_w=CW - 64)
    y = 176 + 230 + 24
    y = pg.big_btn(y, primary) + 16
    y = pg.wrap(M + 12, y, hint, T_AUX, pg.t["muted"],
                max_w=CW - 24) + 16
    # The fix: upload entry is always here, whatever the step.
    y = outline_btn(pg, y, upload) + 24
    if state == "running":
        top = y
        pg.card(y, 300, "网站网址", help_toggle=False)
        v25.addr_row(pg, y + 92,
                     "别人打开的网址（不在同一 Wi-Fi 也能打开）",
                     "https://calm-river-42.trycloudflare.com")
        pg.sec_row(y + 212, ["复制网址", "发给别人", "自己先看看"],
                   inset=32)
        y = top + 324
        y = pg.sec_row(y, ["打不开？检查一下", "停止网站"]) + 24
    pg.card(y, 292, "想自己调设置？", help_toggle=False)
    pg.wrap(M + 32, y + 92,
            "存数据的地方、固定网址、传文件、改代码都在高级功能里，"
            "不用也完全可以。", T_BODY, pg.t["muted"])
    pg.sec_btn(M + 32, y + 180, 300, "打开高级功能")
    pg.nav(EASY_NAV, 0)
    pg.save(f"ui-v251-home-{state}-{theme}.png")


def my_sites(theme):
    pg = Pg(theme)
    pg.header("高级功能")
    y = pg.big_btn(176, "上传源码 zip") + 16
    y = pg.wrap(M + 12, y, "选源码 zip 就行，剩下的 APP 自己配好。",
                T_AUX, pg.t["muted"], max_w=CW - 24) + 16
    top = y
    pg.card(y, 584, "我的网站")
    yy = y + 100
    sites = [("29网课模板", "可以正常打开", True),
             ("roncoo-education", "可以正常打开", False)]
    for name, meta, cur in sites:
        pg.text(M + 32, yy, name, 30, True, max_w=CW - 320)
        if cur:
            tw = pg.d.textlength("正在用这个", font=v25.F(T_AUX)) + 36
            bx = M + CW - 32 - tw
            pg.rr([bx, yy, M + CW - 32, yy + 44], 22,
                  fill=pg.t["inset"], outline=pg.t["border"])
            pg.text(bx + tw / 2, yy + 22, "正在用这个", T_AUX, False,
                    pg.t["text"], anchor="mm")
        pg.text(M + 32, yy + 48, meta, T_AUX, False, pg.t["muted"])
        pg.sec_row(yy + 96,
                   ["正在用这个" if cur else "用这个网站",
                    "换新源码", "删除"], inset=32)
        yy += 232
        if name != sites[-1][0]:
            pg.d.line([(M + 32, yy - 24), (M + CW - 32, yy - 24)],
                      fill=pg.t["border"], width=2)
    y = top + 608
    pg.card(y, 292, "想自己调设置？", help_toggle=False)
    pg.wrap(M + 32, y + 92,
            "存数据的地方、固定网址、传文件、改代码都在高级功能里，"
            "不用也完全可以。", T_BODY, pg.t["muted"])
    pg.sec_btn(M + 32, y + 180, 300, "打开高级功能")
    pg.nav(EASY_NAV, 1)
    pg.save(f"ui-v251-my-sites-{theme}.png")


if __name__ == "__main__":
    os.makedirs(v25.OUT, exist_ok=True)
    for theme in ("light", "dark"):
        home(theme, "empty")
        home(theme, "stopped")
        home(theme, "running")
        my_sites(theme)
