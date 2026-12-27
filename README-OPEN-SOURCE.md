# 手机服务器（Phone Server）— 开源说明

把一台安卓手机变成一台小服务器：上传网站源码 `.zip`，APP 自动解压、识别、部署，
一键启动后，同一 Wi-Fi 下的设备用浏览器打开局域网地址就能访问；开启「外网访问」
后会生成外网网址，任何人在任何网络都能打开。也可以配置自己的域名，得到固定网址。

本项目以 **MIT 许可证**开源（见 `LICENSE`，版权人 abuduwupuer）。MIT 只覆盖本项目
自有代码；APK 内打包的第三方原生组件（PHP、MariaDB、OpenJDK 等）各自保留原许可证，
分发 APK 前请看下方「原生组件来源与许可」一节。

> 状态说明：这是一份开源准备文档。源码包里不含大体积原生预编译组件，
> 完整复现官方 APK 需要先按「构建」一节补齐这些组件。

## 功能清单

- **一键部署**：上传源码 `.zip` 自动解压、识别类型、建库、写配置；多站点管理、
  切换、换源码保数据、备份与恢复、文件管理。
- **PHP 站点**：内置多版本 PHP（7.3 / 7.4 / 8.2 / 8.3 / 8.5，每站点可选，
  老版本有安全提示），含 OPcache、常用扩展与 Composer。
- **数据库**：内置 MariaDB 10.11（MySQL 兼容，只监听本机），APP 内建库建用户、
  导入 `.sql`、浏览与修改站点数据库（SQLite / MySQL）；root 密码加密保存。
- **服务器引擎**：自研引擎、Nginx、Lighttpd、Apache 可切换，自动生成配置、
  校验失败自动回退；伪静态规则、PHP 设置、高级配置编辑。
- **Java 项目**：内置 OpenJDK 17、Maven、Valkey（Redis 兼容），可运行
  Spring Boot 等 Java 项目，多服务项目可依次自动启动。
- **外网访问**：免账号免费通道多条自动尝试（localhost.run、Cloudflare Quick
  Tunnel、Pinggy、Serveo、bore 等），测速选最快、断线自动换通道；
  也可填自己的 Cloudflare Tunnel Token + 域名用固定网址。
- **收款系统**：上传微信 / 支付宝个人收款码同步到站点，监听到账通知、
  按唯一尾数金额自动确认订单 / 充值（风险见免责声明）。
- **工具**：FTP 服务器、代码编辑器、邮件发送（msmtp）、Web 管理后台、
  定时任务、运行日志、稳定运行检查（电池白名单 / 自启动 / 通知等引导）。
- **新手向导**：一步一题带小白完成上传源码、开外网、配收款、备份。
- **应用内更新**：从发布者仓库拉取更新清单，下载后校验 SHA-256、包名、
  签名一致才安装。
- **服务器工作台**：访问次数、收款、延迟、存储、内存、电量等真实指标。
- **自有广告位**：首页与「我的」页横幅，内容由发布者仓库的 `ad.json` 控制
  （见「赚钱方式」）。

界面为简体中文、面向小白：底部四页（首页 / 网站 / 工具 / 我的），
说明文字默认收起、点开才展开。

## 架构

- **纯 Java、无 Gradle**：不用 Kotlin、不用 AndroidX，界面用代码动态构建的
  原生 View。构建只靠 JDK + Android SDK build-tools 的 `aapt2` / `d8` /
  `zipalign` / `apksigner`（见 `scripts/build-apk.sh`）。
- **`core` 纯逻辑层**：`app/src/main/java/com/phoneserver/app/core/` 下的类
  不依赖 Android API（站点识别、隧道选择、PHP/数据库配置生成、收款匹配、
  更新校验、广告解析等），可以在桌面 JVM 上直接跑单元测试（`tests/`）。
  Android 相关的界面与服务在 `core` 之外的同包目录。
- **原生组件以 `.so` 形式打包**：PHP、MariaDB、Nginx、cloudflared 等
  arm64 可执行文件改名为 `lib*.so` 放进 `jniLibs/arm64-v8a/`，安装时由系统
  解压到 `nativeLibraryDir` 再执行——这是现代 Android（W^X / SELinux）下
  APP 内运行自带程序的标准做法。
- **敏感信息加密保存**：站点密码、域名 Token、数据库密码等经 Android
  Keystore 加密后存本地，不写明文、不上传。
- **仅 arm64**：`minSdk 26`、`targetSdk 35`，原生组件只有 arm64-v8a 一份。

目录结构：

```
app/src/main/java/com/phoneserver/app/        界面与 Android 服务
app/src/main/java/com/phoneserver/app/core/   纯逻辑层（可桌面测试）
app/src/main/res/                             图标、主题等资源
app/src/main/assets/licenses/                 第三方组件许可证文本
tests/                                        桌面 JVM 测试
scripts/                                      构建 / 测试 / 发版脚本
docs/                                         各子系统设计文档
```

## 构建

### 需要的工具

- JDK 17（桌面版；`test-core.sh` 与构建都用它，Java 源码按 11 编译；
  重新制作内置 JDK 运行时也要求宿主 JDK 为 17 以便用 `jlink`）。
- Android SDK：`platforms/android-35` 与 `build-tools/35.0.0`。
- `zip`、`sha256sum` 等常规命令行工具；交叉编译原生组件另需 Android NDK。

脚本默认从 `~/workspace/toolchains/` 找工具链，可用环境变量覆盖：
`JAVA_HOME`、`ANDROID_HOME`、`TOOLCHAINS`。

### 跑测试（不需要 Android SDK）

先运行不依赖第三方 JAR 的安全回归测试：

```bash
bash scripts/test-hardening.sh
```

该测试覆盖收款金额解析的整数溢出、异常格式和去重窗口边界。
完整核心测试仍使用：

```bash
bash scripts/test-core.sh
```

编译 `core` 纯逻辑层 + `tests/` 四个测试类并在桌面 JVM 运行。
注意：脚本需要 `third_party/zxing/core-3.5.3.jar`（ZXing，Apache-2.0），
源码包未包含该 jar，请从 Maven Central 下载同版本放入该路径。

### 打 APK

```bash
bash scripts/build-apk.sh
```

产物为 `build/outputs/phone-server-debug.apk`，用本地自动生成的 debug
keystore 签名（`build/debug.keystore`，口令为 Android 通用 debug 口令）。
**正式发布请换自己的签名 keystore，并把 keystore 放在仓库之外妥善保管**——
签名一旦更换，已装用户无法覆盖升级。

构建脚本会对每个原生组件和第三方 jar 做 SHA-256 校验，缺文件或校验不符
会直接报错停下。源码包不含下列大体积预编译组件，构建前需自行补齐：

| 缺失路径 | 内容 | 获取 / 编译方式 |
|---|---|---|
| `app/src/main/jniLibs/arm64-v8a/libphp*.so`、`libopcache*.so` | PHP 7.3/7.4/8.2/8.3/8.5 php-cgi + OPcache | PHP 8.3 可用 `scripts/build-php-android.sh` 从 php.net 官方源码 + Android NDK 交叉编译（源码包需预先放到脚本约定的目录）；其余版本同法换版本号编译，暂无一键脚本 |
| `libmariadb*.so`、`libnginx.so`、`liblighttpd.so`、`libhttpd.so`、`libmsmtp.so`、`libvalkey.so` | MariaDB、三大引擎、邮件、缓存 | 均由对应官方源码 + NDK 交叉编译后改名 `.so`；暂无一键脚本，需按各项目官方文档自行编译 |
| `libcloudflared.so` | Cloudflare Tunnel 客户端 | 官方开源项目，Go 交叉编译为 android/arm64 后改名 |
| `app/src/main/assets/jdk/openjdk17-android-arm64.tar.xz` | 内置 OpenJDK 17 运行时 | `bash scripts/fetch-openjdk-android.sh`（从 Termux 官方仓库下载 .deb 并 `jlink` 裁剪，产物在 `third_party/openjdk-android/`，再拷入 `assets/jdk/`） |
| `app/src/main/assets/tools/` | Composer、Maven | 从各自官网下载官方发行包（composer.phar、Maven 二进制包） |
| `app/src/main/assets/mariadb-share/` | MariaDB 初始化 SQL 与错误消息文件 | 从 MariaDB 官方发行包的 `share/mysql/` 取 |
| `app/src/main/assets/engines/` | Nginx/Lighttpd/Apache 配置模板与 mime.types | 模板为本项目自有文件（仅 92 KB，含 `{{PHP_TOKEN}}` 等占位符，无密钥），建议公开仓库直接包含；mime.types 来自 Apache 官方 |
| `app/src/main/assets/templates/` | 内置发卡商城模板 zip | 本项目站点模板；公开前需先做脱敏重制（全新数据库、每装随机密钥、强制改管理员密码），未脱敏版本不随源码包分发 |
| `third_party/zxing/`、`third_party/jsch/`、`third_party/xz/` | ZXing 3.5.3、JSch 2.28.10、XZ for Java 1.13 | 从 Maven Central 下载对应版本 jar |

### 原生组件来源与许可

全部组件许可证文本随 APK 打包在 `app/src/main/assets/licenses/`。要点：

- PHP（PHP License）、Nginx / Lighttpd（BSD）、Apache httpd（Apache-2.0）、
  cloudflared / ZXing（Apache-2.0）、JSch（BSD 风格）、XZ for Java（公有领域）、
  Valkey（BSD-3）、Composer（MIT）、Maven（Apache-2.0）。
- **MariaDB 为 GPLv2、msmtp 为 GPLv3、OpenJDK 为 GPLv2 + Classpath 例外**：
  分发包含它们的 APK 时，需遵守对应许可证（保留许可证文本、提供或指明
  对应源码获取方式等）。本项目 MIT 许可证不改变这些组件自身的许可证。
- 本项目自有代码（Java 源码、脚本、文档）为 MIT；项目名称与图标不在
  MIT 授权范围内，二次分发请改名换图标，避免冒充官方版。

### APK 为什么这么大

官方 APK 约 135 MB：五个 PHP 版本（每个约 25–35 MB）、MariaDB 全套工具、
cloudflared（约 29 MB）、内置 JDK 17 压缩包（约 25 MB）都在包内，
这样装完即用、不用联网下载运行时。源码本身只有几 MB。

## 赚钱方式

开源不等于不能赚钱，以下是本项目已用或可用的方式（收益与合规责任自负）：

1. **自有广告位（已内置）**：APP 首页与「我的」页各有一个横幅位，内容从
   发布者自己仓库的 `ad.json` 拉取（标题、文案、图片、跳转链接、联系方式），
   改 `ad.json` 即换广告，APP 内有展示 / 点击计数。可以招租给商家、
   推自己的商品或站点模板，收款走自己的微信 / 支付宝，不经任何联盟抽成。
   注意：MIT 开源后别人可以 fork 并去掉广告位，广告价值取决于你官方版的
   用户量；`ad.json` 地址写在代码里，fork 者应改成自己的。
2. **高级版 / 付费功能（规划）**：例如固定域名托管、自动备份到云端、
   多站点上限、去广告等做成付费解锁。需注意：开源代码里放的付费校验
   容易被绕过，真正能收费的是服务器侧服务（域名中继、云备份空间等），
   纯本地功能更适合靠「官方版便利 + 持续更新」收费。
3. **模板 / 站点包付费**：卖现成的商城、发卡、网课等站点模板包，
   用户上传 zip 一键部署；也可提供代部署、代配置等服务收费。
4. **广告联盟（AdMob 等）**：接入前先确认收款资格。中国大陆个人开发者
   注册 AdMob / Google Play 开发者账号、绑定大陆银行卡收款存在诸多限制
   （账号地区、税务信息、付款门槛与方式等以 Google 当时政策为准，
   大陆流量广告填充也有限）。在没确认能收到钱之前，优先用自有广告位。

无论哪种方式，都不要在广告或付费功能里做虚假宣传；涉及经营性收费时
自行确认营业执照、税务与平台规则要求。

## 免责声明

- **个人收款码 / V 免签风险**：本项目的收款确认是「个人收款码 + 到账通知
  监听 + 唯一尾数金额匹配」的民间方案，不是微信 / 支付宝官方支付接口。
  个人收款码用于经营收款可能违反支付机构规则，存在限额、风控、冻结风险；
  通知监听可能漏单、误判（同金额、延迟到账、通知被系统拦截）。
  大额或正式经营请接官方商户支付，并自行承担合规（经营资质、税务）责任。
- **免费外网通道**：免费隧道由第三方服务提供，网址会变、速度与可用性
  不保证、可能随时停服或改规则；流量经过第三方服务器，不要在免费通道
  上跑涉及账号密码、支付、个人隐私等敏感业务。重要站点请用自己的
  域名 + 固定隧道，或干脆用正规云服务器。
- **手机当服务器的先天限制**：手机需一直开机联网；系统杀后台、省电策略、
  厂商限制都可能让站点中断。已做保活引导，但不保证 7×24 可用。
  重要数据请定期导出备份到手机之外。
- **安全自负**：把站点暴露到外网等于把手机上的服务开放给全网。站点源码
  本身的漏洞、弱口令、老版本 PHP（7.3/7.4 已停止维护）都可能被利用。
  请及时改默认密码、给站点设访问密码、只部署可信源码。
  本项目按 MIT 许可证「按原样」提供，不对使用后果负责。
- **第三方站点模板**：你部署的任何第三方源码，其版权与合规责任在你与
  原作者之间，与本项目无关。

## 贡献说明

欢迎提 Issue 和 Pull Request：

- 改 `core` 纯逻辑层时保持零 Android 依赖，并补对应测试；
  提交前 `bash scripts/test-core.sh` 必须全过。
- 界面文案面向小白：说人话、少术语；说明文字默认收起可展开；
  改界面注意滑动流畅与深色 / 浅色都可读。
- **绝不提交密钥**：keystore、token、密码、个人收款码、用户数据、
  站点数据库都不要进仓库（`.gitignore` 已覆盖常见项，提交前再自查一遍）。
- 新增第三方组件时，同时把许可证文本放进
  `app/src/main/assets/licenses/` 并在本文件补来源说明。
- 提交即表示同意你的贡献以 MIT 许可证发布。
