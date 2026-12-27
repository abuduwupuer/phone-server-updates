# 外网访问（不用同一个 Wi-Fi）

## v1.5 起：多通道自动尝试（免账号）

此前只有 Cloudflare Quick Tunnel 一条通道，用户真机（中国大陆 5G、
开过 VPN）一次都没成功。v1.5 改为依次自动尝试 5 个免账号免费通道，
哪个先拿到网址就用哪个；界面显示「正在尝试第 N/5 个通道」，成功显示
通道名与网址时限，全部失败逐通道汇总中文原因。外网开启失败**不会**
停掉本地服务器，本地/局域网访问照常。

| 顺序 | 通道 | 方式 | 网址形式 | 时限/限制 |
|---|---|---|---|---|
| 1 | Pinggy | SSH 反向隧道 `free.pinggy.io:443` | `https://….a.free.pinggy.link` 等 | 免费约 60 分钟，到期自动换新网址；访客首次打开可能要过一次确认页 |
| 2 | localhost.run | SSH 反向隧道 `localhost.run:22`（`nokey`） | `https://….lhr.life` | 网址重启/重连会变；官方对免费通道限速 |
| 3 | Serveo | SSH 反向隧道 `serveo.net:443` | `https://….serveousercontent.com` | 匿名约 10 分钟，到期自动换新网址 |
| 4 | Cloudflare | Quick Tunnel（cloudflared，http2 + 强制 IPv4） | `https://随机词.trycloudflare.com` | 网址重启会变；大陆网络常连不上其 API/边缘 |
| 5 | bore | 自研 bore 协议客户端连 `bore.pub:7835` | `http://bore.pub:随机端口/` | **http 不是 https**（内容不加密），仅兜底；网址重启会变 |

每通道独立超时（SSH/Cloudflare 30–35 秒、bore 20 秒）。通道到期或断开后
自动从头整链重试换新网址（最多 3 次，间隔递增）；用户手动关闭、停止
服务器、切换域名模式都会立即断开当前通道（代次校验防关不掉）。

SSH 通道实现：JSch（mwiede fork 2.28.10，BSD 风格许可随 APK 打包在
`assets/licenses/jsch-LICENSE.txt`，工程 `third_party/jsch/`，构建时校验
SHA-256）。每次连接生成一次性内存密钥，不发送任何真实凭据（Pinggy 用
官方 `auth` 用户名 + 任意密码，localhost.run 用 `nokey`，Serveo 匿名）。
三家服务器主机密钥（RSA）均固定校验（pinning，localhost.run 与 Serveo
指纹已与官网公布值核对一致）；密钥不符直接拒绝该通道并尝试下一个，
不会弹窗卡住用户。bore 客户端按官方开源协议自研（空字节分隔 JSON 帧）。

cloudflared 失败模式处理：强制 `--protocol http2`（避开 QUIC/UDP 被封）、
`--edge-ip-version 4`（避开 IPv6 路由问题）、启动时清除
HTTP(S)_PROXY/ALL_PROXY 等代理环境变量、原始日志写入运行日志并中文化
（DNS 解析失败、API 不可达、超时分别说明）。

⚠️ **验证边界（如实记录）**：开发沙箱拦截一切直连 TCP/SSH（连 Java
回环套接字都被拦截返回假数据），无法在本环境端到端拿到任一通道的
真实网址。已做的是：核对各服务官网当前用法/时限/网址形式/主机密钥
指纹；HTTPS 探活各官网（Pinggy/localhost.run/Serveo 均 200，
api.trycloudflare.com 根路径 403 属预期，bore.pub 官网超时）；
协议帧与 URL 提取单元测试；APK 编译/签名/打包校验。
**真机是否成功以用户手机为准**；若全部失败，界面会逐通道列出原因，
请截图失败汇总与日志页反馈。

## Cloudflare 通道细节（原方案，现为第 4 通道/自有域名模式）

**Cloudflare Tunnel 的 Quick Tunnel（免费、免账号）**，通过内置的
`cloudflared` 客户端建立一条从手机主动连出去的加密通道，
Cloudflare 给出一个临时的 `https://随机词.trycloudflare.com` 网址，
任何人在任何网络打开这个网址，流量经 Cloudflare 转发到你手机上的本地服务器。
自有域名模式仍只走 Cloudflare 命名隧道（见 `docs/DOMAIN.md`）。

为什么保留它：

- 不需要公网 IP、不需要路由器端口转发、不需要注册账号或域名；
- 访客看到的是 HTTPS 网址；
- 手机换网络（Wi-Fi/流量）后重新开启即可生成新网址。

## cloudflared 组件来源与许可

- 版本：cloudflared **2026.12.2**（官方最新版，2026-12-17 发布）。
- 官方发布包校验：从 GitHub 官方仓库 `cloudflare/cloudflared` 下载的
  `cloudflared-linux-arm64` / `cloudflared-linux-amd64`，
  SHA-256 与 GitHub Release 公布的 digest 一致
  （arm64：`4dcab96c…d947`，amd64：`758796d8…51c2`）。
- APK 里打包的不是直接改名的 Linux 二进制，而是用官方源码
  （tag `2026.12.2`，源码包 SHA-256 `e3d378cd…a4a`）以
  `GOOS=android GOARCH=arm64` 交叉编译的版本，原因：
  Android 的 DNS/系统目录与普通 Linux 不同，Android 目标构建更可靠；
  产物是 PIE 可执行文件，解释器为 `/system/bin/linker64`，
  大小约 29MB（APK 内压缩后约 9.8MB）。
  构建工具 Go 1.27.5（go.dev 官方包，SHA-256 已校验）。
  本地构建产物 SHA-256：`39903a63…cdb`（重新构建会因 BuildTime 不同而变化）。
- 许可：cloudflared 使用 **Apache License 2.0**，许可全文随 APK 打包在
  `assets/licenses/cloudflared-LICENSE.txt`，工程里也在
  `third_party/cloudflared/LICENSE`。分发时请保留该声明。

## Android 上怎么执行内置组件

Android 10+ 的 W^X/SELinux 规则不允许执行 APP 私有目录里下载/解压出的文件，
原生代码必须放在 `nativeLibraryDir`。因此：

- 组件以 `lib/arm64-v8a/libcloudflared.so` 形式打包进 APK；
- `AndroidManifest.xml` 设置 `android:extractNativeLibs="true"`，
  安装时系统把它解压到 `nativeLibraryDir`；
- APP 从 `getApplicationInfo().nativeLibraryDir + "/libcloudflared.so"` 启动它，
  并设置 `HOME`/`TMPDIR` 到 APP 私有目录（cloudflared 需要可写目录）。
- 目前只打包 arm64-v8a（绝大多数现代安卓手机）；32 位或 x86 设备会看到
  中文提示“没有外网通道组件”，局域网功能不受影响。

⚠️ **未真机验证**：以上是 Android 官方机制的标准做法，但不同品牌系统的
后台/执行限制可能不同。若真机上开启失败，APP 会显示大白话原因并把通道日志
写进运行日志，请截图反馈。

## 用户怎么用

1. 先启动服务器（或直接点「开启外网访问」，APP 会自动先启动服务器）。
2. 点「🌍 开启外网访问」，看完风险提示后确认。没设访问密码时，
   APP 会强烈建议先设置（也可以选择不设直接开启）。
3. 状态变成「已开启」后，卡片里会出现外网网址和通道名/时限；
   点「复制外网地址」或「分享外网地址」发给任何人。
4. 对方在任何网络打开网址即可访问。通知栏也会显示外网网址，
   并有「关闭外网」按钮。
5. 点「关闭外网访问」或停止服务器，通道进程会被清理，外网网址立即失效。

## 安全与限制（重要）

- **网址是公开的**：任何知道网址的人都能打开。强烈建议设置访问密码；
  不要放支付、重要账号等敏感业务。
- 现有保护在外网模式下同样有效：`.env`、`.git`、`.sql`、数据库、密钥等
  敏感文件默认不对外；PHP 源码永不下发；目录列表默认关闭。
- **免费网址每次重启都会变**（关掉再开、通道自动重试成功后也可能变），
  没有在线/速度保证，可能被限流。正式长期使用请用云服务器 + 自己域名
  （或 Cloudflare 命名隧道，需要账号和域名，本版未做）。
- 手机必须一直开机、联网；休眠、断网、没电、被系统杀后台都会让网站停。
  长期运行建议插电并处理电池优化；流量走手机网络，注意流量消耗。
- 通道进程意外退出时 APP 会自动重试最多 3 次，仍失败会显示中文原因，
  原始通道日志保留在运行日志里。
- 开机自启恢复服务器时，若上次外网是开着的，会一并恢复外网访问
  （网址会是新的）。

## 验证情况

- 桌面 JVM 核心测试 37 项全部通过（含新增隧道 URL 解析、
  `api.trycloudflare.com` 误报拦截、命令行构建、错误信息中文化）。
- 用官方 amd64 版 cloudflared 在本开发环境实测 Quick Tunnel：
  本地静态服务器可达，但沙箱出网被代理拦截，
  `api.trycloudflare.com` 的 TLS 连接失败（`tls: first record does not
  look like a TLS handshake`），**未能在本环境验证外网 URL 端到端可达**。
  这是开发沙箱的网络限制，不代表手机上不行；真机验证是下一步关键项。
