# Java 项目支持：核心逻辑（JavaProjectCore）

`app/src/main/java/com/phoneserver/app/core/JavaProjectCore.java` 是 Java 项目
支持的纯核心逻辑：**只做识别、计划、翻译、转发，不起进程、不碰 Android API**。
Android 层负责解压、执行命令（mvn / gradle / java）、起 MariaDB/Redis、
把 HTTP 连接交给反向代理。桌面测试：`tests/TestJavaProject.java`（126 项）。

```bash
# 单独跑本核心的测试（工程根目录）
javac -source 11 -target 11 -encoding UTF-8 \
  -cp third_party/zxing/core-3.5.3.jar -d /tmp/jpc \
  app/src/main/java/com/phoneserver/app/core/*.java tests/TestJavaProject.java
java -cp /tmp/jpc TestJavaProject
```

> 注意：`scripts/test-core.sh` 目前不含 TestJavaProject，集成时记得把
> `tests/TestJavaProject.java` 加进它的编译列表和运行列表。

## 1. 项目识别 `detect`

```java
ProjectInfo info = JavaProjectCore.detect(siteRootDir);
DetectOptions o = new DetectOptions();
o.bundledJdkMajor = 17;               // APP 内置 JDK 版本，用于风险判断
ProjectInfo info = JavaProjectCore.detect(siteRootDir, o);
```

只读、有界、不执行任何项目代码。扫描上限：深度 6、条目 20000、
文本文件单读 512KB、找主类最多读 3000 个 .java；跳过
`node_modules/.git/target/build` 等（target/build 只浅扫 jar）。
zip 多套一层目录时自动定位内层为 `projectRoot`（`projectRootRel` 记录相对路径）。

`ProjectInfo` 关键字段：

| 字段 | 说明 |
|---|---|
| `kind` | `JAVA_MAVEN` / `JAVA_GRADLE` / `JAVA_JAR` / `NOT_JAVA` |
| `buildTool` | `maven` / `gradle` / `jar` / `none` |
| `isSpringBoot` / `springBootVersion` | 来自 parent、插件版本、依赖管理或 jar 清单 |
| `javaVersion` | 要求的大版本（8/11/17/21），0=没识别到 |
| `multiModule` / `modules` | 模块清单（`ModuleInfo`：路径、packaging、是否有 boot 插件/主类、finalName） |
| `bootModuleRel` | 启动模块相对路径，`""`=根模块，`null`=没找到 |
| `mainClass` | `@SpringBootApplication` 类或 jar 的 Start-Class |
| `runnableJarRel` | 已有可运行 jar（相对站点根），无则 null |
| `frontends` | 前端子项目：框架（vue/react/angular/next/nuxt）、是否有 dist 产物 |
| `sqlFiles` | SQL 文件相对路径，像初始化脚本的排前面 |
| `config` | `AppConfig`：端口、context-path、数据源 url/库名、Redis、profiles、占位符名 |
| `needsMysql` / `needsRedis` | 配置 + 依赖双路判断 |
| `needsBuild` | 有构建文件且没有现成可运行 jar |
| `summary` / `risks` | 给小白的一句话结论 + 风险清单（中文，直接展示） |
| `scanTruncated` | 扫描撞上限时为 true（risks 里也有说明） |

识别细节：

- **Maven**：`<modules>`、parent 为 `spring-boot-starter-parent` 时取其版本、
  `java.version`/`maven.compiler.*`、packaging、finalName、
  `spring-boot-maven-plugin`、依赖里的 mysql/redis 驱动；
  `${property}` 占位符用 `<properties>` 解析一层。
- **Gradle**：`org.springframework.boot` 插件及版本（Groovy/Kotlin DSL 都认）、
  toolchain/`sourceCompatibility`/`JavaVersion.VERSION_x`、`bootJar`、
  `settings.gradle(.kts)` 的 include 模块。
- **已有 jar**：只读 `META-INF/MANIFEST.MF`（Main-Class/Start-Class/
  Spring-Boot-Version/Build-Jdk），不加载任何类；排除
  `-sources/-javadoc/-tests/original-`。
- **配置**：手写轻量解析 `application*.yml/yaml/properties`
  （含 `bootstrap*`、多文档 `---`、`on-profile`、profile 文件名）。
  `${VAR:default}` 记录变量名并取默认值。**密码只记录有没有，不保存原值。**
  多文档/profile 是近似合并（后者覆盖前者），不是完整 Spring 语义。

## 2. 构建计划 `buildPlan`

```java
BuildOptions o = new BuildOptions();
o.mvnExecutable = ".../maven/bin/mvn";
o.javaHome = ".../jdk17";
o.mirror = JavaProjectCore.MIRROR_ALIYUN;   // official/aliyun/tencent/huawei
o.localRepoDir = new File(appPrivateDir, "m2");       // 别放站点目录
o.settingsFile = new File(appPrivateDir, "settings.xml");
BuildPlan plan = JavaProjectCore.buildPlan(info, o);
if (plan.settingsXmlContent != null) writeFile(plan.settingsFile, plan.settingsXmlContent);
// 用 ProcessBuilder(plan.command).directory(plan.workingDir) + plan.env 执行
```

- Maven：`-B -ntp -s settings.xml -DskipTests package`；
  多模块自动加 `-pl <启动模块> -am` 只构建需要的部分。
- Gradle：优先项目 `gradlew`，`--no-daemon --console=plain bootJar -x test`；
  `GRADLE_USER_HOME` 指向 `localRepoDir`。
- `mavenSettingsXml(mirror, localRepoDir)` 可单独用；镜像只镜像 `central`，
  不劫持项目自己的私有仓库。
- 构建完 `findBuiltJar(info)` 定位产物（启动模块 `target/` 或 `build/libs/`，
  排除 sources/javadoc/original-/-plain，优先 finalName 与 Spring Boot fat jar）；
  `builtJarCandidates(info)` 返回全部候选供 UI 让用户选。

## 3. 运行计划 `runPlan`

```java
RunOptions o = new RunOptions();
o.javaExecutable = ".../jdk17/bin/java";
o.jarFile = builtJar;
o.port = freePort;                    // 集成层找空闲口
o.deviceRamMb = totalRamMb;           // 决定 -Xmx 分档
o.mysqlUsername = "..."; o.mysqlPassword = "...";   // 内置 MariaDB 账号
o.redisPort = 6379;                   // 0=不注入
o.logFile = new File(siteDataDir, "java.log");
RunPlan plan = JavaProjectCore.runPlan(info, o);
```

- 命令含 `-Xms/-Xmx`（`heapMbForRam`：2G→256M、4G→512M、8G→1024M、封顶 1536M）、
  `-Dserver.port=<空闲口>`、**`-Dserver.address=127.0.0.1`**（只听回环，
  对外靠反向代理）、profile、UTF-8/时区。
- 环境变量注入数据源（`SPRING_DATASOURCE_URL` 指向内置 MariaDB 的库，
  库名默认取配置解析结果）与 Redis（Boot 2/3 两套变量名都注入）。
  没拿到账号/端口时不注入并在 `plan.notes` 说明——集成层应把 notes 展示给用户。
- `plan.healthPath` 是就绪探测路径（含 context-path）。

## 4. 就绪探测与崩溃重启

```java
ReadinessChecker checker = new ReadinessChecker(startMs, 120_000);
Readiness state = checker.poll(nowMs, probe);   // probe 由集成层实现
long delay = checker.nextPollDelayMs(nowMs);
String text = checker.describe();               // 中文状态文案
```

判定：进程退出→`FAILED_PROCESS_EXITED`；HTTP 有响应且 <500（404 也算起来了）
→`READY`；超时→`TIMEOUT`。`Probe` 三个方法：`processAlive()`、
`portOpen()`（TCP 连 127.0.0.1:port）、`httpStatus()`（GET healthPath）。

重启退避：`RestartPolicy.backoffDelayMs(attempt)`（2s→60s 封顶）、
`shouldRestart(连续崩溃数, 本次存活毫秒)`（连续 5 次上限，稳定运行 5 分钟清零）、
`nextCrashCount(...)`。

## 5. 日志人话翻译 `translateLog`

```java
List<Diagnosis> list = JavaProjectCore.translateLog(logTail);
// Diagnosis: code / title / cause / nextStep（中文原因 + 下一步）
```

覆盖：依赖下载失败、JDK 版本不对、端口占用、数据库连不上、表不存在
（没导 SQL）、Redis 连不上、主类找不到、内存不足、测试失败、前端构建失败、
存储不足。只看日志最后 256KB，按严重程度排序去重；
没匹配到返回空列表（集成层原样展示日志尾巴），纯 `BUILD FAILURE` 有兜底文案。

## 6. 反向代理 `proxyOnce`

```java
ProxyOptions o = new ProxyOptions();
o.backendPort = javaServicePort;      // 固定端口，只连 127.0.0.1
o.remoteIp = clientIp;
o.scheme = "https";                   // 经隧道对外时填 https
ProxyResult r = JavaProjectCore.proxyOnce(clientIn, clientOut, o);
// 处理完关闭该连接（一请求一连接，响应带 Connection: close）
```

- 转发请求行/头/body（Content-Length 与 chunked 都支持，流式不全量缓冲），
  剥离 hop-by-hop 头（含 `Connection` 里点名的），注入
  `X-Forwarded-For/Host/Proto`、`X-Real-IP`；默认保留原 `Host`
  （Spring 生成链接更准），`rewriteHost=true` 可改成 `127.0.0.1:端口`。
- 响应流式转发（chunked 原样、Content-Length、或读到 EOF）；
  HEAD/204/304 不读 body。`Expect: 100-continue` 由代理直接应答。
- 安全：后端主机写死 `127.0.0.1`，请求行 absolute-form 的主机部分丢弃，
  `CONNECT` 拒绝——不会被当开放代理/SSRF。头上限与 HttpServerCore 一致
  （单行 8KB、总 64KB、100 个头）。
- 后端连不上→502 中文页，读超时且未写响应→504；不抛异常，看 `ProxyResult`。

与 HttpServerCore 的衔接方式（集成层二选一）：在站点类型为 Java 时，
把 accept 到的连接流直接交给 `proxyOnce`（最简单）；或在
`HttpServerCore.handleOne` 里加一个分支，把已读的请求头拼回去再调——
前者少一层解析，推荐前者。注意 `proxyOnce` 内部会包一层
`BufferedInputStream`，所以**同一连接不能再复用**，处理完必须关。

## 集成注意事项

1. **JDK/Maven/Gradle 本体不在本核心内**：集成层要准备运行时并把
   可执行文件路径填进 `BuildOptions`/`RunOptions`；识别时传
   `DetectOptions.bundledJdkMajor` 才能给出版本不匹配风险。
2. **构建是长任务**：首次下载依赖可能几十分钟，要有进度/取消/超时，
   日志落文件并用 `translateLog` 翻译失败原因；本地仓库放 APP 私有目录，
   不要放站点目录（会被 HTTP 暴露、也会被站点清理误删）。
3. **数据库先行**：`needsMysql` 时先建库（库名 `config.databaseName`）
   并导入 `sqlFiles` 再启动 Java，否则大概率表不存在/连不上。
4. **Redis**：`needsRedis` 但没有内置 Redis 时项目可能起不来，
   `runPlan` 的 notes 会说明，UI 要提前告知而不是等它崩。
5. **前端**：`frontends` 里 `hasDist=false` 的需要先构建前端
   （本核心不负责 npm），或把已构建 dist 作为静态站点与 Java 接口分开托管。
6. **端口**：Java 服务只听回环空闲口，对外端口/域名/隧道仍走现有
   HttpServerCore + TunnelCore 链路，代理层是两者之间的桥。
7. 本核心只用 Java 8 API 子集、`-source 11` 可编译，无第三方依赖；
   新增文件未改动任何现有文件。
