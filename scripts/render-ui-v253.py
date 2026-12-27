#!/usr/bin/env python3
"""手机服务器 APP v2.5.3 网站后台 + 看数据库渲染图（非真机截图）。

验证新增入口：简易首页「网站后台和数据」卡（进入网站后台/看数据库
+ 数据一句话说明）、「我的网站」每站后台/数据库按钮、数据库查看
（表列表中文名+条数）。沿用 v2.5 克制设计。
可重复运行: python3 scripts/render-ui-v253.py
输出: build/outputs/ui-v253-{home,my-sites,db-view}-{dark,light}.png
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


def header253(self, mode_label):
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
    self.text(vx + 58, 79, "v2.5.3", T_AUX, False, self.t["text"],
              anchor="mm")
    self.text(M + 104, 104, "三步把网站发给别人打开", T_AUX, False,
              self.t["muted"])
    bw = self.d.textlength(mode_label, font=v25.F(T_BODY)) + 44
    self.sec_btn(W - M - bw, 56, bw, mode_label)


Pg.header = header253


def outline_btn(pg, y, label):
    pg.rr([M, y, M + CW, y + 100], 24, fill=pg.t["card"],
          outline=pg.t["border"], width=3)
    pg.text(W // 2, y + 50, label, 30, True, pg.t["text"],
            anchor="mm", max_w=CW - 48)
    return y + 100


def home(theme):
    pg = Pg(theme)
    pg.header("高级功能")
    pg.rr([M, 176, M + CW, 176 + 230], 28, fill=pg.t["card"],
          outline=pg.t["border"])
    pg.dot(M + 36, 220, pg.t["ok"])
    pg.wrap(M + 68, 204, "「自动发卡商城」正在运行，别人可以用下面的网址打开。",
            32, pg.t["text"], max_w=CW - 132)
    pg.wrap(M + 32, 176 + 150,
            "✓ 选源码 zip   →   ✓ 点启动   →   3. 复制网址发给别人",
            T_AUX, pg.t["muted"], max_w=CW - 64)
    y = 176 + 230 + 24
    y = pg.big_btn(y, "复制网址，发给别人") + 16
    y = pg.wrap(M + 12, y,
                "把网址发给别人，对方用浏览器就能打开。这台手机要一直开机、联网。",
                T_AUX, pg.t["muted"], max_w=CW - 24) + 16
    y = outline_btn(pg, y, "上传新源码 zip") + 24
    # v2.5.3: admin + data card, always on easy home.
    top = y
    pg.card(y, 404, "网站后台和数据", help_toggle=False)
    yy = pg.wrap(M + 32, y + 92,
                 "这台手机里存着它的数据：文件 faka.sqlite3，348.0 KB，一共 37 张表。",
                 T_BODY, pg.t["muted"], max_w=CW - 64) + 8
    yy = pg.sec_row(yy, ["进入网站后台", "看数据库"], inset=32) + 16
    pg.wrap(M + 32, yy,
            "点「进入网站后台」会自己启动网站并打开后台登录页。"
            "入口不对时，长按这个按钮可以自己填。",
            T_AUX, pg.t["muted"], max_w=CW - 64)
    y = top + 404 + 24
    pg.card(y, 300, "网站网址", help_toggle=False)
    v25.addr_row(pg, y + 92,
                 "别人打开的网址（不在同一 Wi-Fi 也能打开）",
                 "https://calm-river-42.trycloudflare.com")
    pg.nav(EASY_NAV, 0)
    pg.save(f"ui-v253-home-{theme}.png")


def my_sites(theme):
    pg = Pg(theme)
    pg.header("高级功能")
    y = pg.big_btn(176, "上传源码 zip") + 16
    y = pg.wrap(M + 12, y, "选源码 zip 就行，剩下的 APP 自己配好。",
                T_AUX, pg.t["muted"], max_w=CW - 24) + 16
    top = y
    pg.card(y, 772, "我的网站", help_toggle=False)
    yy = y + 100
    sites = [("自动发卡商城", "可以正常打开", True),
             ("29网课模板", "可以正常打开", False)]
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
        # v2.5.3: per-site admin + data row.
        pg.sec_row(yy + 200, ["进入网站后台", "看数据库"], inset=32)
        yy += 336
        if name != sites[-1][0]:
            pg.d.line([(M + 32, yy - 24), (M + CW - 32, yy - 24)],
                      fill=pg.t["border"], width=2)
    y = top + 772 + 24
    pg.card(y, 292, "想自己调设置？", help_toggle=False)
    pg.wrap(M + 32, y + 92,
            "存数据的地方、固定网址、传文件、改代码都在高级功能里，"
            "不用也完全可以。", T_BODY, pg.t["muted"])
    pg.sec_btn(M + 32, y + 180, 300, "打开高级功能")
    pg.nav(EASY_NAV, 1)
    pg.save(f"ui-v253-my-sites-{theme}.png")


def db_view(theme):
    pg = Pg(theme)
    pg.header("高级功能")
    top = 176
    pg.card(top, 1120, "「自动发卡商城」的数据库", help_toggle=False)
    yy = pg.wrap(M + 32, top + 92,
                 "这台手机里存着它的数据：文件 faka.sqlite3，348.0 KB，"
                 "一共 37 张表。点表名看里面的内容，这里只能看、不能改。",
                 T_BODY, pg.t["muted"], max_w=CW - 64) + 16
    tables = [("用户（shop_users）", "3 条"),
              ("订单（shop_orders）", "5 条"),
              ("商品（shop_products）", "12 条"),
              ("卡密（shop_cards）", "40 条"),
              ("分类（shop_categories）", "4 条"),
              ("管理员（shop_admins）", "1 条"),
              ("优惠券（shop_coupons）", "2 条"),
              ("设置（shop_settings）", "26 条")]
    for name, count in tables:
        pg.rr([M + 32, yy, M + CW - 32, yy + 88], 20,
              fill=pg.t["card"], outline=pg.t["border"])
        pg.text(M + 56, yy + 44, name, T_BODY, False, pg.t["text"],
                anchor="lm", max_w=CW - 260)
        pg.text(M + CW - 56, yy + 44, "· " + count, T_BODY, False,
                pg.t["muted"], anchor="rm")
        yy += 104
    pg.nav(EASY_NAV, 0)
    pg.save(f"ui-v253-db-view-{theme}.png")


if __name__ == "__main__":
    os.makedirs(v25.OUT, exist_ok=True)
    for theme in ("light", "dark"):
        home(theme)
        my_sites(theme)
        db_view(theme)
