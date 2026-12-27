# v2.0 与 KSWEB 功能对等表

所有组件从官方源码交叉编译（arm64/API26/NDK r27c），许可证在
`app/src/main/assets/licenses/`，构建脚本与报告在 `build/v2-staging/`。
未复制 KSWEB 的代码、素材、界面或二进制。

| KSWEB 有 | 我们 v2.0 | 说明 |
| --- | --- | --- |
| Apache/Nginx/Lighttpd 切换 | ✅ 三引擎 + 自研引擎 | Nginx 1.30.9 / Lighttpd 1.4.85 / Apache 2.4.72，工具页切换，自动生成配置（伪静态/PHP FastCGI/gzip/缓存头/敏感拦截），启动前引擎自校验，失败中文报错并回退自研引擎；高级配置编辑器 |
| PHP 5.6–8.5 多版本 | ⚠️ 7.3/7.4/8.2/8.3/8.5 | 每站点可选，进程池与 OPcache 按版本隔离，扩展对齐（41–42 个含 redis）。5.6 放弃：configure 交叉编译不干净 + 需整套 EOL 依赖 + 2019 年起无安全更新。8.1/8.4/8.0 未带（8.2/8.3/8.5 覆盖）。7.3/7.4 有 EOL 安全提示 |
| 内置 MySQL/MariaDB | ✅ MariaDB 10.11.20 LTS | 工具页启停、首次自动初始化、root 随机密码加密保存、一键建库建用户、导入 .sql、执行 SQL/看表/看库、dump/check 工具随包、低内存配置、只监听 127.0.0.1:3306、PHP mysqli/PDO 打通 |
| FTP 服务器 | ✅ | 账号密码（加密保存）、根目录限当前站点、被动模式、UTF-8、断点续传、只读模式、默认关。无 FTPS，局域网明文有提示 |
| Composer 控制台 | ✅ | 内置官方 Composer 2.11.4 phar（哈希校验），安装依赖一键、命令白名单、实时输出、vendor 缺失检测。php-cgi 跑 phar 的干净程度待真机确认 |
| 代码编辑器 | ✅ | 文件列表/新建、语法高亮（PHP/HTML/CSS/JS/JSON/SQL）、查找替换、保存前备份、防穿越 |
| cron 定时任务 | ✅（v1.6 已有） | 站点 PHP 脚本定时执行 |
| msmtp 邮件 | ✅ msmtp 1.8.34 | SMTP 配置（密码加密）、测试发送、PHP mail() 经 sendmail_path 打通、SSL_CERT_DIR 已带 |
| Web 管理界面 | ✅ | 只限本机 127.0.0.1:18080，令牌登录（只存哈希、失败锁定），状态/日志/JSON API |
| 端口路由/多站点 | ✅ | 每站点独立端口+域名绑定+独立 PHP 版本，多站点同时运行，冲突中文检测 |
| 扩展 intl/imagick/swoole | ⚠️ 未默认内置 | intl 已编译验证（ICU 76.1）但 +37MB 未默认带；imagick 需 ImageMagick 全套；swoole 与 CGI/FastCGI SAPI 不匹配（源码证据） |

我们领先项（KSWEB 没有）：zip 一键部署自动识别、外网五通道自动尝试+通道诊断、
自有域名固定网址+二维码、中文自检与空白诊断、安全审计修复（敏感文件/穿越/令牌守卫）、
SQLite 可视化管理、深浅色中文 UI。

体积：APK 约 94MB（KSWEB 约 191MB）。原生组件未压缩约 257MB，
安装后占用较大；组件按需启动，不用的不占内存。

真机待确认（沙箱无法验证）：MariaDB 初始化/启停与 PHP 连接、三引擎 -t 校验与
首页/PHP/伪静态请求、各 PHP 版本探针、FTP 真实客户端、Composer phar 运行、
msmtp 真实发信、Web 管理登录、多站点同时访问、外网通道端到端。
