# Java 运行时研究（v2.3：Android arm64 OpenJDK 17）

日期：2026-12-25。结论先行：**JDK 本体已获取并精简完毕，可直接集成**；
推荐路线是 **整棵 JDK 解压到私有目录 + 用 `/system/bin/linker64` exec
`bin/java`**（Termux Play 版同款 system-linker-exec），JNI 内嵌 JVM 作为
真机不通时的备选。两条路线都不需要改 targetSdk（现 35）。

产出（`third_party/openjdk-android/`）：

| 文件 | 说明 |
|---|---|
| `jdk-17.0.21.1-arm64/` | 精简后的 JDK 树（可直接打包/解压使用） |
| `openjdk17-android-arm64.tar.xz` | 上树的 xz 包，建议放 assets |
| `debs/` | 原始 .deb（来源存档，可复现重建） |
| `LICENSE-openjdk.txt`、`ASSEMBLY_EXCEPTION.txt` | GPLv2+CE 许可证 |
| `SHA256SUMS` | 包与 .deb 校验和 |
| `scripts/fetch-openjdk-android.sh` | 一键重取+校验+精简+打包（已实跑验证） |

## 1. 来源与版本

主源：Termux 官方仓库 `packages.termux.dev`（apt 仓库，aarch64），
从 `dists/stable/main/binary-aarch64/Packages` 索引取文件名与 SHA-256，
下载后逐个核对，全部一致：

| 包 | 版本 | 大小 | SHA-256（前16） |
|---|---|---|---|
| openjdk-17 | 17.0.21.1 | 96,280,964 | `2a5d2dd9da2bca15` |
| openjdk-17-x（仅取 java.desktop.jmod） | 17.0.21.1 | 12,559,120 | `9a2951258d0fe95c` |
| libandroid-shmem | 0.7 | 7,216 | `0da3a24d558b93c9` |
| libandroid-spawn | 0.3 | 15,216 | `7988fa788ef48ab5` |
| libiconv | 1.19.1 | 562,252 | `a1c6323eff4f660e` |
| libjpeg-turbo | 3.2.2 | 457,016 | `a158c91d6dfc13d1` |
| zlib | 1.4 | 63,780 | `e3027565ae50bcd8` |
| littlecms | 2.20 | 144,508 | `20be10d39b67e50` |
| libc++ | 30 | 341,604 | `53d0b84a7ba74590` |
| ca-certificates-java（未用，见下） | 1:2026.12.03 | 89,292 | `a9573b7fe917f79f` |
| alsa-lib（未用，见下） | 1.2.16.1 | 453,056 | `34d850de4cf6a83b` |

完整哈希在 `third_party/openjdk-android/SHA256SUMS` 与获取脚本内。
`release` 文件：`IMPLEMENTOR="Termux" JAVA_VERSION="17.0.21.1"
OS_ARCH="aarch64"`，与主机工具链 Temurin 17.0.21.1 同更新版。

许可证：OpenJDK 为 **GPLv2 + Classpath Exception**，随包分发需附
LICENSE 与 ASSEMBLY_EXCEPTION（已放 third_party，精简树内 `legal/`
亦完整保留）；依赖库：libiconv LGPL、libjpeg-turbo IJG/BSD、
littlecms MIT、zlib zlib 许可、libc++ Apache-2.0 w/ LLVM exception、
libandroid-* 为 Termux 的 Apache-2.0/GPL 组件。集成时把
`LICENSE-openjdk.txt` 等复制进 `assets/licenses/`（与现有做法一致）。
GPL 义务：分发二进制需能提供对应源码——获取脚本+上游仓库链接即
构成可复现的源码获取路径，建议在 NOTICE 里写明 Termux 仓库与版本。

对照源 PojavLauncherTeam/android-openjdk-build-multiarch：最新
jre17 发布为 2022-08-17 的 `jre17-arm64-20220817-release.tar.xz`
（21,057,916 字节，SHA-256 `755b34b8…e61`），是**纯 JRE**
（无 jdk.compiler/javac，Maven 构建用不了）、版本旧 4 年、
原生库以 `.dylib` 命名需改名。只适合证明 JNI 路线可行，不作本体。

JDK 21/8 成本：Termux 仓库有 openjdk-21 21.0.13.1（.deb 106MB），
同一脚本换版本号+哈希即可产出，APK 增量约再大 15–25%；**没有
openjdk-8**（Pojav 有旧 jre8）。Spring Boot 3.x 本就要求 17，
建议 v2.3 只带 17，21 以后按需二选一或双包下载。

## 2. 文件构成与精简

原始 .deb 解开 213MB：`lib/modules` 130MB（全部 69 个模块未压缩）、
`jmods/` 60MB、`demo/` 5.9MB、`lib/*.so` 约 14MB、`bin/` 28 个
启动器各约 6KB。注意 `java.desktop.jmod` 不在主包、在
openjdk-17-x 包里（主包的 lib 里有 libawt/libawt_headless，但
jmods 缺 desktop；jlink 时必须两个包一起喂）。

精简方法（脚本内自动化）：主机 JDK 17 `jlink` 以 Termux 的
aarch64 jmods 交叉生成镜像，模块集 = `java.se`（含
java.desktop/java.sql/java.net.http 等全部标准模块）+
`jdk.compiler`（javac）+ `jdk.jartool`（jar/jarsigner/keytool
在 java.base）+ `jdk.zipfs, jdk.crypto.ec/cryptoki,
jdk.localedata, jdk.charsets, jdk.net, jdk.httpserver,
jdk.management(+agent), jdk.unsupported(+desktop),
jdk.naming.dns/rmi, jdk.security.auth/jgss, jdk.xml.dom,
jdk.dynalink, jdk.random, jdk.attach, jdk.jfr, jdk.jcmd,
jdk.jdwp.agent, jdk.internal.jvmstat, jdk.sctp,
jdk.nio.mapmode, java.smartcardio`。
丢弃：javadoc/jshell/jlink/jpackage/jconsole/jdeps/jdi、
hotspot.agent、Graal（internal.vm.compiler*）、incubator.*、
demo/man/include/src（本就没有 src.zip）。
`--compress=0` 是刻意的：未压缩 modules 外层 xz 只有 16.3MB，
`--compress=2` 时 modules 40MB 且 xz 后仍 37.3MB；代价是解压后
占盘约 110MiB（compress=2 为 65MB），换 APK 小约 20MB 且运行时
mmap 直读、启动更快。`lib/ct.sym`（8.3MB，xz 后 4.7MB）保留，
支撑 javac `--release 8/11`；若确定只编 17 可再删省 4.7MB。

后处理（脚本内）：① jlink 从 jmods 拷的是未 strip 的 ELF，
逐个换回 .deb 里 strip 过的同名文件；② 删除 X11/ALSA 链
`libawt_xawt/libjawt/libsplashscreen/libfontmanager/libjsound`
（只留 headless AWT；声音与字体管理不可用，见风险）；
③ 补入依赖库到 `lib/`：libandroid-shmem、libandroid-spawn、
libc++_shared、libiconv、libjpeg.so.8、liblcms2、libz.so.1；
④ RUNPATH 原地改写为 `$ORIGIN` 相对（见 §3）。

精简后：**解压 115,488,681 字节（约 110MiB），tar.xz
25,937,336 字节（约 24.7MiB，SHA-256 `16ff3242…e613`）**。`bin/` 有 java/javac/jar/jarsigner/keytool/jcmd/
jfr/jinfo/jmap/jps/jrunscript/jstack/jstat/rmiregistry/serialver。

ELF 分析（readelf 全量核查，54 个 ELF）：全部 ELF64 AArch64、
PIE（DYN）、解释器 `/system/bin/linker64`、已 strip。
DT_NEEDED 闭包完整：镜像内自带全部 JDK/依赖库，**外部只依赖
bionic 系统库 `libc.so/libm.so/libdl.so/liblog.so`**。
关键依赖关系：`libjvm.so`→libandroid-shmem（bionic 无 shm_open，
靠它用 ashmem/memfd 模拟）；`libjava.so`→libandroid-spawn +
libjvm；`libjli/libzip`→`libz.so.1`（版本化 soname）；
`libjavajpeg`→`libjpeg.so.8`；`libinstrument/libjdwp`→libiconv；
`liblcms`→liblcms2；libandroid-spawn→libc++_shared。
`libjvm.so` 导出 `JNI_CreateJavaVM@@SUNWprivate_1.1`，JNI 路线可用。

## 3. Termux 硬编码前缀的影响

有，且已处理/可规避：

- **RUNPATH**：原为 `/data/data/com.termux/files/usr/lib/jvm/
  java-17-openjdk/lib:/data/data/com.termux/files/usr/lib:$ORIGIN…`。
  多数库本就带 `$ORIGIN`（bin 带 `$ORIGIN/../lib`），但
  `libjvm.so` 与依赖库**没有** $ORIGIN。已全部原地改写：
  `bin/*`→`$ORIGIN:$ORIGIN/../lib`，`lib/*.so`→
  `$ORIGIN:$ORIGIN/server`（libjava 等需要 lib/server/libjvm），
  `lib/server/*`→`$ORIGIN:$ORIGIN/..`。改写后整树可解压到任意
  私有目录，也可平铺进 nativeLibraryDir。已用 readelf 复核无
  termux 残留 RUNPATH。
- **cacerts**：.deb 里 `lib/security/cacerts` 是指向
  `/data/data/com.termux/files/usr/etc/tls/certs/java/cacerts`
  的绝对符号链接。jlink 镜像里是真实文件（119,463 字节，
  来自 jmod），无此问题；ca-certificates-java 包因此不需要。
- **字符串硬编码**（strings 核查 libjvm/libjava/libnio）：
  `/data/data/com.termux/files/home`（user.home 兜底）、
  `…/files/usr/tmp/`（tmpdir 兜底）、`…/usr/share/zoneinfo` 与
  `…/usr/etc/localtime`（时区探测）、`…/usr/bin/bash|login`
  （shell 探测）、`…/usr/etc/ld.so.preload`。规避：启动时显式设
  环境 `HOME/TMPDIR` 与系统属性 `-Duser.home -Djava.io.tmpdir
  -Duser.timezone=<Android 时区>`；tzdb.dat 随包，时区数据本身
  不缺。`java.home` 由启动器按 bin/java 相对位置推导（exec
  路线天然正确；JNI 路线需 `-Djava.home` 显式给，主机实测
  该属性可覆盖）。
- **DNS**：无 resolv.conf 依赖问题——`libnet` 走 bionic
  getaddrinfo（netd 解析），Termux/Pojav 均如此工作；
  `jdk.naming.dns` 读不到 resolv.conf 时退化，不影响普通解析。

## 4. W^X 与两条路线评估

背景事实（本 APP：minSdk 26 / targetSdk 35 / extractNativeLibs=true）：
Android 10+ 对 targetSdk≥29 的 untrusted_app 撤销了 app_data_file
的 `execute_no_trans`：**不能 exec 私有目录里的文件**，但保留
`execute`：**可以 dlopen/mmap 私有目录里的 .so**。Termux F-Droid
版靠 targetSdk 28 绕过（本 APP 不能降，会丢一堆行为与上架资格）；
Termux Play 版靠 termux-exec 的 system-linker-exec：execve 时改走
`/system/bin/linker64 <目标>`，linker 以 mmap 方式加载目标 ELF，
不触发 execve 限制。PojavLauncher 把 JRE 解压到私有目录、
dlopen libjvm.so、进程内 JNI_CreateJavaVM，targetSdk 现代版本
长期可用。两条路线都有大规模真机先例。

### 路线 B（推荐先行）：linker64 exec 真 java 子进程

```
ProcessBuilder("/system/bin/linker64", "<files>/jdk17/bin/java",
  "-Djava.awt.headless=true", "-Duser.home=…", "-Djava.io.tmpdir=…",
  "-Duser.timezone=…", "-Xmx…", "-jar", app.jar)
env: JAVA_HOME=<files>/jdk17, HOME=…, TMPDIR=…, PATH 含 jdk/bin
```

优点：与现有 PHP 子进程模型一致（日志管道、杀进程、退出码、
多实例端口隔离全现成）；javac/jar/keytool 同法 exec；
java.home/模块路径天然正确；用户 jar 崩溃/OOM/System.exit
不牵连主进程；不需要写 native 桥。缺点：linker64 技巧非官方
承诺，未来 Android/OEM 可能收紧（Termux Play 在用，风险可控）；
JVM 内再 exec 子进程仍受限（见 Maven 注意）。

注意不要把 bin/java 改名塞 jniLibs 后直接 exec：启动器按
`../lib/modules` 找模块镜像，nativeLibraryDir 的上级目录只读
且无 lib/modules，起不来（-Djava.home 只改属性、改不了
libjli 的模块定位）。jniLibs 路线对 JDK 整树不成立，这也是
不拆 .so 进 jniLibs 的原因——整树解压+linker64 更简单且
版本化 soname（libz.so.1/libjpeg.so.8，进不了 jniLibs）也不用改名打补丁。

### 路线 A（备选）：JNI 内嵌 JVM（Pojav 式）

独立进程（`android:process=":java"` 的 Service）里
`System.load("<files>/jdk17/lib/server/libjvm.so")`（dlopen
私有目录 .so 合法），再经一小块自编译 native 桥
（libjavahost.so 放 jniLibs，NDK 工具链现成）dlsym
`JNI_CreateJavaVM`，选项带 `-Djava.home=<files>/jdk17
-Djava.library.path=<files>/jdk17/lib -Djava.awt.headless=true`
等，FindClass 主类并调用 main。stdout 需 dup2 到管道/文件；
一次进程只能建一个 VM，停/重启靠杀进程；ART 与 HotSpot 信号
处理共存靠 libjsig，Pojav 已验证可行但调试面更大。仅当
linker64 在目标机型被拦时启用——建议 v2.3 先做 B，
真机验证清单第一项就是它，失败再切 A（JDK 本体两条路线共用，
不浪费）。

### Maven 与 Spring Boot

- Maven 本体是 Java 程序：不要跑 mvn 脚本，直接
  `linker64 bin/java -cp <maven>/boot/plexus-classworlds-*.jar
  -Dmaven.home=<maven> -Dmaven.multiModuleProjectDirectory=<proj>
  org.codehaus.plexus.classworlds.launcher.Launcher package`。
  工具链已有 apache-maven-3.9.16（约 11MB，xz 后约 8MB），
  同样放 assets 解压。本地仓库指到私有目录，settings 里配
  镜像源（国内网络）。
- maven-compiler-plugin 默认进程内 javax.tools 编译（jdk.compiler
  已含），不需要 fork javac。**Surefire 默认 fork 子 JVM 会
  exec java.home/bin/java 而被 W^X 拦**：默认加 `-DskipTests`，
  或给 surefire 配 `<forkCount>0</forkCount>`（旧版支持）。
  插件里 exec git/node 等外部命令同理会失败，需容错。
- 进程内 `ProcessBuilder` 默认走 jspawnhelper（exec 私有目录，
  被拦）；可加 `-Djdk.lang.Process.launchMechanism=POSIX_SPAWN`
  走 libandroid-spawn，但 exec 目标仍须是系统二进制或
  nativeLibraryDir 里的文件，私有目录二进制照样被拦。
- Spring Boot：java.desktop 已含（java.beans 在内），
  `-Djava.awt.headless=true` 必加。无 libfontmanager/字体：
  纯 API/Thymeleaf 没问题，验证码/图片绘制大概率失败，
  文案上不要承诺。TLS 用随包 cacerts，HTTPS 出站应可通。
- 内存：`-Xmx` 按设备内存给上限（如 512m–1g），
  `-XX:MaxMetaspaceSize`、线程栈 `-Xss512k` 建议设；
  前台服务保活与 PHP 站点同理。

## 5. 集成方案（给 v2.3 实现者）

1. APK 内：`assets/jdk/openjdk17-android-arm64.tar.xz`（24.7MiB，assets 设 noCompress 或存 xz 原样，APK 增量≈xz 大小；
   若走 deflate 压缩 assets 则约 51MB，不划算）+
   `assets/licenses/` 加 OpenJDK LICENSE/ASSEMBLY_EXCEPTION。
   xz 解压需引入 XZ for Java（约 100KB，公有领域）或用系统
   无 xz 解码——Android 无内置 xz，必须带解码库；备选是
   assets 存 zip deflate（51MB）省解码库，不推荐。
2. 首次启用 Java 时解压到 `filesDir/jdk17/`（校验版本戳文件，
   解压后 chmod bin/* 与 lib/jspawnhelper 可执行位——虽然
   linker64 不看执行位，留着无害），约 110MiB 占盘，UI 明示。
3. 启动/构建统一走 linker64 exec（§4B），日志复用现有管道，
   停止 = destroy 进程；端口与 PHP 站点同一套分配/隧道逻辑。
4. APK 增量估算：JDK xz 24.7MiB + Maven xz 约 8MB + xz 解码库
   0.1MB ≈ **33MB**。若只跑 jar 不带 Maven 构建，约 25MB。

## 6. 风险与真机待验证

1. **linker64 exec 在用户机型（V2536A）是否通**——第一验证项：
   `linker64 <files>/jdk17/bin/java -version`。不通则切路线 A。
2. HotSpot JIT 在该机型 seccomp/SELinux 下是否正常（跑一个
   Spring Boot hello 并压测几分钟，看 SIGSYS/崩溃）。
3. DNS/HTTPS 出站（Maven 中央仓库拉依赖、Spring 调外部 API）。
4. 时区/编码：-Duser.timezone 与 file.encoding=UTF-8 显式设后
   日志时间与中文是否正确。
5. 息屏/后台：前台服务下 JVM 长跑是否被品牌系统杀（与 PHP 同类问题）。
6. 内存与发热：-Xmx 上限下 Spring Boot + Maven 构建峰值。
7. AWT headless 边界：ImageIO 读写 png/jpeg（libmlib_image/
   libjavajpeg 在）、字体相关 API 预期失败，确认报错形态。
8. 沙箱内无法运行 aarch64 Android 二进制，以上均未真机验证；
   已验证的是：来源哈希、ELF 架构/依赖闭包、RUNPATH 改写、
   jlink 镜像完整性（jimage 可读、模块清单）、获取脚本可复现。
