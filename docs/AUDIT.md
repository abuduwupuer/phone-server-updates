# 全面体检报告（v1.4.0 → v1.4.1）

检查日期：2026-12-24。方法：逐模块代码审计（HTTP/PHP/安全、安卓界面/稳定性、
数据库/域名/备份/构建三路并行只读审计 + 主审复核）、跑全部核心测试、
主机版同版本 php-cgi 真实集成复跑、APK 包体/签名/原生库/权限核查。
严重与高优先级问题当场修复并升版 1.4.1；中低优先级能修的已修，
其余在文末列明。未真机验证项单列。

## 总体结论

功能完整性没有发现「假功能」：上传部署、静态服务、PHP CGI、数据库管理、
域名两种模式、外网通道、日志、自启、通知、访问密码都是真实现。
但 v1.4.0 有多处可被外网访客利用的严重/高危问题（慢连接 DoS、请求体
内存耗尽、敏感文件下载缺口、符号链接逃逸、门禁密码泄露给 PHP 代码、
全局密码明文存储、隧道竞态导致关外网后仍可达），v1.4.1 已逐项修复。

## 严重（已修复）

1. **Slowloris + 无界连接队列 DoS**：16 线程池配无界队列，慢速连接可永久
   占满，连接洪水耗尽 fd。修复：有界队列（64）满时直接关连接、请求头
   总截止 15 秒、accept 出错退避、stop() 关闭全部活动连接（旧配置不再
   继续服务）。
2. **请求体全内存缓冲 OOM**：16 并发 × 64MB body，且静态文件也先读体。
   修复：先判路由，静态请求不读体直接 405；PHP body 有全局 128MB 内存
   预算信号量，超限 503；声明长度超限在读体前 413。
3. **隧道进程竞态**：模式切换/快速开关后旧 reader 线程可能复活一条
   无人管理的 cloudflared，关掉外网后公网仍可达。修复：隧道代次
   （generation）校验，过期 reader 不得重试；看门狗超时强杀；快速
   反复断连不再无限重置重试次数（稳定满 1 分钟才重置）。

## 高（已修复）

4. **敏感文件黑名单缺口**：`.phps/.inc/.php5/.phar`、备份变体
   （`file.php~/.save/.orig/.tmp`）、`composer.json/package.json`、
   `*.yaml/*.toml`、`id_rsa`、密钥库（`.ppk/.p12/.jks/.keystore`）、
   压缩包（`.zip/.tar.gz/.rar/.7z`）、`.sql.gz`、`.sqlite3-wal` 等
   原来可直接下载。已大幅扩充拦截；目录列表同样过滤。
5. **首页/SPA/404 符号链接逃逸**：目录 index、SPA 首页、自定义 404
   未做 canonical 检查，链接可指向站外文件/其他站点 `.env`，备份里
   的 site-config 也可注入 `indexFile=../data/x.db`。修复：所有发送/
   执行文件统一 `safeSiteFile()`（canonical 在站内 + 无隐藏段），
   自定义 404/SPA 指向 .php 不再下发源码。
6. **符号链接递归删除/导出跟随**：PHP 可建链接指向其他站点，删站/
   重新部署会删光目标，导出备份会把目标打进 zip，成环栈溢出。
   修复：删除/统计/列表/导出/复制全部不跟随符号链接并限深度；
   PHP 禁用 `symlink/link/readlink` 等函数。
7. **门禁密码泄露与爆破**：`Authorization` 头原样传给 PHP
   （`$_SERVER['HTTP_AUTHORIZATION']` 可读站点密码）；401 无限速；
   全局密码明文存 SharedPreferences；站点密码读不到时静默放行。
   修复：不向 PHP 传 Authorization/Proxy 头；每 IP 失败限速
   （20 次/分钟 → 429）；全局密码迁入 Keystore 加密（旧明文自动
   迁移删除）；站点密码启用但读不到时拒绝启动（fail-closed）。
8. **站点环境变量可覆盖 CGI/进程变量**：env 配置可写
   `SCRIPT_FILENAME/LD_PRELOAD/PHPRC` 突破隔离。修复：env 先注入、
   CGI 变量覆盖，并黑名单保留键（LD_*/SCRIPT_*/PHPRC/HOME 等）。
9. **zip 嵌套根静默丢文件 + 提交非原子**：根目录无 index 时任选一个
   子目录为根，其余同级文件被删；重新部署先删旧站再移动，失败毁站。
   修复：仅当单一子目录为唯一内容时才提升；提交用改名交换，失败回滚。
10. **备份文案与内容矛盾**：导出含 `.env`、数据库、PHP session，
    文案却称不含密钥。修复：不再打包 session/上传/临时/错误日志；
    备份说明与导出提示明确含站点文件与数据库、需妥善保管；
    恢复时 meta/config 限大小、统计重算，不再全信任备份。

## 中（已修复）

- HTTP 解析：超长行/超头上限直接 431（原截断错位解析）；重复
  Content-Length/Host 冲突 400；CL+TE 同时出现 400；chunked 畸形/
  负数/截断 400 不执行 PHP；读不满 CL 不再把残缺 body 交 PHP。
- 访客伪造代理头：`X-Forwarded-*` 只信任本机隧道来源；真实访客 IP
  从 XFF 取给 PHP；Host 格式校验；日志字段转义防日志注入。
- 密码站静态文件改 `Cache-Control: private, no-store`（原 public）。
- 目录无尾斜杠 301 重定向；文件名 `+` 不再解成空格；`.well-known`
  不再误拦；空连接不记 500。
- PHP：输出超 64MB 明确 502（原静默截断）；状态码钳制 100–599；
  204/304 不带 body；hop-by-hop 头扩充过滤；`variables_order=GPCS`
  （env 不进 `$_ENV`，`getenv()` 照常）；session SameSite/Strict；
  错误日志 5MB 轮转、尾读只读最后 256KB（原全文件读入内存）。
- zip：GBK 文件名自动重试解压；重名条目警告；剩余空间不足中止；
  含冒号的合法文件名不再跳过；站点 id 改 UUID + 白名单校验
  （原毫秒 id 可碰撞、`deleteSite("")` 可删整个 sites 根）。
- 日志：每行不再 Keystore 解密 Token（内存缓存）；日志单行化防伪造。
- 数据库：写前备份失败中止写入（原吞异常照常写）；备份/导入/删除前
  WAL checkpoint，备份不再缺最近数据；SQL 分类补 `WITH…REPLACE`、
  `load_extension`；LIKE 搜索转义 `%/_`；无 rowid 表可浏览；
  INSERT 影响行数不再误报 rowid。
- 权限最小化：移除未使用的 `ACCESS_NETWORK_STATE`、
  `ACCESS_WIFI_STATE`。

## 构建与包体核查

- APK 19MB：libcloudflared.so 29MB + libphp.so 28MB（压缩后），
  classes.dex 0.8MB；两原生库均为 ELF64/AArch64、已 strip，
  libphp 只依赖系统 libc/libm/libdl，cloudflared 静态。
- 签名 v2/v3 通过（debug 签名，上架需正式签名）；minSdk 26 /
  targetSdk 35；许可文件随包（cloudflared/ZXing Apache-2.0、
  PHP License + 依赖 NOTICE）。
- 权限逐个用途：INTERNET（服务器/隧道/DNS 检测）、
  FOREGROUND_SERVICE + SPECIAL_USE（息屏保活）、POST_NOTIFICATIONS
  （运行通知）、WAKE_LOCK（保持唤醒开关）、RECEIVE_BOOT_COMPLETED
  （开机自启开关）、REQUEST_IGNORE_BATTERY_OPTIMIZATIONS（电池优化
  引导按钮）。无定位/通讯录/存储等无关权限；文件走系统选择器。

## 测试

- 核心测试 124/124 通过（原 106 + 新增 18 项审计回归：敏感变体拦截、
  `+` 文件名、目录重定向、符号链接首页拦截、重复 CL、CL+TE、超大头
  431、zip 同级文件保留、GBK 文件名、删除不跟随链接、保留 env 键、
  SQL 分类、LIKE 转义）。
- 主机版 PHP 8.3.38 php-cgi 真实集成复跑：POST 表单、Session、
  PDO SQLite 写入/读取、mbstring、getenv 读 DB 配置均正常。

## 未修复 / 已知限制（中低优先级，说明取舍）

- PHP 代码本身可联网（curl/sockets/allow_url_fopen）：这是 PHP 网站
  的正常能力，无法既跑通网站又禁网；不可信源码不要开外网。
  `$_SERVER` 中仍含站点 env（CGI 固有），站点有 phpinfo 页会泄露，
  不要在公开站点放 phpinfo。
- 请求体仍全内存（已加全局预算）；超大文件上传受 64MB 上限。
- 只绑 IPv4；HTTP 一连接一请求（Connection: close），多资源页面
  连接较多；CORS 开启时 `Allow-Origin: *`（用户主动开关）。
- MySQL 不在手机内运行；Node/Python/Java/Go 运行时未内置；
  intl/redis/swoole 等 PHP 扩展未内置。
- 仅 64 位 ARM 有 PHP/外网组件；debug 签名。
- 导入转圈弹窗可取消显示但后台解压不中断（完成/失败会提示）；
  旋转/深浅色切换会重建界面，未保存的输入可能丢失。
- 站点文件统计在导入时缓存，PHP 运行中生成的文件不实时更新计数。

## 需真机确认

1. 覆盖安装 v1.4.1 后服务器/外网/PHP 站点照常（尤其全局密码迁移后
   还能登录、站点密码站点能启动）。
2. 快速开关外网、切换域名模式后，关外网网址确实打不开。
3. 息屏保活、开机自启、品牌系统后台限制（各品牌不同）。
4. 上传 GBK 文件名的 zip、含中文文件名的站点链接可打开。
5. 数据库页改数据前备份、导入替换、无 rowid 表浏览。

## 第二轮补充审计（安卓层/界面 + 数据库/域名/备份/构建）修复记录

三路并行审计全部回收后，又修复以下严重/高问题（均已进 v1.4.1 最终包）：

- 日志与加密存储锁顺序反转可死锁：SecureStore 失败不再在锁内写日志；日志脱敏改读内存缓存，不再每条日志解密 Token。
- 异步任务回调已销毁 Activity 可崩溃：导入/恢复/数据库导入/文件列表等弹窗回调先查 isDestroyed/isFinishing。
- 数据库页异步竞态可改错表：请求带代次+目标库/表快照，迟到结果丢弃；行编辑/删除捕获打开时的库/表。
- 行编辑静默毁数据：编辑前按 rowid 读原始值，长文本不再截断回写，BLOB 只读不回写，NULL 留空保持 NULL；更新 0 行明确报错。
- 数据库导入：先做 integrity_check 完整性检查、500MB 上限、原子换文件失败自动回滚、WAL 侧车最后才删。
- SQL 一次多条不再静默只执行第一条：明确拒绝并提示拆开；表名/字段名增删改统一转义。
- 同名数据库备份互相覆盖：备份文件名带路径哈希，files/ 与 data/ 分开轮换。
- 删除站点移后台线程，不再卡界面；导入单飞控制，不能并发导入互相破坏；切深浅色/进程重建保留当前页与重新部署目标。
- 键盘遮挡输入框：处理键盘 insets 垫高底部；左右刘海安全区一并垫。
- Token/环境配置/站点密码加密保存失败不再假报成功，明确提示没有存上。
- 前台服务启动失败直接中止并说明，不再半启动后被系统杀；stopSelf 带 startId 防快速停启竞态；worker 线程池 onDestroy 关闭。
- 版本号 chip 改读真实版本（原写死 v1.3.2）；空域名不能复制/分享出 https://；恢复备份提示站点密码不在备份内。
- env 敏感键扩充（PWD/AUTH/DSN/CREDENTIAL/PRIVATE）；关闭明文流量 usesCleartextTraffic。
- 构建脚本：原生库缺失直接失败不再产出坏包；cloudflared/php/zxing 三个第三方二进制固定 SHA-256 校验。

测试：核心测试 127 passed, 0 failed。最终 APK v1.4.1（versionCode 8），19,924,116 字节，SHA-256 df8274548f20d4ac6400c907fe5676d466204f87559ec2d66ff13f219957843b，签名 v2/v3 验证通过。


## v1.4.2 补充（真机截图：旧 PHP 站点仍弹旧警告）

- 问题：v1.4 前导入的 PHP 站点在 v1.4.1 点启动仍弹「这个站点还
  不能完整运行 / 当前版本还没有内置 PHP 解释器…仍然启动吗？」。
- 根因：`SiteStore.loadSite` 原样信任 meta.properties 持久化的
  type/note/canRun，从不按当前 APP 能力刷新；启动警告只看 canRun。
- 修复：meta 增加 detectionVersion + phpRuntimeAvailable 戳，
  加载时戳过期/能力不一致/旧文案即重新检测并原子回写（类型、
  说明、可运行状态、文件统计一并刷新，只迁移一次）。新部署、
  示例站、备份恢复同样走当前能力判定。非 64 位 ARM 文案改为
  准确的架构不支持说明；Node/Python/Java/Go 警告保留。
- 持久化审计：端口、域名模式、自定义域名、站点 indexFile/
  custom404 读取净化/回退；布尔开关与 PHP 调试为用户选择不迁移。
- 测试：137 passed, 0 failed（新增 10 项迁移回归）。APK v1.4.2
  （versionCode 9），19,924,116 字节，SHA-256 e600c42af098f30292db87d603c646affa646e958546de906c52063b12ac161c，
  签名 v2/v3 验证通过。真机待确认旧站点不再弹警告。
