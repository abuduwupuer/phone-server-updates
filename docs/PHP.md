# PHP 支持（v1.4.0 起内置运行时，v1.6.0 全面优化）

## 现在的状态

**APP 已内置 PHP 8.3.38 运行时，PHP 源码 zip 上传后启动就能直接运行。**
表单提交、登录、Session、Cookie、文件上传、重定向、SQLite、伪静态
（PATH_INFO 与未知路径回退 index.php）都支持。PHP 源码永不以文件形式
下发，`.env`/数据库/配置文件仍被拦截。

## 怎么实现的

- 用官方 Android NDK r27c 把 php.net 官方源码 php-8.3.38
  （SHA-256 `c66ae4a6…a415`，与 php.net 公布一致）交叉编译为 arm64
  `php-cgi`，依赖（OpenSSL 3.3.2、curl 8.11.1、libxml2 2.13.5、
  SQLite 3.47.2、Oniguruma 6.9.9、zlib 1.3.1、libiconv 1.17、
  libpng 1.6.44、libjpeg-turbo 3.1.0、FreeType 2.13.3、libzip 1.11.2）
  全部从官方源码静态链接。构建脚本：`scripts/build-php-android.sh`，
  可复现。许可见 APK 内 `assets/licenses/php-LICENSE.txt` 与
  `php-deps-NOTICE.txt`。
- 产物约 28MB，以 `lib/arm64-v8a/libphp.so` 打包，运行时从
  `nativeLibraryDir` 执行（与 cloudflared 相同，符合 Android W^X/SELinux
  规则）。动态依赖只有系统 `libc/libm/libdl`（readelf 已验证，
  ELF64/AArch64）。
- v1.6.0 起默认**常驻进程池**：若干 php-cgi 以 FastCGI 模式常驻
  （`php-cgi -b 127.0.0.1:端口`，只听本机回环），按设备内存/CPU
  自适应 2–6 个进程，500 请求自动回收，崩溃/超时自动补位；池子
  起不来自动退回每请求冷启动。并发上限随池大小，单请求超时默认
  60 秒（可调），超时/崩溃返回中文错误页，不泄露源码与路径。
  主机实测：业务页冷启动 9.41ms → 常驻池 2.33ms（约 4 倍），
  空页 6.95ms → 0.17ms（约 40 倍），50 次平均，PHP 8.3.38。
  OPcache 开关实测（常驻池 + 300 函数/类的大文件）：关 2.05ms →
  开 0.22ms（约 9 倍）。
- bionic 兼容补丁（都在构建脚本里）：resolv 无 res_nsearch/dn_skipname
  → 走 res_search，`dns_get_record()`/`dns_get_mx()` 返回 false；
  无 getdtablesize → sysconf 替代。

## 已带扩展

bcmath、calendar、ctype、curl、dom、exif、fileinfo、filter、gd
（png/jpeg/gif/freetype）、iconv、json、mbstring、mysqli + mysqlnd、
openssl、pdo、pdo_mysql、pdo_sqlite、phar、posix、session、simplexml、
sockets、sqlite3、tokenizer、xml、xmlreader、xmlwriter、zip、zlib，
v1.6.0 新增 ftp、pcntl、soap、**redis（PECL 6.1.0）** 与
**OPcache**（共享库 `libopcache.so` 随 APK 打包，php.ini 以绝对
路径加载，文件缓存目录在站点数据区 `data/php/opcache/`，JIT 关），
以及核心自带的 date、hash、pcre、random、reflection、spl、standard。

未内置：intl（ICU 库+数据约数十 MB，APK 体积代价过大）、
imagick（需 ImageMagick 全套大库）、swoole（需常驻服务模型改造）、
gd 的 webp/avif/xpm。站点用到这些扩展会报错，可在 APP「站点」页
PHP 设置里看错误日志/扩展清单，或开「PHP 调试模式」看详细报错。

## php.ini 与安全

每次启动服务器时自动生成（站点目录 `php.ini`，不要手改）：

- 内存 256M、单文件上传 32MB、POST 上限 64MB、执行超时 60 秒
  （v1.6.0 起可在「站点」页 PHP 设置里按站点改，重启生效；
  上传上限与 HTTP 请求体上限联动）
- 时区 Asia/Shanghai（可改）、UTF-8、realpath 缓存、OPcache
  （内存 64MB + 文件缓存，2 秒复查文件变化）
- Session/上传/临时目录在站点私有数据区 `data/php/`
- 错误日志 `data/php/php-error.log`，APP 内「查看 PHP 错误日志」可看；
  `display_errors` 默认关，APP 里开调试模式后打开
- `open_basedir` 限制在站点文件 + 数据目录
- 禁用函数：exec、shell_exec、system、passthru、proc_open、popen、
  pcntl_exec（站点若依赖这些会报错，这是为了防止源码被攻破后执行系统命令）
- 站点环境变量与数据库配置（「数据库」页填的 DB_HOST 等）会注入
  PHP 环境，`getenv()` / `$_ENV` 可读

## 限制

- **MySQL 不在手机里运行**：mysqli/pdo_mysql 已带，但要连外部 MySQL
  服务器（云服务器或局域网电脑），连接配置在「数据库」页填。
  依赖原平台的模块（如挂在二开平台上的源码）仍需原平台或改独立后端。
- CGI 模式每个请求起进程，速度不如云服务器的 PHP-FPM，适合中小流量、
  模板站、后台管理、个人站点；大流量仍建议云服务器。
- 只支持 64 位 ARM 手机；32 位/x86 设备 PHP 页面会显示中文说明，
  静态站点不受影响。
- 长期运行注意插电与电池优化，见 README。

## v1.6.0 新增（伪静态/定时任务/诊断）

- 伪静态：模板（自动/不用/WordPress/Laravel/ThinkPHP/通用/$uri.php）
  + 自定义规则编辑器，在「站点」页 PHP 设置里选；站点根 `.htaccess`
  的 RewriteEngine/RewriteBase/RewriteCond/RewriteRule/DirectoryIndex
  常用子集自动生效，php_value/php_flag 不支持会记日志提示。
  Laravel 模板按根目录 `index.php` 回退；若源码把入口放在 `public/`
  子目录，请把 public 里的文件提到站点根或改首页文件设置。
- 定时任务：填站点内 PHP 脚本路径（如 `cron.php`）+ 间隔分钟，
  服务器运行时按时执行（CGI 环境，`QUERY_STRING=cron=1`），
  结果与耗时写进「日志」页；服务器停了任务也停。
- 部署后诊断：自动识别 WordPress/Laravel/ThinkPHP/Discuz、安装页、
  MySQL/SQLite 需求、Composer `vendor/` 缺失、`.htaccess` 规则数，
  部署完成弹窗与 PHP 设置卡片里中文提示。
- phpinfo 与扩展清单只在 APP 内查看，不对外提供；PHP 错误日志
  可搜索/清空。慢请求（>2 秒）在运行日志里单独记录。
