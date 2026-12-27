# Java 项目运行支持（v2.4.0）

## 用户路径

简易模式仍然只有三步：选择源码 ZIP、点启动、复制网址。识别为 Java
项目后，APP 会依次准备运行环境、识别项目、构建、准备数据库和缓存、
启动后端并做就绪探测；准备完成前网址显示中文等待页，完成后同一网址
自动反向代理到 Java 后端。外网通道、域名、访问密码和日志继续走统一
入口，不需要单独配置 Java 端口。

高级模式「工具」页新增「Java 网站（Spring 等）」卡：可看运行环境与
当前项目识别结果、切换 Maven 依赖下载源、标记重新构建、查看构建与
运行记录、填写构建参数和 JVM 启动参数。站点环境变量仍在数据库页维护；
APP 自动管理的 `DB_*` 连接不会被普通环境变量覆盖。

## 内置组件与来源

- **OpenJDK 17.0.21.1（Android arm64/bionic）**：采用 Termux 官方软件源
  的 aarch64 OpenJDK 构建，下载包逐个核对软件源索引 SHA-256；再用
  主机 JDK 17 的 `jlink` 从其 aarch64 jmods 生成精简镜像，保留
  `java.se`、编译器、jar/keytool、加密、本地化、字符集、管理和诊断
  等模块，去掉文档、示例、GUI/X11/ALSA 等手机服务器不需要的部分。
  许可证为 GPLv2 + Classpath Exception，随 APK 放在
  `assets/licenses/LICENSE-openjdk.txt` 与 `ASSEMBLY_EXCEPTION.txt`；
  依赖库许可证见 `assets/licenses/v2/`。可复现脚本为
  `third_party/openjdk-android/scripts/fetch-openjdk-android.sh`，研究与
  ELF 依赖核查见 `docs/JAVA-RUNTIME-RESEARCH.md`。
  精简后解压约 110MiB，APK 内 tar.xz 为 25,937,336 字节，SHA-256
  `16ff32423049f98c225a5521c9d81e067a8338221041e4f6dbb91819505de613`。
  54 个 ELF 均为 ELF64 AArch64；除随 JDK 打包的依赖外，动态依赖只剩
  Android 系统库 `libc.so`、`libm.so`、`libdl.so`、`liblog.so`。
- **Apache Maven 3.9.16**：Apache 官方二进制发行版，官方 SHA-512 已核对；
  只保留运行所需的 `lib/`、`conf/`、`boot/` 与 `bin/m2.conf`，不执行
  shell 脚本，而是直接用 JDK 启动 Plexus Classworlds Launcher。
  APK 内 tar.xz 为 8.6MB，SHA-256
  `894d31375a505aa53442b3d7dba77f929e89daeb433aad293f126c2b2123d016`；
  Apache-2.0 许可证与 NOTICE 随包。
- **Valkey 9.2.2**：官方源码用 Android NDK r27c 交叉编译，作为
  Redis 协议兼容缓存；选择 Valkey 是因为其 BSD-3-Clause 许可证更适合
  随包分发。只监听 `127.0.0.1` 随机空闲端口，内存上限 128MB。
  原生库 4.4MB，SHA-256
  `56ae5b64154c5e9731def2682d592c3d5b1abb10391264e14f3223394e9e33ed`，
  许可证随包。
- **XZ for Java 1.13**：用于解压 JDK/Maven 的 tar.xz，公有领域，
  许可证说明随包，JAR SHA-256 固定并在构建脚本校验。

JDK 与 Maven 首次使用时解压到 APP 私有目录。targetSdk 35 的 APP 不能
直接执行私有目录文件，因此通过 `/system/bin/linker64` 启动 JDK 工具；
这是 Termux Play 版采用的 system-linker-exec 路线。若某台手机或未来
Android 版本封堵该路线，Java 功能会明确失败并留下记录，不能假装已运行。

## 识别、构建与运行

- 识别 Maven 单模块/多模块、Gradle Groovy/Kotlin DSL、可运行 jar；
  读取 Spring Boot 与 Java 版本、启动模块、主类、
  `application.yml/properties` 的端口、context-path、数据源、Redis、
  profile 与环境变量占位符；识别 Vue/React 等前端子项目、已有 `dist`
  和项目 SQL。扫描有深度、文件数和文本大小上限，密码只记录“存在”，
  不保存原文。
- Maven 构建使用批处理、无传输进度、跳过测试；多模块只构建启动模块
  及其依赖模块（`-pl <boot> -am`）。下载源可选阿里云（默认）、官方、
  腾讯、华为，只镜像 Maven Central。构建上限 60 分钟，可随服务器停止
  取消；失败日志会翻译成中文原因和下一步。
- Gradle 只支持项目自带 `gradle/wrapper`，以 `--no-daemon bootJar -x test`
  构建；没有 wrapper 时明确说明，不内置完整 Gradle 发行版。
- 已有可运行 jar 时直接运行；构建产物会排除 sources/javadoc/original/
  plain jar，优先启动模块的 fat jar。
- 后端只监听 `127.0.0.1` 空闲端口，APP 注入 `server.port`、
  `server.address`、Spring Boot 2/3 数据源与 Redis 环境变量、profile、
  用户环境变量和高级启动参数。内存上限按设备 RAM 分档，最高 1536MB。
- 需要 MySQL 时自动启动内置 MariaDB、建库建用户、复用加密保存的密码；
  数据库为空时按初始化顺序导入项目 SQL（单文件上限 200MB），已有表时
  不重复导入。需要 Redis 时自动启动 Valkey 并注入端口；启动失败会记录
  并继续尝试启动后端，部分功能可能不可用。
- 启动就绪以进程存活、端口打开、HTTP 状态小于 500 为准，最长等待
  3 分钟；运行后崩溃按退避策略自动重启，连续失败后停止并给出诊断。
- HTTP 核心流式反向代理 GET/POST、Content-Length 与 chunked，清理
  hop-by-hop 头，注入 `X-Forwarded-*`；后端固定为本机端口，拒绝
  CONNECT 和绝对形式 URL 指向其他主机，避免把代理变成 SSRF 跳板。

## 多服务 Spring Cloud 项目（v2.4.0，roncoo-education 类）

这类项目是网关 + 多个业务服务（course/system/user 等）+ common/feign
库模块，依赖 Nacos 注册/配置中心、MySQL、Redis，部分带 Seata；
门户与管理端前端是另外两个工程。v2.4 的处理：

- **识别**：递归展开嵌套 Maven 模块（根 -> service 父模块 -> 各业务
  服务），Gradle 子项目同理；逐模块看启动类、spring-boot 插件、
  依赖与各自的配置文件，区分网关/业务服务/库模块。要求 Java 21+
  时在构建前中文拦截（内置只有 JDK 17）。
- **构建**：一次构建全部可运行服务（Maven `-pl ... -am`，Gradle
  多个 `bootJar`），逐个定位 jar，缺哪个报哪个；jar 都在时跳过构建。
- **Nacos 不内置服务端，改本机直连**。评估过随包内置官方 Nacos
  standalone：3.x 需 JDK 17+、官方建议 2 核/4GB 起、默认堆 512MB、
  发行包一百多 MB，APK 会从约 129MB 涨到 260MB 上下，还要多养一个
  JVM 和三个端口；更关键的是空 Nacos 里没有项目配置——网关路由、
  数据源等常只存在 Nacos 配置中心，服务端起起来也补不齐。所以选
  等价直连：注入关掉 Nacos 注册/配置中心与 Seata，用 Spring Cloud
  静态实例表把每个服务名指向本机端口，网关 `lb://` 与 Feign 按
  服务名照常解析；网关本地没有路由时按服务短名补 `/短名/**` 与
  `/api/短名/**`（后者 StripPrefix=1）直连业务服务。本地配置 +
  APP 注入的数据库/缓存连接补齐数据源。Sentinel 改为非 eager。
- **编排**：业务服务先、网关最后，逐个就绪探测（进程存活 + 端口 +
  HTTP <500，最长 3 分钟/服务）；每服务独立空闲端口与堆上限，总堆
  预算按手机内存分档（4GB 手机约 1GB、8GB 约 2GB，网关权重小），
  服务太多压到下限并明确提示可能不够；每服务独立日志文件，工具页
  Java 记录按服务分段；崩溃只重启该服务（同端口、退避、连续 5 次
  停并中文诊断）；停止服务器时全部 Java 进程与缓存一起清理。
  MariaDB 建库与 SQL 导入只做一次（已有表不重复导入），数据源
  （含 Druid 命名）与 Redis 连接逐服务注入，网关不注入数据源。
- **只有后端时**：网址根路径（浏览器打开）给中文说明页：后端已
  启动、服务清单与状态、接口路径示例、前端是另一个工程需另行
  上传构建产物。不再是空白或网关 404；非根路径与 API 请求
  （Accept 不含 text/html）原样转发后端。

仍有明确边界：

- 只内置 JDK 17。要求 Java 21 的项目构建前就会被拦下并说明；
  Java 8 老依赖、反射或插件仍可能失败。
- 不内置 Node.js，不会构建 Vue/Nuxt 前端。roncoo 的门户与管理端
  是另外两个仓库，不在这个包里；没有前端产物时只能看到说明页
  和接口，页面不完整——这是如实告知，不是已跑通完整站点。
- 只存在 Nacos 配置中心、本地完全没有的配置拿不到：APP 用本地
  配置 + 注入 + 补路由尽量补齐，但项目若强依赖配置中心里的
  业务参数，仍可能启动失败或功能缺失，日志会翻译成中文原因。
- Seata 关掉后跨服务事务一致性不再保证；Sentinel 限流规则若只
  在 Nacos 里也不会生效。
- 多个 JVM + MariaDB + 缓存同时跑，内存与发热明显高于单服务；
  首次构建下载依赖更久。请连 Wi-Fi、插电、关占内存应用，
  至少预留 1GB 存储。
- Maven/Gradle 插件若要执行 git、node、shell、本地原生程序，
  在 Android 上可能失败；无字体/AWT，验证码、报表导出可能失败。
- Java 代码以 APP 身份运行并可联网。只运行可信源码；开外网前
  设置访问密码，并先改掉项目默认管理员密码。

## 验证状态

沙箱已验证：Java 核心识别/构建计划/运行计划/日志翻译/代理管道测试，
v2.4 合成多服务 fixture（网关+2 业务服务+Nacos/Seata 配置）的嵌套
识别、构建计划、端口/内存分配、注入参数、补路由、逐模块 jar、
说明页、Java 21 提前拦截与单服务不回退，
普通 Java HTTP 样例用主机 JDK 与内置 Maven Launcher 离线构建成功，
HTTP 核心等待页与反向代理管道端到端通过，JDK/Maven/Valkey 的来源哈希、
ELF 架构与依赖闭包核查通过。

沙箱不能运行 Android arm64 JDK/Valkey，也拦截 Java TCP 回环和依赖下载；
因此 linker64 启动、真机多 JVM 内存、真机 Maven 下载、Spring/roncoo
实际版本启动（配置差异、SQL 是否在包内）、前端完整性
和外网网址都必须在手机上确认。失败时请回传工具页「看 Java 记录」尾部
和当前阶段截图；外网失败另附外网通道诊断及 Wi-Fi/流量/VPN 状态。
