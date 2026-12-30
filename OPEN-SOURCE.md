# Phone Server 开源说明（MIT）

本仓库公开 **Phone Server 手机版** 和 **电脑版** 两个独立程序，MIT 许可证，见 [LICENSE](LICENSE)。功能总览和区别对比见 [README.md](README.md)。

## 先分清：下载哪个文件？

| 你的设备 | 下载文件 | 说明 |
| --- | --- | --- |
| 安卓手机 | `phone-server-debug.apk` | 手机版安装包，装到安卓手机上用 |
| Windows 64 位电脑 | `PhoneServer-Windows.exe` | 电脑版程序，双击运行，不用安装 |
| 看手机版源码 | `phone-server-source-v4.2.7.zip` | Android 源码包 |
| 看电脑版源码 | `phone-server-windows-source-v2.4.0.zip` 或仓库 `windows/` 目录 | Go 源码 |

电脑版最新版 exe 和源码在 [windows-v2.4.0](https://github.com/abuduwupuer/phone-server-updates/releases/tag/windows-v2.4.0) 预发布里。四个文件都在 [open-source-2026-12-30](https://github.com/abuduwupuer/phone-server-updates/releases/tag/open-source-2026-12-30) 预发布里。手机版最新正式版 APK 也在 [Releases](https://github.com/abuduwupuer/phone-server-updates/releases) 的最新版本（如 v4.2.7）里；那里的 `manifest.json` 是 APP 自动更新清单，普通用户不用下载。

## 手机版（Android）v4.2.7

网站跑在安卓手机里，适合只有手机、想在手机上开网站/商城的人。

功能：

- 上传源码 `.zip` 自动部署，多网站切换，点启动即可打开。
- 内置多版本 PHP + MariaDB，支持常见 PHP 网站、静态网站和 Java 项目。
- 自动生成外网网址，别人不用连同一 Wi-Fi 也能访问；支持绑定固定域名（Cloudflare 代理，地址栏不变、保持登录状态）。
- 上传自己的微信/支付宝收款码，顾客付款后监听到账通知自动确认订单（如自动发卡），含待人工处理与失败重试。
- 整站备份恢复；换手机打包搬家（设密码加密）或同一 Wi-Fi 扫码直传，全部数据和设置带走。
- 玻璃拟态界面（深色/浅色/跟随系统）、工作台状态总览、监控统计、可选应用锁与指纹解锁、无广告、无强制注册。
- APP 内更新，覆盖安装不要卸载，以免丢失网站数据。

源码说明：源码包排除签名文件、密钥、令牌、模板数据库与大型预置二进制，不能单独复现官方 APK；官方 APK 以 Release 文件为准。

## 电脑版（Windows）v2.4.0

网站跑在 Windows 电脑里，单文件程序，适合有电脑的人。

功能：

- 上传源码 `.zip` 自动部署，多网站同时运行，提供本机网址和局域网网址。
- PHP 网站：电脑装了 PHP 或程序旁有 `php` 文件夹时自动运行；没装 PHP 时静态网站可跑并有提示。
- SQLite 随网站文件走；检测到 MariaDB/MySQL 时可一键启停。
- 可开启免费外网通道生成外网网址；可填域名 + Cloudflare 令牌同步域名解析。
- 可上传微信/支付宝收款码供顾客扫码；电脑收不到到账通知，**没有**付款自动确认，需要自动确认请用手机版。
- 单站备份下载；全部数据设密码加密导出/导入恢复；可设管理密码和网站访问密码。
- 数据保存在程序旁的 `PhoneServerData` 文件夹。
- 玻璃界面加流动光晕背景；「设置」页可切换界面语言（中文 / English / 日本語），也可改深浅、颜色主题、流动动画开关和速度，立即生效并记住。功能旁边不放表情符号。

源码说明：电脑版源码在仓库 `windows/` 目录（`main.go`、`ui.go`、`go.mod`、`使用说明.txt`），仅用 Go 标准库。

## 分支与目录

- `main`：README、开源说明、许可证，以及手机版自动更新清单 `manifest.json`、`ad.json` 和电脑版源码 `windows/`。
- `dev`：手机版开发源码同步。

## 安全提醒

- 仓库和源码包不包含任何签名密钥、令牌或个人数据；你自己的域名令牌、收款密钥、备份和搬家包请像保管密码一样保管，不要公开分享。
- 搬家包和整站备份包含全部网站数据，导出时建议设置密码加密。
