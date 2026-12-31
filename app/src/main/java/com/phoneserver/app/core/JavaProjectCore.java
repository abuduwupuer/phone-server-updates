package com.phoneserver.app.core;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Java 项目支持的纯核心逻辑：项目识别（Maven / Gradle / 可运行 jar /
 * 前端子项目 / SQL / Spring 配置）、构建计划、运行计划、就绪探测、
 * 崩溃重启退避、日志人话翻译、到本机 Java 服务的反向代理。
 *
 * 纯 Java、无 Android 依赖、无第三方库，只用 Java 8 API 子集，
 * 可在桌面 JVM 测试（tests/TestJavaProject.java）。
 * Android 层负责：解压、起进程（mvn / gradle / java）、起 MariaDB/Redis、
 * 把 HttpServerCore 的连接交给 {@link #proxyOnce}。
 *
 * 安全边界：
 * - 只读扫描，绝不执行项目里的任何代码（不跑 mvn/gradle/npm，不加载 jar 里的类）；
 * - 所有扫描都有深度 / 文件数 / 单文件大小上限，大项目不会卡死；
 * - 配置里的密码只记录"有没有"，不保存、不回显原值；
 * - 反向代理只连 127.0.0.1 的固定端口，请求目标里的主机部分一律丢弃，
 *   不会被当成开放代理 / SSRF 跳板。
 */
public final class JavaProjectCore {

    private JavaProjectCore() { }

    // ------------------------------------------------------------------
    // 扫描上限（防 39MB 级大项目 / node_modules 把手机卡死）
    // ------------------------------------------------------------------
    /** 目录扫描最大深度（站点根 = 0）。 */
    public static final int MAX_SCAN_DEPTH = 6;
    /** 一次识别最多看多少个文件条目，超了就停并在 risks 里说明。 */
    public static final int MAX_SCAN_ENTRIES = 20000;
    /** pom.xml / build.gradle / package.json / 配置文件单文件读取上限。 */
    public static final long MAX_TEXT_FILE_BYTES = 512L * 1024;
    /** 找 @SpringBootApplication 时最多读多少个 .java 文件。 */
    public static final int MAX_JAVA_FILES_SCANNED = 3000;
    /** SQL 文件列表最多记录多少个（只记路径，不读内容）。 */
    public static final int MAX_SQL_FILES = 200;
    /** jar 清单读取：只看这个大小以内的 jar（清单在文件头附近，超大 jar 也只读清单）。 */
    public static final long MAX_JAR_BYTES = 512L * 1024 * 1024;

    /** 扫描时跳过的目录名（构建产物 / 依赖 / IDE 元数据）。 */
    private static final Set<String> SKIP_DIRS = new HashSet<>(Arrays.asList(
            "node_modules", ".git", ".svn", ".hg", ".gradle", ".idea",
            ".settings", ".metadata", "__MACOSX", ".mvn/wrapper",
            "target", "build", "out", "bin", ".next", ".nuxt", "vendor"));

    // 项目类型（与 SiteStore.type 的字符串风格一致）
    public static final String KIND_NOT_JAVA = "NOT_JAVA";
    public static final String KIND_MAVEN = "JAVA_MAVEN";
    public static final String KIND_GRADLE = "JAVA_GRADLE";
    public static final String KIND_JAR = "JAVA_JAR";

    // 构建工具
    public static final String TOOL_NONE = "none";
    public static final String TOOL_MAVEN = "maven";
    public static final String TOOL_GRADLE = "gradle";
    public static final String TOOL_JAR = "jar"; // 已有可运行 jar，无需构建

    // ------------------------------------------------------------------
    // 识别结果
    // ------------------------------------------------------------------
    public static final class ModuleInfo {
        /** 相对项目根的路径，根模块为 ""，子模块如 "roncoo-admin"。 */
        public String relativePath = "";
        public String artifactId = "";
        public String packaging = "jar";
        public boolean hasSpringBootPlugin;
        public boolean hasMainClass;
        public String mainClass = "";
        public String finalName = "";
        /** 是否为可启动模块（含 spring-boot 插件或 @SpringBootApplication）。 */
        public boolean bootModule;
        // ---- v2.4 多服务 ----
        /** gateway / service / library。 */
        public String role = "library";
        /** spring.application.name，没写时用 artifactId/目录名推导。 */
        public String serviceName = "";
        public int javaVersion;
        public boolean needsMysql;
        public boolean needsRedis;
        public boolean needsNacos;
        public boolean hasGatewayDep;
        public boolean hasSeataDep;
        public boolean hasSentinelDep;
        public boolean hasFeignDep;
        /** 本模块自己的 Spring 配置（多服务时逐个解析）。 */
        public AppConfig config = new AppConfig();
        /** 网关本地路由 Path 断言（如 /course/**），无本地路由时为空。 */
        public final List<String> gatewayRoutePaths = new ArrayList<>();
    }

    public static final class FrontendInfo {
        public String relativePath = "";
        /** vue / react / angular / next / nuxt / unknown */
        public String framework = "unknown";
        public String packageName = "";
        public boolean hasBuildScript;
        /** 是否已有构建产物目录（dist / build / .output/public）。 */
        public boolean hasDist;
        public String distRelativePath = "";
        public boolean nodeModulesPresent;
    }

    public static final class AppConfig {
        /** 找到的配置文件（相对项目根路径）。 */
        public final List<String> configFiles = new ArrayList<>();
        /** 发现的 profile 名（application-dev.yml、文档内 on-profile 等）。 */
        public final List<String> profiles = new ArrayList<>();
        public String activeProfile = "";
        /** server.port，0 = 没写（Spring Boot 默认 8080）。 */
        public int serverPort;
        public String contextPath = "";
        public String datasourceUrl = "";
        public String datasourceUsername = "";
        public boolean datasourceHasPassword;
        /** 从 jdbc url 解析出的库名，可能为空。 */
        public String databaseName = "";
        /** mysql / mariadb / postgresql / h2 / sqlite / other / "" */
        public String databaseKind = "";
        public boolean needsMysql;
        public boolean needsRedis;
        public String redisHost = "";
        public int redisPort;
        public boolean redisHasPassword;
        /** 配置里出现的 ${占位符} 名（去重），提醒集成层可能要注入环境变量。 */
        public final List<String> placeholders = new ArrayList<>();
        // ---- v2.4 多服务 ----
        public String appName = "";
        public boolean needsNacos;
        public String nacosServerAddr = "";
        /** 网关路由 Path 断言原文（/course/** 等）。 */
        public final List<String> gatewayRoutePaths = new ArrayList<>();
        /** 网关路由 lb:// 目标服务名。 */
        public final List<String> gatewayRouteTargets = new ArrayList<>();
    }

    public static final class ProjectInfo {
        /** 站点根（传入的目录）。 */
        public File siteRoot;
        /** 真正的项目根（zip 里多套一层目录时指向内层），相对 siteRoot 的路径，"" = 本身。 */
        public String projectRootRel = "";
        public File projectRoot;
        public String kind = KIND_NOT_JAVA;
        public String buildTool = TOOL_NONE;
        public boolean isSpringBoot;
        public String springBootVersion = "";
        /** 项目要求的 Java 大版本（8 / 11 / 17 / 21），0 = 没识别到。 */
        public int javaVersion;
        public String artifactId = "";
        public String packaging = "";
        public boolean multiModule;
        public final List<ModuleInfo> modules = new ArrayList<>();
        /** 启动模块相对路径，"" = 根模块，null = 没找到。 */
        public String bootModuleRel;
        public String mainClass = "";
        public String finalName = "";
        /** 已有可运行 jar（相对 siteRoot 路径），没有为 null。 */
        public String runnableJarRel;
        public boolean jarIsSpringBoot;
        public final List<FrontendInfo> frontends = new ArrayList<>();
        /** SQL 文件（相对 siteRoot 路径），按"像初始化脚本"排序。 */
        public final List<String> sqlFiles = new ArrayList<>();
        public AppConfig config = new AppConfig();
        public boolean needsMysql;
        public boolean needsRedis;
        // ---- v2.4 多服务 ----
        /** 可运行服务数 >= 2（gateway + 业务服务等）。 */
        public boolean multiService;
        public boolean needsNacos;
        public boolean hasSeata;
        public boolean hasSentinel;
        /** 网关模块相对路径，null = 没有网关。 */
        public String gatewayModuleRel;
        /** 只有后端接口、没有可打开的前端页面（网址根路径给中文说明页）。 */
        public boolean backendOnly;
        /** 项目要求的 Java 版本高于内置 JDK（启动前拦截，别构建半天）。 */
        public boolean javaTooNew;
        public String javaTooNewText = "";
        /** 是否需要先构建（有源码构建文件且没有现成可运行 jar）。 */
        public boolean needsBuild;
        /** 给小白的一句话结论。 */
        public String summary = "";
        /** 风险 / 注意事项清单（中文人话）。 */
        public final List<String> risks = new ArrayList<>();
        /** 扫描是否因上限提前停止。 */
        public boolean scanTruncated;
        public int scannedEntries;
    }

    /** 识别选项。 */
    public static final class DetectOptions {
        /** APP 内置 JDK 大版本（0 = 不知道，不做版本风险判断）。 */
        public int bundledJdkMajor;
    }

    public static ProjectInfo detect(File siteRoot) {
        return detect(siteRoot, new DetectOptions());
    }

    /**
     * 识别站点根目录下的 Java 项目。只读、有界、不执行任何项目代码。
     * siteRoot 不存在 / 不是目录时返回 kind=NOT_JAVA 的结果，不抛异常。
     */
    public static ProjectInfo detect(File siteRoot, DetectOptions options) {
        ProjectInfo info = new ProjectInfo();
        info.siteRoot = siteRoot;
        info.projectRoot = siteRoot;
        if (siteRoot == null || !siteRoot.isDirectory()) {
            info.summary = "这个目录不存在或不是文件夹，没法识别 Java 项目。";
            return info;
        }
        if (options == null) options = new DetectOptions();

        // zip 常见多套一层：根目录没有构建文件、且只有一个子目录里有，就以内层为项目根。
        File root = unwrapSingleChild(siteRoot);
        info.projectRoot = root;
        info.projectRootRel = relPath(siteRoot, root);

        Scan scan = new Scan();
        scanDir(root, root, 0, scan);
        info.scannedEntries = scan.entries;
        info.scanTruncated = scan.truncated;

        // ---- 构建文件 ----
        PomInfo rootPom = null;
        if (scan.rootPom != null) rootPom = parsePom(scan.rootPom);
        GradleInfo gradle = null;
        if (scan.rootGradle != null) gradle = parseGradle(scan.rootGradle, scan.settingsGradle);

        // ---- 已有 jar ----
        JarInfo bestJar = pickRunnableJar(siteRoot, scan.jars);

        if (rootPom != null) {
            info.kind = KIND_MAVEN;
            info.buildTool = TOOL_MAVEN;
            applyPom(info, root, rootPom, scan);
        } else if (gradle != null) {
            info.kind = KIND_GRADLE;
            info.buildTool = TOOL_GRADLE;
            applyGradle(info, root, gradle, scan);
        } else if (bestJar != null) {
            info.kind = KIND_JAR;
            info.buildTool = TOOL_JAR;
        }

        if (bestJar != null) {
            info.runnableJarRel = relPath(siteRoot, bestJar.file);
            info.jarIsSpringBoot = bestJar.springBoot;
            if (info.mainClass.isEmpty()) info.mainClass = bestJar.mainClass;
            if (bestJar.springBoot) info.isSpringBoot = true;
            if (info.springBootVersion.isEmpty()) {
                info.springBootVersion = bestJar.springBootVersion;
            }
            if (info.javaVersion == 0) info.javaVersion = bestJar.buildJdkMajor;
        }

        // ---- 前端子项目 ----
        for (File pkg : scan.packageJsons) {
            FrontendInfo fe = parseFrontend(root, pkg);
            if (fe != null) info.frontends.add(fe);
        }

        // ---- SQL 文件 ----
        List<File> sqls = new ArrayList<>(scan.sqlFiles);
        Collections.sort(sqls, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return sqlScore(a) - sqlScore(b);
            }
        });
        for (File f : sqls) {
            if (info.sqlFiles.size() >= MAX_SQL_FILES) break;
            info.sqlFiles.add(relPath(siteRoot, f));
        }

        // ---- Spring 配置 ----
        info.config = parseAppConfigs(root, scan.configFiles);
        assignModuleConfigs(info, root, scan);

        // ---- 汇总需求 ----
        info.needsMysql = info.config.needsMysql
                || (rootPom != null && rootPom.depNeedsMysql && !info.multiService)
                || (gradle != null && gradle.depNeedsMysql && !info.multiService);
        info.needsRedis = info.config.needsRedis
                || (rootPom != null && rootPom.depNeedsRedis && !info.multiService)
                || (gradle != null && gradle.depNeedsRedis && !info.multiService);
        for (ModuleInfo mi : runnableModules(info)) {
            if (mi.needsMysql) info.needsMysql = true;
            if (mi.needsRedis) info.needsRedis = true;
            if (mi.needsNacos) info.needsNacos = true;
            if (mi.hasSeataDep) info.hasSeata = true;
            if (mi.hasSentinelDep) info.hasSentinel = true;
        }
        if (info.config.needsNacos) info.needsNacos = true;
        info.backendOnly = computeBackendOnly(info, root);
        info.needsBuild = (info.buildTool.equals(TOOL_MAVEN)
                || info.buildTool.equals(TOOL_GRADLE)) && bestJar == null;

        buildSummaryAndRisks(info, options);
        return info;
    }

    /** 根目录无构建文件且只有一个子目录含构建文件/jar 时，返回该子目录。 */
    private static File unwrapSingleChild(File siteRoot) {
        if (hasBuildMarker(siteRoot)) return siteRoot;
        File[] children = siteRoot.listFiles();
        if (children == null) return siteRoot;
        File found = null;
        int dirs = 0;
        for (File c : children) {
            if (!c.isDirectory()) continue;
            String n = c.getName();
            if (n.startsWith(".") || n.equals("__MACOSX")) continue;
            dirs++;
            if (hasBuildMarker(c)) {
                if (found != null) return siteRoot; // 多个候选，不猜
                found = c;
            }
        }
        return (found != null && dirs <= 3) ? found : siteRoot;
    }

    private static boolean hasBuildMarker(File dir) {
        if (new File(dir, "pom.xml").isFile()
                || new File(dir, "build.gradle").isFile()
                || new File(dir, "build.gradle.kts").isFile()) return true;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    return true;
                }
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // 有界扫描
    // ------------------------------------------------------------------
    private static final class Scan {
        int entries;
        boolean truncated;
        File rootPom;
        File rootGradle;
        File settingsGradle;
        final List<File> modulePoms = new ArrayList<>();      // 非根 pom.xml
        final List<File> moduleGradles = new ArrayList<>();   // 非根 build.gradle(.kts)
        final List<File> jars = new ArrayList<>();
        final List<File> packageJsons = new ArrayList<>();
        final List<File> sqlFiles = new ArrayList<>();
        final List<File> configFiles = new ArrayList<>();     // application*.yml/properties
    }

    private static void scanDir(File root, File dir, int depth, Scan scan) {
        if (scan.truncated || depth > MAX_SCAN_DEPTH) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        // 先文件后目录、按名排序，结果稳定可测
        Arrays.sort(children, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? 1 : -1;
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File f : children) {
            if (++scan.entries > MAX_SCAN_ENTRIES) { scan.truncated = true; return; }
            String name = f.getName();
            if (f.isDirectory()) {
                String lower = name.toLowerCase(Locale.ROOT);
                if (SKIP_DIRS.contains(lower) || name.startsWith(".")) {
                    // target/build 里可能有已构建好的 jar，单独浅扫一层
                    if (lower.equals("target") || lower.equals("build")) {
                        collectJarsShallow(f, scan);
                    }
                    continue;
                }
                scanDir(root, f, depth + 1, scan);
            } else if (f.isFile()) {
                classify(root, dir, f, depth, scan);
            }
        }
    }

    private static void collectJarsShallow(File dir, Scan scan) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (++scan.entries > MAX_SCAN_ENTRIES) { scan.truncated = true; return; }
            if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                scan.jars.add(f);
            } else if (f.isDirectory() && f.getName().equals("libs")) {
                collectJarsShallow(f, scan); // gradle build/libs
            }
        }
    }

    private static void classify(File root, File dir, File f, int depth, Scan scan) {
        String name = f.getName();
        String lower = name.toLowerCase(Locale.ROOT);
        boolean atRoot = dir.equals(root);
        if (name.equals("pom.xml")) {
            if (atRoot) scan.rootPom = f;
            else if (depth <= 4) scan.modulePoms.add(f);
        } else if (name.equals("build.gradle") || name.equals("build.gradle.kts")) {
            if (atRoot) scan.rootGradle = f;
            else if (depth <= 4) scan.moduleGradles.add(f);
        } else if (name.equals("settings.gradle") || name.equals("settings.gradle.kts")) {
            if (atRoot) scan.settingsGradle = f;
        } else if (name.equals("package.json")) {
            if (depth <= 4) scan.packageJsons.add(f);
        } else if (lower.endsWith(".jar")) {
            if (depth <= 3) scan.jars.add(f);
        } else if (lower.endsWith(".sql")) {
            if (scan.sqlFiles.size() < MAX_SQL_FILES * 2) scan.sqlFiles.add(f);
        } else if (isAppConfigName(lower)) {
            // 只认 resources / config / 根目录附近的，避免把测试配置当正式配置
            String rel = relPath(root, f).replace('\\', '/');
            if (rel.contains("src/test/")) return;
            if (depth <= 5) scan.configFiles.add(f);
        }
    }

    private static boolean isAppConfigName(String lower) {
        return lower.matches("application(-[a-z0-9_]+)?\\.(yml|yaml|properties)")
                || lower.matches("bootstrap(-[a-z0-9_]+)?\\.(yml|yaml|properties)");
    }

    /** SQL 排序：名字像初始化/建表脚本的靠前。 */
    private static int sqlScore(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        int score = 50;
        if (n.contains("init") || n.contains("schema") || n.contains("create")
                || n.contains("install") || n.contains("dump") || n.contains("all")) score -= 30;
        if (n.contains("data")) score -= 10;
        if (n.contains("update") || n.contains("upgrade") || n.contains("patch")) score += 20;
        return score;
    }

    // ------------------------------------------------------------------
    // Maven pom.xml 轻量解析（正则 + 属性表，不引 XML 库以保持可控上限）
    // ------------------------------------------------------------------
    private static final class PomInfo {
        String artifactId = "";
        String version = "";
        String packaging = "jar";
        String parentArtifactId = "";
        String parentVersion = "";
        String springBootVersion = "";
        int javaVersion;
        String finalName = "";
        boolean hasSpringBootPlugin;
        boolean depNeedsMysql;
        boolean depNeedsRedis;
        boolean depNeedsNacos;
        boolean depGateway;
        boolean depSeata;
        boolean depSentinel;
        boolean depFeign;
        boolean depSpringBootStarter;
        boolean depLoadBalancer;
        final List<String> modules = new ArrayList<>();
        final Map<String, String> properties = new LinkedHashMap<>();
    }

    private static PomInfo parsePom(File pomFile) {
        String xml = readTextCapped(pomFile);
        if (xml == null) return null;
        return parsePomText(xml);
    }

    static PomInfo parsePomText(String xmlRaw) {
        String xml = stripXmlComments(xmlRaw);
        PomInfo p = new PomInfo();

        // properties 先抽，后面占位符解析要用
        String propsBlock = firstGroup(xml, "(?s)<properties>(.*?)</properties>");
        if (propsBlock != null) {
            Matcher m = Pattern.compile("<([A-Za-z0-9_.-]+)>([^<]*)</\\1>").matcher(propsBlock);
            while (m.find()) p.properties.put(m.group(1), m.group(2).trim());
        }

        String parentBlock = firstGroup(xml, "(?s)<parent>(.*?)</parent>");
        if (parentBlock != null) {
            p.parentArtifactId = tagText(parentBlock, "artifactId");
            p.parentVersion = resolveProps(tagText(parentBlock, "version"), p);
            if (p.parentArtifactId.equals("spring-boot-starter-parent")) {
                p.springBootVersion = p.parentVersion;
            }
        }

        // 去掉 parent / properties / dependencies / build 块后，剩下的
        // 第一个 artifactId/version/packaging 才是项目自己的。
        String head = xml;
        head = head.replaceAll("(?s)<parent>.*?</parent>", " ");
        head = head.replaceAll("(?s)<properties>.*?</properties>", " ");
        head = head.replaceAll("(?s)<dependencyManagement>.*?</dependencyManagement>", " ");
        head = head.replaceAll("(?s)<dependencies>.*?</dependencies>", " ");
        head = head.replaceAll("(?s)<build>.*?</build>", " ");
        head = head.replaceAll("(?s)<profiles>.*?</profiles>", " ");
        p.artifactId = tagText(head, "artifactId");
        p.version = resolveProps(tagText(head, "version"), p);
        String packaging = tagText(head, "packaging");
        if (!packaging.isEmpty()) p.packaging = packaging;

        String modulesBlock = firstGroup(xml, "(?s)<modules>(.*?)</modules>");
        if (modulesBlock != null) {
            Matcher m = Pattern.compile("<module>\\s*([^<]+?)\\s*</module>").matcher(modulesBlock);
            while (m.find()) {
                String mod = resolveProps(m.group(1).trim(), p);
                if (!mod.isEmpty() && !mod.contains("${")) p.modules.add(mod);
            }
        }

        // Java 版本：java.version > maven.compiler.release > source/target
        p.javaVersion = firstJavaVersion(p,
                "java.version", "maven.compiler.release",
                "maven.compiler.source", "maven.compiler.target");
        if (p.javaVersion == 0) {
            String pluginCfg = firstGroup(xml,
                    "(?s)maven-compiler-plugin.*?<configuration>(.*?)</configuration>");
            if (pluginCfg != null) {
                p.javaVersion = parseJavaMajor(resolveProps(tagText(pluginCfg, "release"), p));
                if (p.javaVersion == 0) {
                    p.javaVersion = parseJavaMajor(resolveProps(tagText(pluginCfg, "source"), p));
                }
            }
        }

        // Spring Boot 版本的其它来源
        if (p.springBootVersion.isEmpty()) {
            String v = p.properties.get("spring-boot.version");
            if (v == null) v = p.properties.get("spring.boot.version");
            if (v != null) p.springBootVersion = resolveProps(v, p);
        }
        if (p.springBootVersion.isEmpty()) {
            // dependencyManagement 里 import spring-boot-dependencies 的版本
            Matcher m = Pattern.compile(
                    "(?s)spring-boot-dependencies</artifactId>\\s*<version>([^<]+)</version>")
                    .matcher(xml);
            if (m.find()) p.springBootVersion = resolveProps(m.group(1).trim(), p);
        }

        p.hasSpringBootPlugin = xml.contains("spring-boot-maven-plugin");
        String fn = firstGroup(xml, "<finalName>\\s*([^<]+?)\\s*</finalName>");
        if (fn != null) p.finalName = resolveProps(fn.trim(), p);

        // 依赖判断只看 <dependencies>（去掉 dependencyManagement，
        // 父 pom 里管版本不等于每个模块都用）；插件判断看全文。
        String depsOnly = xml.replaceAll(
                "(?s)<dependencyManagement>.*?</dependencyManagement>", " ");
        String lower = depsOnly.toLowerCase(Locale.ROOT);
        p.depNeedsMysql = lower.contains("mysql-connector") || lower.contains("mariadb-java-client");
        p.depNeedsRedis = lower.contains("spring-boot-starter-data-redis")
                || lower.contains("spring-data-redis") || lower.contains("jedis")
                || lower.contains("lettuce-core") || lower.contains("redisson");
        p.depNeedsNacos = lower.contains("nacos-discovery")
                || lower.contains("nacos-config")
                || lower.contains("spring-cloud-starter-alibaba-nacos");
        p.depGateway = lower.contains("spring-cloud-starter-gateway");
        p.depSeata = lower.contains("seata-spring-boot-starter")
                || lower.contains("spring-cloud-starter-alibaba-seata")
                || lower.contains("<artifactid>seata-");
        p.depSentinel = lower.contains("sentinel");
        p.depFeign = lower.contains("openfeign") || lower.contains("feign-core");
        p.depSpringBootStarter = lower.contains("spring-boot-starter");
        p.depLoadBalancer = lower.contains("spring-cloud-starter-loadbalancer")
                || lower.contains("spring-cloud-loadbalancer");
        return p;
    }

    private static void applyPom(ProjectInfo info, File root, PomInfo rootPom, Scan scan) {
        info.artifactId = rootPom.artifactId;
        info.packaging = rootPom.packaging;
        info.springBootVersion = rootPom.springBootVersion;
        info.javaVersion = rootPom.javaVersion;
        info.finalName = rootPom.finalName;
        info.multiModule = !rootPom.modules.isEmpty()
                || rootPom.packaging.equals("pom");

        Map<String, PomInfo> modulePoms = new LinkedHashMap<>();
        for (File f : scan.modulePoms) {
            String rel = relPath(root, f.getParentFile()).replace('\\', '/');
            PomInfo mp = parsePom(f);
            if (mp != null) modulePoms.put(rel, mp);
        }
        // v2.4 递归展开嵌套模块：roncoo 这类根 -> service(pom) ->
        // service-course/system/user，旧版只看一层会漏掉全部业务服务。
        // 以各层 <modules> 为准；扫描到但没被任何 <modules> 引用的 pom
        // （如 generator 工具模块）不纳入，避免误启动。
        List<String> moduleRels = new ArrayList<>();
        if (rootPom.modules.isEmpty()) {
            moduleRels.add("");
        } else {
            collectModuleRels("", rootPom, modulePoms, moduleRels, 0);
        }

        ModuleInfo boot = null;
        for (String rel : moduleRels) {
            ModuleInfo mi = new ModuleInfo();
            mi.relativePath = rel;
            PomInfo mp = rel.isEmpty() ? rootPom : modulePoms.get(rel);
            boolean springStarter = false;
            if (mp != null) {
                mi.artifactId = mp.artifactId;
                mi.packaging = mp.packaging;
                mi.hasSpringBootPlugin = mp.hasSpringBootPlugin;
                mi.finalName = mp.finalName;
                mi.javaVersion = mp.javaVersion > 0 ? mp.javaVersion
                        : rootPom.javaVersion;
                if (info.springBootVersion.isEmpty()) {
                    info.springBootVersion = mp.springBootVersion;
                }
                // 父 pom <dependencies> 会被子模块继承，一并算上
                boolean inherit = !rel.isEmpty();
                mi.needsMysql = mp.depNeedsMysql
                        || (inherit && rootPom.depNeedsMysql);
                mi.needsRedis = mp.depNeedsRedis
                        || (inherit && rootPom.depNeedsRedis);
                mi.needsNacos = mp.depNeedsNacos
                        || (inherit && rootPom.depNeedsNacos);
                mi.hasGatewayDep = mp.depGateway;
                mi.hasSeataDep = mp.depSeata
                        || (inherit && rootPom.depSeata);
                mi.hasSentinelDep = mp.depSentinel
                        || (inherit && rootPom.depSentinel);
                mi.hasFeignDep = mp.depFeign;
                springStarter = mp.depSpringBootStarter
                        || (inherit && rootPom.depSpringBootStarter);
                if (mi.javaVersion > info.javaVersion) {
                    info.javaVersion = mi.javaVersion;
                }
            }
            File moduleDir = rel.isEmpty() ? root : new File(root, rel);
            // pom 打包的父模块不找主类（子模块主类会被误认成它的）
            if (!"pom".equals(mi.packaging)) {
                String mainClass = findSpringBootMainClass(moduleDir);
                if (!mainClass.isEmpty()) {
                    mi.hasMainClass = true;
                    mi.mainClass = mainClass;
                }
            }
            mi.bootModule = !"pom".equals(mi.packaging)
                    && (mi.hasSpringBootPlugin
                    || (mi.hasMainClass && springStarter)
                    || (mi.hasMainClass && rel.isEmpty()));
            mi.role = !mi.bootModule ? "library"
                    : (mi.hasGatewayDep || looksLikeGateway(rel, mi.artifactId)
                            ? "gateway" : "service");
            mi.serviceName = deriveServiceName(mi);
            info.modules.add(mi);
            if (mi.bootModule && boot == null) boot = mi;
            if (mi.bootModule && mi.hasSpringBootPlugin && boot != null
                    && !boot.hasSpringBootPlugin) boot = mi;
        }
        // 入口优先网关（多服务时网址先进网关）
        for (ModuleInfo mi : info.modules) {
            if (mi.bootModule && "gateway".equals(mi.role)) { boot = mi; break; }
        }
        if (boot != null) {
            info.bootModuleRel = boot.relativePath;
            info.mainClass = boot.mainClass;
            if (info.finalName.isEmpty()) info.finalName = boot.finalName;
            info.isSpringBoot = true;
        }
        if (!info.springBootVersion.isEmpty()) info.isSpringBoot = true;
        if (rootPom.hasSpringBootPlugin) info.isSpringBoot = true;
    }

    private static void collectModuleRels(String parentRel, PomInfo parent,
            Map<String, PomInfo> modulePoms, List<String> out, int depth) {
        if (depth > 4) return;
        for (String mod : parent.modules) {
            String clean = mod.replace('\\', '/').replaceAll("/+$", "")
                    .replaceAll("^\\./", "");
            String rel = parentRel.isEmpty() ? clean : parentRel + "/" + clean;
            if (!out.contains(rel)) out.add(rel);
            PomInfo child = modulePoms.get(rel);
            if (child != null && !child.modules.isEmpty()) {
                collectModuleRels(rel, child, modulePoms, out, depth + 1);
            }
        }
    }

    static boolean looksLikeGateway(String rel, String artifactId) {
        String s = ((rel == null ? "" : rel) + "/" + (artifactId == null ? "" : artifactId))
                .toLowerCase(Locale.ROOT);
        return s.contains("gateway");
    }

    static String deriveServiceName(ModuleInfo mi) {
        if (mi.config != null && !mi.config.appName.isEmpty()) {
            return mi.config.appName;
        }
        if (!mi.artifactId.isEmpty()) return mi.artifactId;
        String rel = mi.relativePath;
        int slash = rel.lastIndexOf('/');
        return slash >= 0 ? rel.substring(slash + 1) : rel;
    }

    /** 可运行服务（boot 模块），网关排最后（启动顺序：业务先、网关后）。 */
    public static List<ModuleInfo> runnableModules(ProjectInfo info) {
        List<ModuleInfo> services = new ArrayList<>();
        List<ModuleInfo> gateways = new ArrayList<>();
        for (ModuleInfo mi : info.modules) {
            if (!mi.bootModule) continue;
            if ("gateway".equals(mi.role)) gateways.add(mi);
            else services.add(mi);
        }
        services.addAll(gateways);
        return services;
    }

    /** 逐模块解析 Spring 配置并汇总多服务标记。 */
    private static void assignModuleConfigs(ProjectInfo info, File root, Scan scan) {
        for (ModuleInfo mi : info.modules) {
            List<File> mine = new ArrayList<>();
            for (File f : scan.configFiles) {
                String rel = relPath(root, f).replace('\\', '/');
                // 归到最长匹配的模块目录下
                String owner = null;
                for (ModuleInfo cand : info.modules) {
                    String cr = cand.relativePath;
                    if (cr.isEmpty() || rel.startsWith(cr + "/")) {
                        if (owner == null || cr.length() > owner.length()) {
                            owner = cr;
                        }
                    }
                }
                if (mi.relativePath.equals(owner == null ? "" : owner)) {
                    mine.add(f);
                }
            }
            if (!mine.isEmpty()) mi.config = parseAppConfigs(root, mine);
            if (mi.config.needsMysql) mi.needsMysql = true;
            if (mi.config.needsRedis) mi.needsRedis = true;
            if (mi.config.needsNacos) mi.needsNacos = true;
            mi.gatewayRoutePaths.addAll(mi.config.gatewayRoutePaths);
            if (!mi.config.appName.isEmpty()) mi.serviceName = mi.config.appName;
            if (mi.bootModule && mi.gatewayRoutePaths.size() > 0
                    && !"gateway".equals(mi.role)
                    && !mi.config.gatewayRouteTargets.isEmpty()) {
                mi.role = "gateway";
            }
        }
        List<ModuleInfo> runnable = runnableModules(info);
        info.multiService = runnable.size() >= 2;
        for (ModuleInfo mi : runnable) {
            if ("gateway".equals(mi.role)) {
                info.gatewayModuleRel = mi.relativePath;
                break;
            }
        }
        if (info.multiService && info.gatewayModuleRel != null) {
            info.bootModuleRel = info.gatewayModuleRel;
        }
    }

    private static boolean computeBackendOnly(ProjectInfo info, File root) {
        if (!info.isSpringBoot) return false;
        for (FrontendInfo fe : info.frontends) if (fe.hasDist) return false;
        // 后端自带页面（static/public/templates 的 index）就不算纯后端
        for (ModuleInfo mi : runnableModules(info)) {
            File dir = mi.relativePath.isEmpty() ? root
                    : new File(root, mi.relativePath);
            String[] spots = {"src/main/resources/static/index.html",
                    "src/main/resources/public/index.html",
                    "src/main/resources/templates/index.html",
                    "src/main/resources/static/index.htm"};
            for (String spot : spots) {
                if (new File(dir, spot).isFile()) return false;
            }
        }
        if (info.multiService) return true;
        // 单服务：有前端子项目但没产物，或明确是 API 型（无页面）才提示；
        // 普通单体带模板已在上面排除。无前端信息时不武断。
        return !info.frontends.isEmpty();
    }

    /** 在模块 src/main/java 里找 @SpringBootApplication 主类（有界扫描）。 */
    private static String findSpringBootMainClass(File moduleDir) {
        File src = new File(moduleDir, "src/main/java");
        if (!src.isDirectory()) src = new File(moduleDir, "src");
        if (!src.isDirectory()) return "";
        List<File> javaFiles = new ArrayList<>();
        collectJavaFiles(src, 0, javaFiles);
        // 名字像 *Application.java 的优先读
        Collections.sort(javaFiles, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                boolean aa = a.getName().endsWith("Application.java");
                boolean bb = b.getName().endsWith("Application.java");
                if (aa != bb) return aa ? -1 : 1;
                return a.getPath().compareTo(b.getPath());
            }
        });
        int read = 0;
        for (File f : javaFiles) {
            if (++read > MAX_JAVA_FILES_SCANNED) break;
            String text = readTextCapped(f);
            if (text == null) continue;
            if (text.contains("@SpringBootApplication")
                    || text.contains("@SpringBootConfiguration")) {
                String pkg = firstGroup(text, "(?m)^\\s*package\\s+([A-Za-z0-9_.]+)\\s*;");
                String cls = f.getName().replaceAll("\\.java$", "");
                return (pkg == null || pkg.isEmpty()) ? cls : pkg + "." + cls;
            }
        }
        return "";
    }

    private static void collectJavaFiles(File dir, int depth, List<File> out) {
        if (depth > 12 || out.size() > MAX_JAVA_FILES_SCANNED * 2) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (f.isDirectory()) collectJavaFiles(f, depth + 1, out);
            else if (f.getName().endsWith(".java")) out.add(f);
        }
    }

    // ------------------------------------------------------------------
    // Gradle 轻量解析
    // ------------------------------------------------------------------
    private static final class GradleInfo {
        String springBootVersion = "";
        int javaVersion;
        boolean hasBootPlugin;
        boolean hasBootJar;
        boolean hasApplicationPlugin;
        String mainClass = "";
        boolean depNeedsMysql;
        boolean depNeedsRedis;
        boolean depNeedsNacos;
        boolean depGateway;
        boolean depSeata;
        boolean depSentinel;
        boolean depFeign;
        boolean depSpringBootStarter;
        final List<String> modules = new ArrayList<>();
    }

    private static GradleInfo parseGradle(File buildFile, File settingsFile) {
        String text = readTextCapped(buildFile);
        if (text == null) return null;
        GradleInfo g = new GradleInfo();
        String lower = text.toLowerCase(Locale.ROOT);

        g.hasBootPlugin = lower.contains("org.springframework.boot")
                || lower.contains("spring-boot-gradle-plugin");
        g.hasBootJar = lower.contains("bootjar");
        g.hasApplicationPlugin = lower.contains("id 'application'")
                || lower.contains("id(\"application\")") || lower.contains("apply plugin: 'application'");

        // Groovy: id 'org.springframework.boot' version '3.2.1'
        // Kotlin: id("org.springframework.boot") version "3.2.1"
        Matcher m = Pattern.compile(
                "org\\.springframework\\.boot[\"')]*\\s*(?:version\\s*)?[\"']([0-9][^\"']*)[\"']")
                .matcher(text);
        if (m.find()) g.springBootVersion = m.group(1);
        if (g.springBootVersion.isEmpty()) {
            m = Pattern.compile("spring-boot-gradle-plugin:([0-9][^'\"]*)").matcher(text);
            if (m.find()) g.springBootVersion = m.group(1);
        }

        // Java 版本：toolchain > sourceCompatibility > JavaVersion.VERSION_x
        m = Pattern.compile("JavaLanguageVersion\\.of\\((\\d+)\\)").matcher(text);
        if (m.find()) g.javaVersion = Integer.parseInt(m.group(1));
        if (g.javaVersion == 0) {
            m = Pattern.compile("sourceCompatibility\\s*=?\\s*['\"]?([0-9.]+)['\"]?").matcher(text);
            if (m.find()) g.javaVersion = parseJavaMajor(m.group(1));
        }
        if (g.javaVersion == 0) {
            m = Pattern.compile("JavaVersion\\.VERSION_([0-9_]+)").matcher(text);
            if (m.find()) g.javaVersion = parseJavaMajor(m.group(1).replace('_', '.'));
        }
        if (g.javaVersion == 0) {
            m = Pattern.compile("languageVersion\\s*=\\s*JavaLanguageVersion\\.of\\((\\d+)\\)")
                    .matcher(text);
            if (m.find()) g.javaVersion = Integer.parseInt(m.group(1));
        }

        m = Pattern.compile("mainClass(?:Name)?\\s*=?\\s*['\"]([A-Za-z0-9_.]+)['\"]").matcher(text);
        if (m.find()) g.mainClass = m.group(1);

        g.depNeedsMysql = lower.contains("mysql-connector") || lower.contains("mariadb-java-client");
        g.depNeedsRedis = lower.contains("spring-boot-starter-data-redis")
                || lower.contains("spring-data-redis") || lower.contains("jedis")
                || lower.contains("lettuce") || lower.contains("redisson");
        g.depNeedsNacos = lower.contains("nacos-discovery")
                || lower.contains("nacos-config")
                || lower.contains("spring-cloud-starter-alibaba-nacos");
        g.depGateway = lower.contains("spring-cloud-starter-gateway");
        g.depSeata = lower.contains("seata");
        g.depSentinel = lower.contains("sentinel");
        g.depFeign = lower.contains("openfeign");
        g.depSpringBootStarter = lower.contains("spring-boot-starter");

        if (settingsFile != null) {
            String settings = readTextCapped(settingsFile);
            if (settings != null) {
                Matcher im = Pattern.compile("include\\s*\\(?\\s*['\"]([^'\"]+)['\"]")
                        .matcher(settings);
                while (im.find()) {
                    String mod = im.group(1).replace(':', '/').replaceAll("^/+", "");
                    if (!mod.isEmpty()) g.modules.add(mod);
                }
            }
        }
        return g;
    }

    private static void applyGradle(ProjectInfo info, File root, GradleInfo g, Scan scan) {
        info.springBootVersion = g.springBootVersion;
        info.javaVersion = g.javaVersion;
        info.isSpringBoot = g.hasBootPlugin;
        info.multiModule = !g.modules.isEmpty();
        info.packaging = "jar";

        // 子模块各自的 build.gradle（v2.4：多服务 Gradle 同样识别）
        Map<String, GradleInfo> subGradles = new LinkedHashMap<>();
        for (File f : scan.moduleGradles) {
            String rel = relPath(root, f.getParentFile()).replace('\\', '/');
            GradleInfo sg = parseGradle(f, null);
            if (sg != null) subGradles.put(rel, sg);
        }
        List<String> rels = new ArrayList<>();
        rels.add("");
        for (String mod : g.modules) {
            if (!rels.contains(mod)) rels.add(mod);
        }
        // settings 没写全时，扫描到的子 build.gradle 也纳入
        for (String rel : subGradles.keySet()) {
            if (!rels.contains(rel)) rels.add(rel);
        }
        boolean rootIsApp = g.hasBootPlugin || g.hasBootJar
                || !findSpringBootMainClass(root).isEmpty();
        for (String rel : rels) {
            if (rel.isEmpty() && info.multiModule && !rootIsApp
                    && rels.size() > 1) {
                continue; // 根只是聚合工程
            }
            GradleInfo gi = rel.isEmpty() ? g : subGradles.get(rel);
            ModuleInfo mi = new ModuleInfo();
            mi.relativePath = rel;
            mi.artifactId = rel.isEmpty() ? "" : rel.substring(
                    rel.lastIndexOf('/') + 1);
            File dir = rel.isEmpty() ? root : new File(root, rel);
            String mc = gi != null && !gi.mainClass.isEmpty()
                    ? gi.mainClass : findSpringBootMainClass(dir);
            mi.mainClass = mc;
            mi.hasMainClass = !mc.isEmpty();
            mi.hasSpringBootPlugin = gi != null && gi.hasBootPlugin;
            if (gi != null) {
                mi.needsMysql = gi.depNeedsMysql;
                mi.needsRedis = gi.depNeedsRedis;
                mi.needsNacos = gi.depNeedsNacos;
                mi.hasGatewayDep = gi.depGateway;
                mi.hasSeataDep = gi.depSeata;
                mi.hasSentinelDep = gi.depSentinel;
                mi.hasFeignDep = gi.depFeign;
                mi.javaVersion = gi.javaVersion > 0 ? gi.javaVersion
                        : g.javaVersion;
                if (info.springBootVersion.isEmpty()) {
                    info.springBootVersion = gi.springBootVersion;
                }
                if (mi.javaVersion > info.javaVersion) {
                    info.javaVersion = mi.javaVersion;
                }
            }
            boolean starter = gi != null && gi.depSpringBootStarter;
            mi.bootModule = mi.hasSpringBootPlugin
                    || (gi != null && gi.hasBootJar)
                    || (mi.hasMainClass && starter)
                    || (mi.hasMainClass && rel.isEmpty());
            mi.role = !mi.bootModule ? "library"
                    : (mi.hasGatewayDep || looksLikeGateway(rel, mi.artifactId)
                            ? "gateway" : "service");
            mi.serviceName = deriveServiceName(mi);
            info.modules.add(mi);
            if (mi.bootModule && info.bootModuleRel == null) {
                info.bootModuleRel = rel;
                info.mainClass = mc;
            }
        }
        for (ModuleInfo mi : info.modules) {
            if (mi.bootModule && "gateway".equals(mi.role)) {
                info.bootModuleRel = mi.relativePath;
                info.mainClass = mi.mainClass;
                break;
            }
        }
        if (info.bootModuleRel != null) info.isSpringBoot = true;
    }

    // ------------------------------------------------------------------
    // 已有 jar：读清单判断可运行性（不加载任何类）
    // ------------------------------------------------------------------
    private static final class JarInfo {
        File file;
        String mainClass = "";
        boolean springBoot;
        String springBootVersion = "";
        int buildJdkMajor;
    }

    private static JarInfo pickRunnableJar(File siteRoot, List<File> jars) {
        JarInfo best = null;
        for (File f : jars) {
            if (!f.isFile() || f.length() > MAX_JAR_BYTES) continue;
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (n.endsWith("-sources.jar") || n.endsWith("-javadoc.jar")
                    || n.endsWith("-tests.jar") || n.startsWith("original-")) continue;
            JarInfo ji = readJarInfo(f);
            if (ji == null || ji.mainClass.isEmpty()) continue;
            if (best == null || jarScore(ji) > jarScore(best)) best = ji;
        }
        return best;
    }

    private static int jarScore(JarInfo ji) {
        int score = 0;
        if (ji.springBoot) score += 100;
        String path = ji.file.getPath().replace('\\', '/');
        if (path.contains("/target/") || path.contains("/build/libs/")) score += 10;
        score += (int) Math.min(50, ji.file.length() / (1024 * 1024)); // 大的更像 fat jar
        return score;
    }

    private static JarInfo readJarInfo(File jar) {
        JarFile jf = null;
        try {
            jf = new JarFile(jar);
            Manifest mf = jf.getManifest();
            if (mf == null) return null;
            Attributes a = mf.getMainAttributes();
            JarInfo ji = new JarInfo();
            ji.file = jar;
            String startClass = a.getValue("Start-Class");
            String mainClass = a.getValue("Main-Class");
            ji.springBoot = mainClass != null
                    && mainClass.startsWith("org.springframework.boot.loader");
            ji.mainClass = startClass != null && !startClass.trim().isEmpty()
                    ? startClass.trim()
                    : (mainClass == null ? "" : mainClass.trim());
            String sbv = a.getValue("Spring-Boot-Version");
            ji.springBootVersion = sbv == null ? "" : sbv.trim();
            String buildJdk = a.getValue("Build-Jdk-Spec");
            if (buildJdk == null) buildJdk = a.getValue("Build-Jdk");
            if (buildJdk != null) ji.buildJdkMajor = parseJavaMajor(buildJdk.trim());
            return ji;
        } catch (IOException | RuntimeException e) {
            return null;
        } finally {
            if (jf != null) try { jf.close(); } catch (IOException ignored) { }
        }
    }

    // ------------------------------------------------------------------
    // 前端子项目 package.json
    // ------------------------------------------------------------------
    private static FrontendInfo parseFrontend(File root, File pkgFile) {
        String text = readTextCapped(pkgFile);
        if (text == null) return null;
        File dir = pkgFile.getParentFile();
        FrontendInfo fe = new FrontendInfo();
        fe.relativePath = relPath(root, dir).replace('\\', '/');
        fe.packageName = jsonStringValue(text, "name");
        fe.hasBuildScript = Pattern.compile("\"build\"\\s*:").matcher(text).find();
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("\"vue\"") || lower.contains("@vue/")) fe.framework = "vue";
        else if (lower.contains("\"next\"")) fe.framework = "next";
        else if (lower.contains("\"nuxt\"")) fe.framework = "nuxt";
        else if (lower.contains("@angular/core")) fe.framework = "angular";
        else if (lower.contains("\"react\"")) fe.framework = "react";
        fe.nodeModulesPresent = new File(dir, "node_modules").isDirectory();
        String[] distNames = {"dist", "build", ".output/public", "out"};
        for (String d : distNames) {
            File dist = new File(dir, d);
            if (dist.isDirectory() && new File(dist, "index.html").isFile()) {
                fe.hasDist = true;
                fe.distRelativePath = (fe.relativePath.isEmpty() ? d
                        : fe.relativePath + "/" + d);
                break;
            }
        }
        return fe;
    }

    /** 从 package.json 文本里粗取一个字符串字段（够用，不做完整 JSON 解析）。 */
    private static String jsonStringValue(String json, String key) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key)
                + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : "";
    }

    // ------------------------------------------------------------------
    // application.yml / .properties 解析
    // ------------------------------------------------------------------
    private static AppConfig parseAppConfigs(File root, List<File> configFiles) {
        AppConfig cfg = new AppConfig();
        // 排序：主配置在前，profile 配置在后（后者覆盖前者，与 Spring 一致的近似）
        List<File> sorted = new ArrayList<>(configFiles);
        Collections.sort(sorted, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return configOrder(a.getName()) - configOrder(b.getName());
            }
        });
        Map<String, String> merged = new LinkedHashMap<>();
        for (File f : sorted) {
            String text = readTextCapped(f);
            if (text == null) continue;
            cfg.configFiles.add(relPath(root, f).replace('\\', '/'));
            String profile = profileFromFileName(f.getName());
            if (!profile.isEmpty() && !cfg.profiles.contains(profile)) {
                cfg.profiles.add(profile);
            }
            String lower = f.getName().toLowerCase(Locale.ROOT);
            if (lower.endsWith(".properties")) {
                merged.putAll(parsePropertiesText(text));
            } else {
                merged.putAll(parseYamlText(text, cfg));
            }
            // 网关路由是 YAML 列表，轻量解析器会跳过列表项，原文正则补抓
            Matcher lb = Pattern.compile("lb://([A-Za-z0-9_.-]+)").matcher(text);
            while (lb.find()) {
                if (!cfg.gatewayRouteTargets.contains(lb.group(1))) {
                    cfg.gatewayRouteTargets.add(lb.group(1));
                }
            }
            Matcher path = Pattern.compile("Path=([^\\s,\\]'\"]+)").matcher(text);
            while (path.find()) {
                String v = path.group(1).trim();
                if (v.startsWith("/") && !cfg.gatewayRoutePaths.contains(v)) {
                    cfg.gatewayRoutePaths.add(v);
                }
            }
        }
        applyConfigMap(cfg, merged);
        return cfg;
    }

    private static int configOrder(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        int score = lower.startsWith("bootstrap") ? 0 : 10;
        if (!profileFromFileName(name).isEmpty()) score += 5;
        return score;
    }

    private static String profileFromFileName(String name) {
        Matcher m = Pattern.compile("(?i)^(application|bootstrap)-([a-z0-9_]+)\\.")
                .matcher(name);
        return m.find() ? m.group(2) : "";
    }

    /** .properties：key=value / key: value，# ! 注释，续行不处理（配置里少见）。 */
    static Map<String, String> parsePropertiesText(String text) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String rawLine : text.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue;
            int eq = line.indexOf('=');
            int colon = line.indexOf(':');
            int cut = eq > 0 ? eq : colon;
            if (cut <= 0) continue;
            String key = line.substring(0, cut).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(cut + 1).trim();
            out.put(key, stripQuotes(value));
        }
        return out;
    }

    /**
     * YAML 轻量解析：缩进栈拍平成 dotted key，只取标量值。
     * 支持多文档（--- 分隔）与 spring.config.activate.on-profile /
     * spring.profiles 记录 profile 名；列表项（- x）跳过。
     * 不支持锚点/复杂结构——识别用途够用，解析不到就当没写。
     */
    static Map<String, String> parseYamlText(String text, AppConfig cfg) {
        Map<String, String> out = new LinkedHashMap<>();
        List<String> keyStack = new ArrayList<>();
        List<Integer> indentStack = new ArrayList<>();
        for (String rawLine : text.split("\\r?\\n")) {
            String noComment = stripYamlComment(rawLine);
            if (noComment.trim().equals("---")) {
                keyStack.clear();
                indentStack.clear();
                continue;
            }
            if (noComment.trim().isEmpty()) continue;
            int indent = 0;
            while (indent < noComment.length() && noComment.charAt(indent) == ' ') indent++;
            String line = noComment.trim();
            if (line.startsWith("- ") || line.equals("-")) continue; // 列表项跳过
            int colon = findYamlColon(line);
            if (colon <= 0) continue;
            String key = stripQuotes(line.substring(0, colon).trim())
                    .toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            while (!indentStack.isEmpty()
                    && indentStack.get(indentStack.size() - 1) >= indent) {
                indentStack.remove(indentStack.size() - 1);
                keyStack.remove(keyStack.size() - 1);
            }
            keyStack.add(key);
            indentStack.add(indent);
            if (!value.isEmpty()) {
                String fullKey = joinKeys(keyStack);
                out.put(fullKey, stripQuotes(value));
                if (cfg != null && (fullKey.equals("spring.config.activate.on-profile")
                        || fullKey.equals("spring.profiles"))) {
                    String profile = stripQuotes(value);
                    if (!profile.isEmpty() && !cfg.profiles.contains(profile)) {
                        cfg.profiles.add(profile);
                    }
                }
            }
        }
        return out;
    }

    private static String joinKeys(List<String> keys) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) sb.append('.');
            sb.append(keys.get(i));
        }
        return sb.toString();
    }

    /** YAML 里 key: value 的冒号位置（值里可含 :// 等，取第一个后跟空格或行尾的冒号）。 */
    private static int findYamlColon(String line) {
        for (int i = 0; i < line.length(); i++) {
            if (line.charAt(i) == ':'
                    && (i + 1 >= line.length() || line.charAt(i + 1) == ' ')) {
                return i;
            }
        }
        return -1;
    }

    private static String stripYamlComment(String line) {
        boolean inSingle = false, inDouble = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\'' && !inDouble) inSingle = !inSingle;
            else if (c == '"' && !inSingle) inDouble = !inDouble;
            else if (c == '#' && !inSingle && !inDouble
                    && (i == 0 || line.charAt(i - 1) == ' ')) {
                return line.substring(0, i);
            }
        }
        return line;
    }

    private static void applyConfigMap(AppConfig cfg, Map<String, String> m) {
        cfg.serverPort = parsePort(resolvePlaceholder(m.get("server.port"), cfg));
        String ctx = resolvePlaceholder(m.get("server.servlet.context-path"), cfg);
        if (ctx == null) ctx = resolvePlaceholder(m.get("server.context-path"), cfg);
        cfg.contextPath = normalizeContextPath(ctx);
        cfg.activeProfile = nullToEmpty(
                resolvePlaceholder(m.get("spring.profiles.active"), cfg));

        cfg.datasourceUrl = nullToEmpty(
                resolvePlaceholder(m.get("spring.datasource.url"), cfg));
        if (cfg.datasourceUrl.isEmpty()) {
            cfg.datasourceUrl = nullToEmpty(
                    resolvePlaceholder(m.get("spring.datasource.jdbc-url"), cfg));
        }
        cfg.datasourceUsername = nullToEmpty(
                resolvePlaceholder(m.get("spring.datasource.username"), cfg));
        String pw = m.get("spring.datasource.password");
        cfg.datasourceHasPassword = pw != null && !pw.trim().isEmpty();
        resolvePlaceholder(pw, cfg); // 只为记录占位符名，密码原值不保存
        parseJdbcUrl(cfg);

        // Redis：Spring Boot 3 用 spring.data.redis，2.x 用 spring.redis，两边都看
        String redisHost = firstNonEmpty(
                resolvePlaceholder(m.get("spring.data.redis.host"), cfg),
                resolvePlaceholder(m.get("spring.redis.host"), cfg));
        String redisPort = firstNonEmpty(
                resolvePlaceholder(m.get("spring.data.redis.port"), cfg),
                resolvePlaceholder(m.get("spring.redis.port"), cfg));
        cfg.redisHost = nullToEmpty(redisHost);
        cfg.redisPort = parsePort(redisPort);
        String redisPw = firstNonEmpty(m.get("spring.data.redis.password"),
                m.get("spring.redis.password"));
        cfg.redisHasPassword = redisPw != null && !redisPw.trim().isEmpty();
        resolvePlaceholder(redisPw, cfg); // 同上，只记录占位符名
        cfg.needsRedis = !cfg.redisHost.isEmpty() || cfg.redisPort > 0
                || m.containsKey("spring.data.redis.host")
                || m.containsKey("spring.redis.host");
        if (cfg.needsRedis && cfg.redisPort == 0) cfg.redisPort = 6379;

        cfg.appName = nullToEmpty(
                resolvePlaceholder(m.get("spring.application.name"), cfg));
        String nacosAddr = firstNonEmpty(
                resolvePlaceholder(m.get("spring.cloud.nacos.discovery.server-addr"), cfg),
                resolvePlaceholder(m.get("spring.cloud.nacos.config.server-addr"), cfg));
        if (nacosAddr == null || nacosAddr.isEmpty()) {
            nacosAddr = resolvePlaceholder(
                    m.get("spring.cloud.nacos.server-addr"), cfg);
        }
        cfg.nacosServerAddr = nullToEmpty(nacosAddr);
        String configImport = nullToEmpty(m.get("spring.config.import"));
        cfg.needsNacos = !cfg.nacosServerAddr.isEmpty()
                || configImport.toLowerCase(Locale.ROOT).contains("nacos")
                || hasKeyPrefix(m, "spring.cloud.nacos.");
    }

    private static boolean hasKeyPrefix(Map<String, String> m, String prefix) {
        for (String k : m.keySet()) if (k.startsWith(prefix)) return true;
        return false;
    }

    private static void parseJdbcUrl(AppConfig cfg) {
        String url = cfg.datasourceUrl;
        if (url == null || url.isEmpty()) return;
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("jdbc:mysql:")) { cfg.databaseKind = "mysql"; cfg.needsMysql = true; }
        else if (lower.startsWith("jdbc:mariadb:")) { cfg.databaseKind = "mariadb"; cfg.needsMysql = true; }
        else if (lower.startsWith("jdbc:postgresql:")) cfg.databaseKind = "postgresql";
        else if (lower.startsWith("jdbc:h2:")) cfg.databaseKind = "h2";
        else if (lower.startsWith("jdbc:sqlite:")) cfg.databaseKind = "sqlite";
        else if (lower.startsWith("jdbc:")) cfg.databaseKind = "other";
        // jdbc:mysql://host:3306/dbname?params → dbname
        Matcher m = Pattern.compile("(?i)jdbc:[a-z0-9]+://[^/]+/([^?;/]+)").matcher(url);
        if (m.find()) cfg.databaseName = m.group(1).trim();
    }

    /**
     * 处理 ${VAR:default} 占位符：记录变量名，有默认值就用默认值，
     * 没默认值返回 ""（表示运行时靠环境变量注入）。
     */
    private static String resolvePlaceholder(String value, AppConfig cfg) {
        if (value == null) return null;
        String v = value.trim();
        Matcher m = Pattern.compile("\\$\\{([^}]+)}").matcher(v);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String inside = m.group(1);
            int colon = inside.indexOf(':');
            String name = colon >= 0 ? inside.substring(0, colon) : inside;
            String def = colon >= 0 ? inside.substring(colon + 1) : "";
            if (cfg != null && !name.isEmpty() && !cfg.placeholders.contains(name)) {
                cfg.placeholders.add(name);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(def));
        }
        m.appendTail(sb);
        return sb.toString().trim();
    }

    private static String normalizeContextPath(String ctx) {
        if (ctx == null) return "";
        String c = ctx.trim();
        if (c.isEmpty() || c.equals("/")) return "";
        if (!c.startsWith("/")) c = "/" + c;
        while (c.endsWith("/")) c = c.substring(0, c.length() - 1);
        return c;
    }

    private static int parsePort(String s) {
        if (s == null) return 0;
        try {
            int p = Integer.parseInt(s.trim());
            return (p >= 1 && p <= 65535) ? p : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------
    // 一句话结论 + 风险清单
    // ------------------------------------------------------------------
    private static void buildSummaryAndRisks(ProjectInfo info, DetectOptions options) {
        List<String> risks = info.risks;
        if (info.kind.equals(KIND_NOT_JAVA)) {
            info.summary = "没识别到 Java 项目（没有 pom.xml、build.gradle 或可运行的 jar），"
                    + "可能这是静态/PHP 站点，或者源码还没解压完整。";
            return;
        }

        StringBuilder sb = new StringBuilder();
        if (info.kind.equals(KIND_MAVEN)) {
            sb.append(info.multiModule ? "多模块 Maven 项目" : "Maven 项目");
        } else if (info.kind.equals(KIND_GRADLE)) {
            sb.append(info.multiModule ? "多模块 Gradle 项目" : "Gradle 项目");
        } else {
            sb.append("已有可运行的 jar 包");
        }
        if (info.isSpringBoot) {
            sb.append("，Spring Boot");
            if (!info.springBootVersion.isEmpty()) sb.append(' ').append(info.springBootVersion);
        }
        if (info.javaVersion > 0) sb.append("，需要 Java ").append(info.javaVersion);
        if (info.multiService) {
            sb.append("，共 ").append(runnableModules(info).size())
                    .append(" 个服务一起运行");
            if (info.gatewayModuleRel != null) sb.append("（含网关入口）");
        }
        if (info.needsMysql) sb.append("，需要 MySQL 数据库");
        if (info.needsRedis) sb.append("，需要 Redis");
        if (info.needsNacos) sb.append("，原需 Nacos 注册/配置中心");
        if (!info.frontends.isEmpty()) {
            sb.append("，带 ").append(info.frontends.size()).append(" 个前端子项目");
        }
        sb.append(info.needsBuild
                ? "；需要先构建（下载依赖+打包）才能运行。"
                : "；可以直接启动。");
        info.summary = sb.toString();

        if (info.scanTruncated) {
            risks.add("项目文件太多，识别时只看了前 " + MAX_SCAN_ENTRIES
                    + " 个条目，结果可能不完整。");
        }
        if (!info.projectRootRel.isEmpty()) {
            risks.add("项目源码在子目录「" + info.projectRootRel + "」里，已自动定位。");
        }
        if (options.bundledJdkMajor > 0 && info.javaVersion > options.bundledJdkMajor) {
            info.javaTooNew = true;
            info.javaTooNewText = "这个项目需要 Java " + info.javaVersion
                    + "，但 APP 内置的是 Java " + options.bundledJdkMajor
                    + "，跑不起来。已在构建前停下，不浪费你的时间；"
                    + "请换用 Java " + options.bundledJdkMajor
                    + " 版本的源码，或等 APP 内置更新的 Java。";
            risks.add(info.javaTooNewText);
        }
        if (info.multiService) {
            risks.add("这是多服务项目，APP 会把 " + runnableModules(info).size()
                    + " 个服务一起构建、一起启动（业务服务先、网关最后），"
                    + "手机内存占用比单服务大，启动也更慢，请插电并关掉占内存的应用。");
        }
        if (info.needsNacos) {
            risks.add("项目原需 Nacos 注册/配置中心。手机上不另起 Nacos："
                    + "APP 会关掉注册/配置中心，让服务之间在本机直连；"
                    + "只存在 Nacos 里的配置（网关路由、数据源等）拿不到，"
                    + "APP 会用本地配置加自动注入的数据库/缓存连接补齐，"
                    + "网关没有本地路由时会按服务名自动补路由。");
        }
        if (info.hasSeata) {
            risks.add("项目带 Seata 分布式事务，手机上没有 Seata 服务端，"
                    + "APP 会关掉它；普通增删改不受影响，跨服务事务一致性不再保证。");
        }
        if (info.backendOnly) {
            risks.add("这个包只有后端接口、没有网页页面（前端是另一个工程）。"
                    + "网址打开会先看到中文说明和接口路径，不会是空白页；"
                    + "想要完整页面，需要把前端工程的构建产物另外上传。");
        }
        if (info.isSpringBoot && info.springBootVersion.startsWith("3.")
                && info.javaVersion > 0 && info.javaVersion < 17) {
            risks.add("Spring Boot 3 需要 Java 17 起步，配置里写的 Java 版本偏低，"
                    + "实际以 17 为准。");
        }
        if (info.needsBuild && info.bootModuleRel == null) {
            risks.add("没找到启动模块（没有 spring-boot 插件，也没有 "
                    + "@SpringBootApplication 主类），构建后可能没有可运行的 jar。");
        }
        if (info.needsMysql) {
            if (!info.config.databaseName.isEmpty()) {
                risks.add("需要 MySQL 数据库「" + info.config.databaseName
                        + "」，启动前要先建库"
                        + (info.sqlFiles.isEmpty() ? "。" : "并导入 SQL 脚本。"));
            } else {
                risks.add("需要 MySQL 数据库，但配置里没解析到库名，启动前请确认。");
            }
        }
        if (!info.config.databaseKind.isEmpty()
                && !info.config.databaseKind.equals("mysql")
                && !info.config.databaseKind.equals("mariadb")
                && !info.config.databaseKind.equals("h2")
                && !info.config.databaseKind.equals("sqlite")) {
            risks.add("项目用的是 " + info.config.databaseKind
                    + " 数据库，APP 内置的是 MariaDB，可能连不上。");
        }
        if (info.needsRedis) {
            risks.add("需要 Redis（缓存/会话），没有 Redis 服务时项目可能启动失败或登录异常。");
        }
        for (FrontendInfo fe : info.frontends) {
            if (!fe.hasDist) {
                risks.add("前端子项目「" + (fe.relativePath.isEmpty() ? "根目录" : fe.relativePath)
                        + "」还没有构建产物（dist），需要先构建前端，"
                        + "否则打开页面可能是空白或只有接口。");
            }
        }
        if (info.needsBuild) {
            risks.add("首次构建要联网下载依赖，可能需要几分钟到几十分钟，"
                    + "请保持网络畅通、不要锁屏杀后台。");
        }
        if (!info.config.placeholders.isEmpty()) {
            risks.add("配置里有环境变量占位符 " + info.config.placeholders
                    + "，没注入时会用默认值或启动失败。");
        }
        if (!info.sqlFiles.isEmpty() && info.needsMysql) {
            risks.add("发现 " + info.sqlFiles.size() + " 个 SQL 文件，首次运行前通常要导入："
                    + info.sqlFiles.get(0) + " 等。");
        }
    }

    // ------------------------------------------------------------------
    // 构建计划
    // ------------------------------------------------------------------
    /** Maven 镜像选择。 */
    public static final String MIRROR_OFFICIAL = "official";
    public static final String MIRROR_ALIYUN = "aliyun";
    public static final String MIRROR_TENCENT = "tencent";
    public static final String MIRROR_HUAWEI = "huawei";

    public static final class BuildOptions {
        /** mvn 可执行文件路径（APP 内置 Maven 的 bin/mvn），为空用 "mvn"。 */
        public String mvnExecutable = "";
        /** gradle 可执行文件路径，为空时优先项目 wrapper，其次 "gradle"。 */
        public String gradleExecutable = "";
        public String javaHome = "";
        /** official / aliyun / tencent / huawei */
        public String mirror = MIRROR_ALIYUN;
        /** 本地仓库目录（放 APP 私有目录，别放站点目录里对外暴露）。 */
        public File localRepoDir;
        /** 生成的 settings.xml 落盘位置（集成层负责写文件）。 */
        public File settingsFile;
        public boolean skipTests = true;
        public boolean offline;
        public final List<String> extraArgs = new ArrayList<>();
    }

    public static final class BuildPlan {
        public boolean needsBuild;
        public List<String> command = new ArrayList<>();
        public File workingDir;
        public Map<String, String> env = new LinkedHashMap<>();
        /** 需要写入 settingsFile 的内容，null = 不用写。 */
        public String settingsXmlContent;
        public File settingsFile;
        /** 构建后去哪里找 jar（人话说明 + findBuiltJar 的规则）。 */
        public String artifactHint = "";
        public final List<String> notes = new ArrayList<>();
    }

    /** 按识别结果生成构建计划。已有 jar / 非 Java 项目返回 needsBuild=false。 */
    public static BuildPlan buildPlan(ProjectInfo info, BuildOptions options) {
        if (options == null) options = new BuildOptions();
        BuildPlan plan = new BuildPlan();
        plan.workingDir = info.projectRoot;
        if (!info.needsBuild) {
            plan.needsBuild = false;
            plan.notes.add(info.runnableJarRel != null
                    ? "已有可运行 jar，不需要构建。"
                    : "不是需要构建的 Java 项目。");
            return plan;
        }
        plan.needsBuild = true;
        if (!options.javaHome.isEmpty()) plan.env.put("JAVA_HOME", options.javaHome);
        if (info.buildTool.equals(TOOL_MAVEN)) {
            buildMavenPlan(info, options, plan);
        } else {
            buildGradlePlan(info, options, plan);
        }
        return plan;
    }

    private static void buildMavenPlan(ProjectInfo info, BuildOptions o, BuildPlan plan) {
        String mvn = o.mvnExecutable.isEmpty() ? "mvn" : o.mvnExecutable;
        plan.command.add(mvn);
        plan.command.add("-B");            // batch 模式，无交互
        plan.command.add("-ntp");          // 不刷下载进度条，日志干净
        if (o.settingsFile != null) {
            plan.settingsFile = o.settingsFile;
            plan.settingsXmlContent = mavenSettingsXml(o.mirror, o.localRepoDir);
            plan.command.add("-s");
            plan.command.add(o.settingsFile.getAbsolutePath());
        } else if (o.localRepoDir != null) {
            plan.command.add("-Dmaven.repo.local=" + o.localRepoDir.getAbsolutePath());
        }
        if (o.offline) plan.command.add("-o");
        // 多服务：一次构建全部可运行模块（-am 带上 common/feign 等依赖）；
        // 单服务多模块：只构建启动模块及其依赖，省时间（行为不变）
        List<ModuleInfo> runnable = runnableModules(info);
        if (info.multiService && runnable.size() >= 2) {
            StringBuilder pl = new StringBuilder();
            for (ModuleInfo mi : runnable) {
                if (mi.relativePath.isEmpty()) continue;
                if (pl.length() > 0) pl.append(',');
                pl.append(mi.relativePath);
            }
            if (pl.length() > 0) {
                plan.command.add("-pl");
                plan.command.add(pl.toString());
                plan.command.add("-am");
                plan.notes.add("多服务项目：一次构建全部 " + runnable.size()
                        + " 个服务及其依赖模块（" + pl + "）。");
            }
        } else if (info.multiModule && info.bootModuleRel != null
                && !info.bootModuleRel.isEmpty()) {
            plan.command.add("-pl");
            plan.command.add(info.bootModuleRel);
            plan.command.add("-am");
            plan.notes.add("多模块项目：只构建启动模块 " + info.bootModuleRel + " 及其依赖模块。");
        }
        if (o.skipTests) plan.command.add("-DskipTests");
        plan.command.addAll(o.extraArgs);
        plan.command.add("package");
        plan.artifactHint = (info.bootModuleRel == null || info.bootModuleRel.isEmpty()
                ? "target/*.jar" : info.bootModuleRel + "/target/*.jar")
                + "（排除 -sources/-javadoc/original- 开头的）";
        plan.notes.add("首次构建会下载依赖，慢是正常的；失败多半是网络或 JDK 版本问题，"
                + "看日志翻译。");
    }

    private static void buildGradlePlan(ProjectInfo info, BuildOptions o, BuildPlan plan) {
        File wrapper = new File(info.projectRoot, "gradlew");
        String gradle;
        if (!o.gradleExecutable.isEmpty()) {
            gradle = o.gradleExecutable;
        } else if (wrapper.isFile()) {
            gradle = wrapper.getAbsolutePath();
            plan.notes.add("使用项目自带的 Gradle wrapper（首次会下载对应版本 Gradle）。");
        } else {
            gradle = "gradle";
            plan.notes.add("项目没有 gradlew，使用 APP 内置 Gradle，版本不匹配时可能构建失败。");
        }
        plan.command.add(gradle);
        plan.command.add("--no-daemon");   // 手机上别留常驻 daemon 吃内存
        plan.command.add("--console=plain");
        if (o.localRepoDir != null) {
            plan.env.put("GRADLE_USER_HOME", o.localRepoDir.getAbsolutePath());
        }
        if (o.offline) plan.command.add("--offline");
        List<ModuleInfo> runnable = runnableModules(info);
        if (info.multiService && runnable.size() >= 2) {
            for (ModuleInfo mi : runnable) {
                plan.command.add(mi.relativePath.isEmpty() ? "bootJar"
                        : ":" + mi.relativePath.replace('/', ':') + ":bootJar");
            }
            plan.notes.add("多服务项目：一次构建全部 " + runnable.size() + " 个服务。");
        } else {
            String task = "bootJar";
            if (info.multiModule && info.bootModuleRel != null
                    && !info.bootModuleRel.isEmpty()) {
                task = ":" + info.bootModuleRel.replace('/', ':') + ":bootJar";
            } else if (!info.isSpringBoot) {
                task = "jar";
            }
            plan.command.add(task);
        }
        if (o.skipTests) {
            plan.command.add("-x");
            plan.command.add("test");
        }
        plan.command.addAll(o.extraArgs);
        plan.artifactHint = (info.bootModuleRel == null || info.bootModuleRel.isEmpty()
                ? "build/libs/*.jar" : info.bootModuleRel + "/build/libs/*.jar")
                + "（排除 -sources/-javadoc/-plain）";
    }

    /** 生成 Maven settings.xml：本地仓库 + 可选国内镜像（只镜像 central）。 */
    public static String mavenSettingsXml(String mirror, File localRepoDir) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<settings xmlns=\"http://maven.apache.org/SETTINGS/1.0.0\">\n");
        if (localRepoDir != null) {
            sb.append("  <localRepository>")
              .append(xmlEscape(localRepoDir.getAbsolutePath()))
              .append("</localRepository>\n");
        }
        String mirrorUrl = mirrorUrl(mirror);
        if (mirrorUrl != null) {
            sb.append("  <mirrors>\n    <mirror>\n")
              .append("      <id>").append(xmlEscape(mirror)).append("-central</id>\n")
              .append("      <mirrorOf>central</mirrorOf>\n")
              .append("      <url>").append(mirrorUrl).append("</url>\n")
              .append("    </mirror>\n  </mirrors>\n");
        }
        sb.append("</settings>\n");
        return sb.toString();
    }

    public static String mirrorUrl(String mirror) {
        if (mirror == null) return null;
        switch (mirror) {
            case MIRROR_ALIYUN:
                return "https://maven.aliyun.com/repository/public";
            case MIRROR_TENCENT:
                return "https://mirrors.cloud.tencent.com/nexus/repository/maven-public/";
            case MIRROR_HUAWEI:
                return "https://repo.huaweicloud.com/repository/maven/";
            default:
                return null; // official：不写镜像，走 Maven Central
        }
    }

    /**
     * 构建后定位产物 jar：启动模块 target/（Maven）或 build/libs/（Gradle），
     * 排除 -sources/-javadoc/-tests/-plain 与 original- 前缀；
     * 优先 finalName 命中，其次 Spring Boot fat jar，其次最新修改的。
     * 找不到返回 null。
     */
    public static File findBuiltJar(ProjectInfo info) {
        List<File> candidates = builtJarCandidates(info);
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    public static List<File> builtJarCandidates(ProjectInfo info) {
        List<File> dirs = new ArrayList<>();
        String bootRel = info.bootModuleRel == null ? "" : info.bootModuleRel;
        File bootDir = bootRel.isEmpty() ? info.projectRoot
                : new File(info.projectRoot, bootRel);
        dirs.add(new File(bootDir, "target"));
        dirs.add(new File(bootDir, "build/libs"));
        if (!bootRel.isEmpty()) {
            dirs.add(new File(info.projectRoot, "target"));
            dirs.add(new File(info.projectRoot, "build/libs"));
        }
        final List<File> jars = new ArrayList<>();
        for (File dir : dirs) {
            File[] files = dir.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (!f.isFile()) continue;
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (!n.endsWith(".jar")) continue;
                if (n.endsWith("-sources.jar") || n.endsWith("-javadoc.jar")
                        || n.endsWith("-tests.jar") || n.endsWith("-plain.jar")
                        || n.startsWith("original-")) continue;
                jars.add(f);
            }
        }
        final String finalName = info.finalName;
        Collections.sort(jars, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return jarCandidateScore(b, finalName) - jarCandidateScore(a, finalName);
            }
        });
        return jars;
    }

    private static int jarCandidateScore(File f, String finalName) {
        int score = 0;
        String name = f.getName();
        if (finalName != null && !finalName.isEmpty()
                && name.equals(finalName + ".jar")) score += 1000;
        JarInfo ji = readJarInfo(f);
        if (ji != null && ji.springBoot) score += 500;
        else if (ji != null && !ji.mainClass.isEmpty()) score += 200;
        score += (int) Math.min(100, f.length() / (1024 * 1024));
        // 同分时新的优先：把 mtime 压进低位不可靠，改用单独比较不现实，
        // 这里用分钟级时间戳做弱排序信号。
        score += (int) Math.min(50, Math.max(0,
                (System.currentTimeMillis() - f.lastModified()) / 60000L) * -1 + 50);
        return score;
    }

    /** 构建后定位某个模块的产物 jar（多服务逐个找）。 */
    public static File findBuiltJarForModule(ProjectInfo info, ModuleInfo module) {
        File dir = module.relativePath.isEmpty() ? info.projectRoot
                : new File(info.projectRoot, module.relativePath);
        List<File> jars = new ArrayList<>();
        for (String sub : new String[]{"target", "build/libs"}) {
            File[] files = new File(dir, sub).listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (!f.isFile()) continue;
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (!n.endsWith(".jar") || n.endsWith("-sources.jar")
                        || n.endsWith("-javadoc.jar") || n.endsWith("-tests.jar")
                        || n.endsWith("-plain.jar") || n.startsWith("original-")) {
                    continue;
                }
                jars.add(f);
            }
        }
        if (jars.isEmpty()) return null;
        final String finalName = module.finalName;
        Collections.sort(jars, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return jarCandidateScore(b, finalName)
                        - jarCandidateScore(a, finalName);
            }
        });
        return jars.get(0);
    }

    // ------------------------------------------------------------------
    // v2.4 多服务编排计划（纯逻辑：端口/内存/注入参数，集成层负责起进程）
    // ------------------------------------------------------------------
    public static final class ServicePlan {
        public ModuleInfo module;
        public String serviceName = "";
        public String role = "service";
        public int port;
        public int heapMb;
        public File jarFile;
        /** 启动顺序，0 起；业务服务在前、网关最后。 */
        public int startOrder;
        /** 注入的 -D 系统属性（不含 -Xmx/-jar，集成层拼命令）。 */
        public final List<String> systemProps = new ArrayList<>();
        public final Map<String, String> env = new LinkedHashMap<>();
        public String healthPath = "/";
        public final List<String> notes = new ArrayList<>();
    }

    public static final class MultiOptions {
        public int deviceRamMb;
        /** 集成层探好的空闲端口（按启动顺序取用）；不够时从 basePort 往后补。 */
        public final List<Integer> freePorts = new ArrayList<>();
        public int basePort = 18080;
        public int mysqlPort = MariaDbCore.DEFAULT_PORT;
        public String mysqlDatabase = "";
        public String mysqlUsername = "";
        public String mysqlPassword = "";
        public int redisPort;
        public String redisPassword = "";
        public String activeProfile = "";
        /** 模块相对路径 -> jar（构建产物）。 */
        public final Map<String, File> jarsByModule = new LinkedHashMap<>();
    }

    /** 多服务总堆预算：还要给系统、MariaDB、Valkey 和 APP 本身留内存。 */
    public static int totalHeapBudgetMb(int deviceRamMb) {
        if (deviceRamMb <= 0) return 1024;
        if (deviceRamMb <= 2048) return 512;
        if (deviceRamMb <= 3072) return 768;
        if (deviceRamMb <= 4096) return 1024;
        if (deviceRamMb <= 6144) return 1536;
        if (deviceRamMb <= 8192) return 2048;
        return 3072;
    }

    /**
     * 生成多服务编排计划：端口互不冲突、每服务堆上限、总数受预算控制；
     * 关 Nacos/Seata、SimpleDiscoveryClient 本机直连（网关 lb:// 与
     * Feign 按服务名都能解析到 127.0.0.1 端口）；网关无本地路由时
     * 按服务短名补路由；数据源/Redis 逐服务注入（网关不注入数据源）。
     */
    public static List<ServicePlan> multiServicePlan(ProjectInfo info,
            MultiOptions o) {
        if (o == null) o = new MultiOptions();
        List<ModuleInfo> runnable = runnableModules(info);
        List<ServicePlan> plans = new ArrayList<>();
        if (runnable.isEmpty()) return plans;

        // 端口分配：优先用集成层探好的空闲端口，去重
        Set<Integer> used = new HashSet<>();
        List<Integer> ports = new ArrayList<>();
        for (Integer p : o.freePorts) {
            if (p != null && p >= 1024 && p <= 65535 && used.add(p)) {
                ports.add(p);
            }
        }
        int next = Math.max(1024, o.basePort);
        while (ports.size() < runnable.size()) {
            if (used.add(next)) ports.add(next);
            next++;
        }

        // 内存分配：网关权重小、业务服务权重大，总数不超预算；
        // 服务太多时压到下限并在 notes 里说清（可能 OOM，不假装够用）
        int budget = totalHeapBudgetMb(o.deviceRamMb);
        int totalWeight = 0;
        for (ModuleInfo mi : runnable) {
            totalWeight += "gateway".equals(mi.role) ? 2 : 3;
        }
        for (int i = 0; i < runnable.size(); i++) {
            ModuleInfo mi = runnable.get(i);
            ServicePlan sp = new ServicePlan();
            sp.module = mi;
            sp.serviceName = mi.serviceName.isEmpty()
                    ? deriveServiceName(mi) : mi.serviceName;
            sp.role = mi.role;
            sp.port = ports.get(i);
            sp.startOrder = i;
            sp.jarFile = o.jarsByModule.get(mi.relativePath);
            int weight = "gateway".equals(mi.role) ? 2 : 3;
            int heap = budget * weight / Math.max(1, totalWeight);
            int cap = "gateway".equals(mi.role) ? 384 : 768;
            sp.heapMb = Math.max(160, Math.min(cap, heap / 32 * 32));
            sp.healthPath = mi.config.contextPath.isEmpty()
                    ? "/" : mi.config.contextPath + "/";
            plans.add(sp);
        }
        int totalHeap = 0;
        for (ServicePlan sp : plans) totalHeap += sp.heapMb;
        if (totalHeap > budget) {
            for (ServicePlan sp : plans) {
                sp.notes.add("服务较多、手机内存有限：每服务堆已压到下限附近，"
                        + "总堆约 " + totalHeap + "MB 超过建议预算 " + budget
                        + "MB，可能启动慢或被系统杀掉；关掉占内存的应用、插电再试。");
            }
        }

        // 注入参数（需要全部端口先定下来，才能互相直连）
        for (ServicePlan sp : plans) {
            ModuleInfo mi = sp.module;
            List<String> props = sp.systemProps;
            props.add("-Dserver.port=" + sp.port);
            props.add("-Dserver.address=127.0.0.1");
            if (!sp.serviceName.isEmpty()) {
                props.add("-Dspring.application.name=" + sp.serviceName);
            }
            String profile = !o.activeProfile.isEmpty() ? o.activeProfile
                    : (!mi.config.activeProfile.isEmpty()
                            ? mi.config.activeProfile
                            : info.config.activeProfile);
            if (!profile.isEmpty()) {
                props.add("-Dspring.profiles.active=" + profile);
            }
            if (info.needsNacos || mi.needsNacos) {
                // 不起 Nacos 服务端：关注册/配置中心，服务名走本机静态实例表
                props.add("-Dspring.cloud.nacos.discovery.enabled=false");
                props.add("-Dspring.cloud.nacos.discovery.register-enabled=false");
                props.add("-Dspring.cloud.nacos.config.enabled=false");
                props.add("-Dspring.cloud.nacos.config.import-check.enabled=false");
                props.add("-Dspring.cloud.bootstrap.enabled=false");
                props.add("-Dspring.cloud.discovery.enabled=true");
                for (ServicePlan other : plans) {
                    if (other.serviceName.isEmpty()) continue;
                    props.add("-Dspring.cloud.discovery.client.simple.instances."
                            + other.serviceName + "[0].uri=http://127.0.0.1:"
                            + other.port);
                }
                sp.notes.add("已关 Nacos 注册/配置中心，服务之间在本机直连。");
            }
            if (mi.hasSeataDep || info.hasSeata) {
                props.add("-Dseata.enabled=false");
                props.add("-Dspring.cloud.alibaba.seata.enabled=false");
            }
            if (mi.hasSentinelDep) {
                props.add("-Dspring.cloud.sentinel.eager=false");
            }
            // 网关无本地路由（路由只存在 Nacos 里时）：按服务短名补路由，
            // 直连本机端口，不依赖负载均衡组件是否存在
            if ("gateway".equals(sp.role) && mi.gatewayRoutePaths.isEmpty()) {
                int idx = 0;
                for (ServicePlan other : plans) {
                    if ("gateway".equals(other.role)) continue;
                    String shortName = shortServiceName(other.serviceName,
                            other.module.relativePath);
                    if (shortName.isEmpty()) continue;
                    for (String prefix : new String[]{"spring.cloud.gateway",
                            "spring.cloud.gateway.server.webflux"}) {
                        String base = "-D" + prefix + ".routes[" + idx + "].";
                        props.add(base + "id=phoneserver-" + shortName);
                        props.add(base + "uri=http://127.0.0.1:" + other.port);
                        props.add(base + "predicates[0]=Path=/" + shortName + "/**");
                        String base2 = "-D" + prefix + ".routes[" + (idx + 1) + "].";
                        props.add(base2 + "id=phoneserver-api-" + shortName);
                        props.add(base2 + "uri=http://127.0.0.1:" + other.port);
                        props.add(base2 + "predicates[0]=Path=/api/" + shortName + "/**");
                        props.add(base2 + "filters[0]=StripPrefix=1");
                    }
                    idx += 2;
                }
                if (idx > 0) {
                    sp.notes.add("网关本地没有路由配置，已按服务名自动补路由"
                            + "（/服务短名/** 与 /api/服务短名/**）。");
                }
            }
            // 数据源/Redis：逐服务注入，网关通常不需要数据源
            String db = !o.mysqlDatabase.isEmpty() ? o.mysqlDatabase
                    : (!mi.config.databaseName.isEmpty()
                            ? mi.config.databaseName : info.config.databaseName);
            boolean wantDb = mi.needsMysql
                    || (info.needsMysql && !"gateway".equals(sp.role)
                            && mi.config.needsMysql);
            if (wantDb && !db.isEmpty() && !o.mysqlUsername.isEmpty()) {
                String url = "jdbc:mysql://127.0.0.1:" + o.mysqlPort + "/" + db
                        + "?useUnicode=true&characterEncoding=utf8&useSSL=false"
                        + "&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true";
                sp.env.put("SPRING_DATASOURCE_URL", url);
                sp.env.put("SPRING_DATASOURCE_USERNAME", o.mysqlUsername);
                sp.env.put("SPRING_DATASOURCE_PASSWORD", o.mysqlPassword);
                // Druid 等连接池也认这组名字
                sp.env.put("SPRING_DATASOURCE_DRUID_URL", url);
                sp.env.put("SPRING_DATASOURCE_DRUID_USERNAME", o.mysqlUsername);
                sp.env.put("SPRING_DATASOURCE_DRUID_PASSWORD", o.mysqlPassword);
            }
            if ((mi.needsRedis || info.needsRedis) && o.redisPort > 0) {
                sp.env.put("SPRING_DATA_REDIS_HOST", "127.0.0.1");
                sp.env.put("SPRING_DATA_REDIS_PORT", String.valueOf(o.redisPort));
                sp.env.put("SPRING_REDIS_HOST", "127.0.0.1");
                sp.env.put("SPRING_REDIS_PORT", String.valueOf(o.redisPort));
                if (!o.redisPassword.isEmpty()) {
                    sp.env.put("SPRING_DATA_REDIS_PASSWORD", o.redisPassword);
                    sp.env.put("SPRING_REDIS_PASSWORD", o.redisPassword);
                }
            }
            sp.env.put("TZ", "Asia/Shanghai");
        }
        return plans;
    }

    /** roncoo-education-service-course -> course；普通名字取最后一段。 */
    public static String shortServiceName(String serviceName, String moduleRel) {
        String s = serviceName == null ? "" : serviceName.trim();
        if (s.isEmpty() && moduleRel != null) {
            int slash = moduleRel.lastIndexOf('/');
            s = slash >= 0 ? moduleRel.substring(slash + 1) : moduleRel;
        }
        String lower = s.toLowerCase(Locale.ROOT);
        int marker = lower.lastIndexOf("-service-");
        if (marker >= 0) return s.substring(marker + "-service-".length());
        if (lower.endsWith("-service")) {
            return s.substring(0, s.length() - "-service".length());
        }
        int dash = s.lastIndexOf('-');
        return dash > 0 ? s.substring(dash + 1) : s;
    }

    /** 入口服务（网关优先，否则第一个业务服务）。 */
    public static ServicePlan entryPlan(List<ServicePlan> plans) {
        for (ServicePlan sp : plans) {
            if ("gateway".equals(sp.role)) return sp;
        }
        return plans.isEmpty() ? null : plans.get(0);
    }

    /**
     * 纯后端说明页：网址根路径打开时给人看的中文说明（不是空白/404）。
     * serviceLines 每行「服务名（角色）：状态」，apiPaths 为接口路径提示。
     */
    public static String backendOnlyPageHtml(String projectSummary,
            List<String> serviceLines, List<String> apiPaths) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
          .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
          .append("<title>后端已启动</title></head>")
          .append("<body style=\"font-family:sans-serif;padding:24px;line-height:1.7;max-width:720px;margin:auto\">")
          .append("<h2>后端已经启动了</h2>")
          .append("<p>你打开的这个网址是<strong>后端接口服务</strong>，它本身没有网页页面，")
          .append("所以这里不是空白页、也不是出错了。</p>");
        if (projectSummary != null && !projectSummary.isEmpty()) {
            sb.append("<p>").append(HttpServerCore.escapeHtml(projectSummary))
              .append("</p>");
        }
        if (serviceLines != null && !serviceLines.isEmpty()) {
            sb.append("<h3>正在运行的服务</h3><ul>");
            for (String line : serviceLines) {
                sb.append("<li>").append(HttpServerCore.escapeHtml(line))
                  .append("</li>");
            }
            sb.append("</ul>");
        }
        if (apiPaths != null && !apiPaths.isEmpty()) {
            sb.append("<h3>接口路径（示例）</h3><ul>");
            for (String path : apiPaths) {
                sb.append("<li><code>").append(HttpServerCore.escapeHtml(path))
                  .append("</code></li>");
            }
            sb.append("</ul><p>把上面的路径接在这个网址后面，就是接口地址。</p>");
        }
        sb.append("<h3>想要能看的页面怎么办</h3>")
          .append("<p>这类项目的前端（网页）是另一个工程，不在这个压缩包里。")
          .append("把前端工程构建好的产物（通常是 dist 文件夹）另外上传，")
          .append("或把完整的前后端包发过来，就能看到完整页面。</p>")
          .append("</body></html>");
        return sb.toString();
    }

    /** 接口路径提示：网关本地路由优先，否则按服务短名推导。 */
    public static List<String> apiPathHints(ProjectInfo info) {
        List<String> out = new ArrayList<>();
        for (ModuleInfo mi : runnableModules(info)) {
            for (String path : mi.gatewayRoutePaths) {
                if (!out.contains(path)) out.add(path);
            }
        }
        if (out.isEmpty()) {
            for (ModuleInfo mi : runnableModules(info)) {
                if ("gateway".equals(mi.role)) continue;
                String shortName = shortServiceName(mi.serviceName,
                        mi.relativePath);
                if (!shortName.isEmpty()) out.add("/" + shortName + "/**");
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 运行计划
    // ------------------------------------------------------------------
    public static final class RunOptions {
        /** java 可执行文件路径，为空用 "java"。 */
        public String javaExecutable = "";
        /** 要运行的 jar（构建产物或已有 jar）。 */
        public File jarFile;
        /** 分配给 Java 服务的本机空闲端口（只听 127.0.0.1，靠反向代理对外）。 */
        public int port;
        /** 设备总内存 MB，决定 -Xmx 分档；0 = 按 4GB 档。 */
        public int deviceRamMb;
        /** 内置 MariaDB 连接信息（集成层填），为空则不注入数据源环境变量。 */
        public int mysqlPort = MariaDbCore.DEFAULT_PORT;
        public String mysqlDatabase = "";
        public String mysqlUsername = "";
        public String mysqlPassword = "";
        /** 内置 Redis 连接信息，redisPort=0 表示不注入。 */
        public int redisPort;
        public String redisPassword = "";
        /** 日志文件（集成层把进程输出重定向到这里）。 */
        public File logFile;
        /** 覆盖 profile，为空用配置里的 active。 */
        public String activeProfile = "";
        public final List<String> extraJvmArgs = new ArrayList<>();
        public final List<String> extraAppArgs = new ArrayList<>();
    }

    public static final class RunPlan {
        public List<String> command = new ArrayList<>();
        public Map<String, String> env = new LinkedHashMap<>();
        public File workingDir;
        public File logFile;
        public int port;
        public int heapMb;
        /** 就绪探测路径（含 context-path）。 */
        public String healthPath = "/";
        public final List<String> notes = new ArrayList<>();
    }

    /** 按设备内存给 JVM 堆分档：手机还要留给系统/MariaDB/Redis。 */
    public static int heapMbForRam(int deviceRamMb) {
        if (deviceRamMb <= 0) return 512;
        if (deviceRamMb <= 2048) return 256;
        if (deviceRamMb <= 3072) return 384;
        if (deviceRamMb <= 4096) return 512;
        if (deviceRamMb <= 6144) return 768;
        if (deviceRamMb <= 8192) return 1024;
        return 1536;
    }

    public static RunPlan runPlan(ProjectInfo info, RunOptions o) {
        if (o == null) o = new RunOptions();
        RunPlan plan = new RunPlan();
        plan.workingDir = info.projectRoot;
        plan.logFile = o.logFile;
        plan.port = o.port;
        plan.heapMb = heapMbForRam(o.deviceRamMb);
        plan.healthPath = info.config.contextPath.isEmpty()
                ? "/" : info.config.contextPath + "/";

        String java = o.javaExecutable.isEmpty() ? "java" : o.javaExecutable;
        plan.command.add(java);
        plan.command.add("-Xms" + Math.max(64, plan.heapMb / 4) + "m");
        plan.command.add("-Xmx" + plan.heapMb + "m");
        plan.command.add("-Dfile.encoding=UTF-8");
        plan.command.add("-Duser.timezone=Asia/Shanghai");
        if (o.port > 0) {
            // 只听回环：对外暴露走 HttpServerCore 反向代理，不直接开公网口
            plan.command.add("-Dserver.port=" + o.port);
            plan.command.add("-Dserver.address=127.0.0.1");
            plan.env.put("SERVER_PORT", String.valueOf(o.port));
        }
        String profile = !o.activeProfile.isEmpty()
                ? o.activeProfile : info.config.activeProfile;
        if (!profile.isEmpty()) {
            plan.command.add("-Dspring.profiles.active=" + profile);
        }
        plan.command.addAll(o.extraJvmArgs);
        plan.command.add("-jar");
        plan.command.add(o.jarFile == null ? "" : o.jarFile.getAbsolutePath());
        plan.command.addAll(o.extraAppArgs);

        // 数据源：指向内置 MariaDB，覆盖项目配置里的外部地址
        String db = !o.mysqlDatabase.isEmpty() ? o.mysqlDatabase
                : info.config.databaseName;
        if (info.needsMysql && !db.isEmpty() && !o.mysqlUsername.isEmpty()) {
            String url = "jdbc:mysql://127.0.0.1:" + o.mysqlPort + "/" + db
                    + "?useUnicode=true&characterEncoding=utf8&useSSL=false"
                    + "&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true";
            plan.env.put("SPRING_DATASOURCE_URL", url);
            plan.env.put("SPRING_DATASOURCE_USERNAME", o.mysqlUsername);
            plan.env.put("SPRING_DATASOURCE_PASSWORD", o.mysqlPassword);
            plan.notes.add("已把数据源指向内置 MariaDB 的库「" + db + "」，"
                    + "请确认库已创建并导入 SQL。");
        } else if (info.needsMysql) {
            plan.notes.add("项目需要 MySQL，但没拿到内置数据库的库名/账号，"
                    + "将使用项目配置里的地址，可能连不上。");
        }
        if (info.needsRedis && o.redisPort > 0) {
            // Boot 3 与 Boot 2 的环境变量名都注入，互不影响
            plan.env.put("SPRING_DATA_REDIS_HOST", "127.0.0.1");
            plan.env.put("SPRING_DATA_REDIS_PORT", String.valueOf(o.redisPort));
            plan.env.put("SPRING_REDIS_HOST", "127.0.0.1");
            plan.env.put("SPRING_REDIS_PORT", String.valueOf(o.redisPort));
            if (!o.redisPassword.isEmpty()) {
                plan.env.put("SPRING_DATA_REDIS_PASSWORD", o.redisPassword);
                plan.env.put("SPRING_REDIS_PASSWORD", o.redisPassword);
            }
            plan.notes.add("已把 Redis 指向本机内置 Redis（端口 " + o.redisPort + "）。");
        } else if (info.needsRedis) {
            plan.notes.add("项目需要 Redis，但没有可用的内置 Redis 端口，"
                    + "将使用项目配置里的地址，可能连不上。");
        }
        plan.env.put("TZ", "Asia/Shanghai");
        return plan;
    }

    // ------------------------------------------------------------------
    // 就绪探测（纯状态机，集成层负责真去连端口/发 HTTP）
    // ------------------------------------------------------------------
    public interface Probe {
        boolean processAlive();
        /** TCP 能否连上服务端口。 */
        boolean portOpen();
        /** GET healthPath 的 HTTP 状态码，连不上返回 -1。 */
        int httpStatus();
    }

    public enum Readiness { WAITING, READY, FAILED_PROCESS_EXITED, TIMEOUT }

    public static final class ReadinessChecker {
        private final long startedAtMs;
        private final long timeoutMs;
        private Readiness state = Readiness.WAITING;
        private int lastHttpStatus = -1;

        public ReadinessChecker(long startedAtMs, long timeoutMs) {
            this.startedAtMs = startedAtMs;
            this.timeoutMs = timeoutMs > 0 ? timeoutMs : 120000L;
        }

        /**
         * 轮询一次。判定：进程死了 → 失败；HTTP 有响应（哪怕 404，
         * 说明 Spring 已起来）→ 就绪；超时 → TIMEOUT。
         * 5xx 不算就绪（可能还在初始化），继续等到超时。
         */
        public Readiness poll(long nowMs, Probe probe) {
            if (state != Readiness.WAITING) return state;
            if (!probe.processAlive()) {
                state = Readiness.FAILED_PROCESS_EXITED;
                return state;
            }
            if (probe.portOpen()) {
                int status = probe.httpStatus();
                lastHttpStatus = status;
                if (status >= 200 && status < 500) {
                    state = Readiness.READY;
                    return state;
                }
            }
            if (nowMs - startedAtMs >= timeoutMs) state = Readiness.TIMEOUT;
            return state;
        }

        /** 建议的下次轮询间隔：前期密、后期疏。 */
        public long nextPollDelayMs(long nowMs) {
            long elapsed = nowMs - startedAtMs;
            if (elapsed < 10000) return 500;
            if (elapsed < 60000) return 1000;
            return 2000;
        }

        public int lastHttpStatus() { return lastHttpStatus; }

        public String describe() {
            switch (state) {
                case READY: return "Java 服务已就绪。";
                case FAILED_PROCESS_EXITED:
                    return "Java 进程已经退出了，看运行日志找原因（常见：数据库/Redis 连不上、端口被占）。";
                case TIMEOUT:
                    return "等了 " + (timeoutMs / 1000) + " 秒服务还没响应，"
                            + "可能卡在连数据库/Redis，或内存不足启动太慢，看运行日志。";
                default: return "Java 服务启动中…";
            }
        }
    }

    // ------------------------------------------------------------------
    // 崩溃重启退避（纯逻辑）
    // ------------------------------------------------------------------
    public static final class RestartPolicy {
        public static final int MAX_CONSECUTIVE_RESTARTS = 5;
        /** 稳定运行超过这个时长后崩溃，计数清零。 */
        public static final long STABLE_UPTIME_MS = 5 * 60 * 1000L;

        /** 第 attempt 次（从 1 起）重启前等多久。 */
        public static long backoffDelayMs(int attempt) {
            long[] table = {2000, 5000, 10000, 20000, 40000, 60000};
            if (attempt < 1) attempt = 1;
            return table[Math.min(attempt - 1, table.length - 1)];
        }

        /**
         * 是否还该自动重启。consecutiveCrashes 是含本次的连续崩溃数，
         * lastUptimeMs 是本次进程活了多久。
         */
        public static boolean shouldRestart(int consecutiveCrashes, long lastUptimeMs) {
            if (lastUptimeMs >= STABLE_UPTIME_MS) return true;
            return consecutiveCrashes <= MAX_CONSECUTIVE_RESTARTS;
        }

        /** 崩溃后更新连续计数（稳定运行过则重置为 1）。 */
        public static int nextCrashCount(int previousCount, long lastUptimeMs) {
            if (lastUptimeMs >= STABLE_UPTIME_MS) return 1;
            return previousCount + 1;
        }
    }

    // ------------------------------------------------------------------
    // 构建 / 运行日志人话翻译
    // ------------------------------------------------------------------
    public static final class Diagnosis {
        public String code = "";
        public String title = "";
        public String cause = "";
        public String nextStep = "";
    }

    private static final class LogPattern {
        final String code, title, cause, nextStep;
        final String[] needles;      // 任一命中（小写匹配）
        LogPattern(String code, String title, String cause, String nextStep,
                   String... needles) {
            this.code = code; this.title = title; this.cause = cause;
            this.nextStep = nextStep; this.needles = needles;
        }
    }

    private static final LogPattern[] LOG_PATTERNS = {
        new LogPattern("oom", "内存不够了",
                "Java 进程把分配的内存用完了，或被系统杀掉。",
                "关掉其它占内存的应用再试；还不行就降低并发/关掉不必要的功能，"
                        + "或换内存更大的手机。",
                "outofmemoryerror", "java heap space",
                "gc overhead limit exceeded", "cannot allocate memory",
                "exit code 137", "signal: 9"),
        new LogPattern("port-in-use", "端口被占用",
                "要用的端口已经被别的程序占了，Java 服务起不来。",
                "先停掉占用端口的服务再启动，或换一个空闲端口重试。",
                "was already in use", "address already in use", "bindexception"),
        new LogPattern("db-connect", "数据库连不上",
                "项目连不上 MySQL：数据库没启动、库不存在、账号密码不对，"
                        + "或配置里还是外部服务器的地址。",
                "确认内置 MariaDB 已启动、库已创建并导入 SQL；"
                        + "再检查数据源账号密码。",
                "communications link failure", "cjcommunicationsexception",
                "access denied for user", "unknown database",
                "failed to obtain jdbc connection",
                "could not create connection to database server",
                "exception during pool initialization"),
        new LogPattern("table-missing", "数据库表不存在",
                "数据库能连上，但表还没建——通常是 SQL 脚本没导入。",
                "把项目自带的 SQL 文件导入数据库后再启动。",
                "doesn't exist", "table or view does not exist"),
        new LogPattern("redis-connect", "Redis 连不上",
                "项目需要 Redis，但连不上配置里的 Redis 地址。",
                "确认内置 Redis 已启动，或在配置里改对 Redis 地址/密码。",
                "unable to connect to redis", "redisconnectionfailureexception",
                "redisconnectionexception", "unable to connect to localhost:6379",
                "cannot connect to redis"),
        new LogPattern("jdk-version", "JDK 版本不对",
                "项目要求的 Java 版本和当前 JDK 不匹配"
                        + "（如 Spring Boot 3 需要 Java 17）。",
                "换成项目要求的 JDK 版本再构建/运行；识别结果里有要求版本。",
                "invalid target release", "unsupportedclassversionerror",
                "class file version", "has been compiled by a more recent version",
                "release version", "source option", "target option"),
        new LogPattern("dep-download", "依赖下载失败",
                "构建时下载依赖包失败，多半是网络问题或镜像源连不上。",
                "检查网络后重试构建；国内网络建议切换 Maven 镜像源（阿里云等）。",
                "could not resolve dependencies", "could not transfer artifact",
                "transfer failed", "pkix path building failed",
                "unknownhostexception", "failed to read artifact descriptor",
                "could not find artifact"),
        new LogPattern("main-class", "找不到启动主类",
                "jar 包里没有可运行的主类，可能是构建的是普通 jar 而不是 Spring Boot 可运行包，"
                        + "或选错了模块/jar 文件。",
                "确认构建的是带 spring-boot 插件的启动模块，"
                        + "产物应是 target 下较大的那个 jar（不是 original- 开头的）。",
                "no main manifest attribute", "unable to find main class",
                "could not find or load main class"),
        new LogPattern("test-failure", "测试没通过导致构建失败",
                "项目自带测试失败，构建被拦下（和能不能运行通常无关）。",
                "跳过测试重新构建（-DskipTests）。",
                "there are test failures", "test failures"),
        new LogPattern("nacos-connect", "连不上 Nacos 注册/配置中心",
                "项目在找 Nacos 服务端，但手机上没有单独运行 Nacos，"
                        + "或配置里的 Nacos 地址还是外部服务器的。",
                "新版 APP 会自动关掉注册/配置中心让服务本机直连；"
                        + "还报这个错说明项目里有写死的 Nacos 地址或强依赖配置中心，"
                        + "把日志尾部发出来排查。",
                "nacosexception", "failed to connect to nacos",
                "no available server", "get config from nacos",
                "client not connected", "nacos server"),
        new LogPattern("no-instances", "找不到要调用的服务",
                "网关或 Feign 按服务名找不到目标服务：目标服务没启动、"
                        + "服务名对不上，或注册中心里没有它。",
                "确认每个业务服务都启动成功（看各服务记录），"
                        + "服务名与 spring.application.name 一致。",
                "no instances available", "load balancer does not contain",
                "service not found", "no servers available"),
        new LogPattern("seata-connect", "连不上 Seata 事务服务",
                "项目带 Seata 分布式事务，但手机上没有 Seata 服务端。",
                "新版 APP 会自动关掉 Seata；还报这个错把日志尾部发出来排查。",
                "seata", "can not register rm", "no available service 'default'"),
        new LogPattern("frontend", "前端构建失败",
                "前端依赖没装好或构建脚本报错。",
                "重新安装前端依赖再构建；注意 Node 版本与项目要求是否匹配。",
                "npm err!", "cannot find module", "module not found"),
        new LogPattern("no-space", "存储空间不足",
                "手机存储满了，依赖或构建产物写不进去。",
                "清理手机空间后重试（依赖缓存通常占几百 MB 到几 GB）。",
                "no space left on device"),
    };

    /**
     * 把构建/运行日志翻译成人话。只看最后 256KB，按严重程度排序、去重。
     * 没匹配到已知模式时返回空列表（集成层可原样展示日志尾巴）。
     */
    public static List<Diagnosis> translateLog(String log) {
        List<Diagnosis> out = new ArrayList<>();
        if (log == null || log.isEmpty()) return out;
        String tail = log.length() > 256 * 1024
                ? log.substring(log.length() - 256 * 1024) : log;
        String lower = tail.toLowerCase(Locale.ROOT);
        for (LogPattern p : LOG_PATTERNS) {
            for (String needle : p.needles) {
                if (lower.contains(needle)) {
                    Diagnosis d = new Diagnosis();
                    d.code = p.code;
                    d.title = p.title;
                    d.cause = p.cause;
                    d.nextStep = p.nextStep;
                    out.add(d);
                    break;
                }
            }
        }
        if (out.isEmpty() && lower.contains("build failure")) {
            Diagnosis d = new Diagnosis();
            d.code = "build-failure";
            d.title = "构建失败";
            d.cause = "构建没成功，但日志里没匹配到常见原因。";
            d.nextStep = "看构建日志最后几十行里 [ERROR] 开头的内容，或把日志发出来排查。";
            out.add(d);
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 反向代理：把 HTTP 请求转发到本机 Java 服务（只连 127.0.0.1 固定端口）
    // ------------------------------------------------------------------
    public interface BackendConnection {
        InputStream in();
        OutputStream out();
        void close();
    }

    public interface BackendConnector {
        BackendConnection connect(int port, int connectTimeoutMs, int readTimeoutMs)
                throws IOException;
    }

    /** 默认连接器：只连 127.0.0.1，绝不连请求里带的任何主机（防 SSRF）。 */
    public static BackendConnector socketConnector() {
        return new BackendConnector() {
            @Override
            public BackendConnection connect(int port, int connectTimeoutMs,
                                             int readTimeoutMs) throws IOException {
                final Socket socket = new Socket();
                socket.connect(new InetSocketAddress("127.0.0.1", port),
                        connectTimeoutMs);
                socket.setSoTimeout(readTimeoutMs);
                socket.setTcpNoDelay(true);
                final InputStream in = new BufferedInputStream(socket.getInputStream());
                final OutputStream out = socket.getOutputStream();
                return new BackendConnection() {
                    @Override public InputStream in() { return in; }
                    @Override public OutputStream out() { return out; }
                    @Override public void close() {
                        try { socket.close(); } catch (IOException ignored) { }
                    }
                };
            }
        };
    }

    public static final class ProxyOptions {
        /** Java 服务在本机的端口（固定值，不接受请求指定）。 */
        public int backendPort;
        public int connectTimeoutMs = 3000;
        public int readTimeoutMs = 60000;
        /** 客户端真实 IP（写 X-Forwarded-For / X-Real-IP）。 */
        public String remoteIp = "";
        /** 对外协议 http/https（写 X-Forwarded-Proto）。 */
        public String scheme = "http";
        /** true 时把 Host 改成 127.0.0.1:端口；默认保留原 Host，Spring 生成链接更准。 */
        public boolean rewriteHost;
        /** v6.6.1: name shown on proxy error pages. Host routing
            reuses this proxy for ordinary sites, whose error page
            must not claim a Java service is down. */
        public String backendLabel = "Java 服务";
        /** v6.6.1: public host to write as X-Forwarded-Host when
            the wire Host is loopback (tunnel) but the visitor
            really used a bound/fixed domain. Empty = original. */
        public String forwardedHost = "";
        public BackendConnector connector = socketConnector();
    }

    public static final class ProxyResult {
        public int status;
        public long requestBodyBytes;
        public long responseBodyBytes;
        public boolean backendReached;
        public String error = "";
    }

    private static String label(ProxyOptions o) {
        return o == null || o.backendLabel == null
                || o.backendLabel.trim().isEmpty()
                ? "Java 服务" : o.backendLabel.trim();
    }

    private static final Set<String> HOP_BY_HOP = new HashSet<>(Arrays.asList(
            "connection", "keep-alive", "proxy-connection", "proxy-authenticate",
            "proxy-authorization", "te", "trailer", "upgrade"));

    /**
     * 处理一个 HTTP 请求并转发到本机 Java 服务，响应流式写回。
     * 一请求一连接（响应带 Connection: close），调用方处理完应关闭连接；
     * 这样和 HttpServerCore 的 handleConnection 衔接最简单、行为可预测。
     * 后端连不上 → 502 中文错误页；读超时且还没写出响应 → 504。
     * 不抛异常，结果在 ProxyResult 里。
     */
    public static ProxyResult proxyOnce(InputStream clientInRaw,
                                        OutputStream clientOut,
                                        ProxyOptions options) {
        ProxyResult result = new ProxyResult();
        if (options == null) options = new ProxyOptions();
        InputStream clientIn = new BufferedInputStream(clientInRaw);
        BackendConnection backend = null;
        boolean responseStarted = false;
        try {
            if (options.backendPort < 1 || options.backendPort > 65535) {
                result.status = 502;
                result.error = "backend port invalid";
                writeProxyError(clientOut, 502, label(options) + "还没启动",
                        "后端端口没配置好，请先启动" + label(options) + "再访问。");
                return result;
            }
            // ---- 读请求头 ----
            Head request = readHead(clientIn);
            if (request == null) {           // 客户端直接断开
                result.status = 0;
                result.error = "empty request";
                return result;
            }
            String[] parts = request.firstLine.split(" ");
            if (parts.length < 2 || !parts[0].matches("[A-Za-z]{1,20}")) {
                result.status = 400;
                writeProxyError(clientOut, 400, "请求格式不对",
                        "浏览器发来的请求看不懂，请刷新重试。");
                return result;
            }
            String method = parts[0].toUpperCase(Locale.ROOT);
            String target = parts[1];
            if (method.equals("CONNECT")) {
                result.status = 501;
                writeProxyError(clientOut, 501, "不支持这种请求",
                        "这里只转发普通网页请求。");
                return result;
            }
            // absolute-form（代理式请求行）：只留 path+query，主机一律丢弃
            if (target.startsWith("http://") || target.startsWith("https://")) {
                int slash = target.indexOf('/', target.indexOf("://") + 3);
                target = slash >= 0 ? target.substring(slash) : "/";
            }
            if (!target.startsWith("/")) target = "/" + target;

            String contentLength = request.header("content-length");
            String transferEncoding = request.header("transfer-encoding");
            boolean chunked = transferEncoding != null
                    && transferEncoding.toLowerCase(Locale.ROOT).contains("chunked");
            if (contentLength != null && chunked) {
                result.status = 400;
                writeProxyError(clientOut, 400, "请求格式不对",
                        "请求同时带了两种长度声明，已拒绝。");
                return result;
            }
            long bodyLength = -1;
            if (contentLength != null) {
                try { bodyLength = Long.parseLong(contentLength.trim()); }
                catch (NumberFormatException e) { bodyLength = -1; }
                if (bodyLength < 0) {
                    result.status = 400;
                    writeProxyError(clientOut, 400, "请求格式不对",
                            "Content-Length 不合法，已拒绝。");
                    return result;
                }
            }

            // Expect: 100-continue 由我们直接应答，不转发给后端
            String expect = request.header("expect");
            if (expect != null && expect.toLowerCase(Locale.ROOT)
                    .contains("100-continue")) {
                clientOut.write("HTTP/1.1 100 Continue\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
                clientOut.flush();
            }

            // ---- 连后端并转发请求 ----
            try {
                backend = options.connector.connect(options.backendPort,
                        options.connectTimeoutMs, options.readTimeoutMs);
            } catch (IOException e) {
                result.status = 502;
                result.error = "connect failed: " + e.getMessage();
                writeProxyError(clientOut, 502, label(options) + "还没就绪",
                        "连不上本机的" + label(options) + "，它可能还在启动或已经退出了，"
                                + "等几秒刷新，或看运行日志。");
                return result;
            }
            result.backendReached = true;
            OutputStream backendOut = backend.out();
            String forwardHead = buildForwardHead(method, target, request, options,
                    chunked);
            backendOut.write(forwardHead.getBytes(StandardCharsets.ISO_8859_1));
            if (chunked) {
                result.requestBodyBytes = relayChunked(clientIn, backendOut);
            } else if (bodyLength > 0) {
                result.requestBodyBytes = copyExact(clientIn, backendOut, bodyLength);
            }
            backendOut.flush();

            // ---- 读响应头并流式转发 ----
            Head response = readHead(backend.in());
            if (response == null) {
                result.status = 502;
                result.error = "backend closed without response";
                writeProxyError(clientOut, 502, label(options) + "没有响应",
                        label(options) + "接了连接但没回话，可能刚崩溃，看运行日志。");
                return result;
            }
            int status = parseStatusCode(response.firstLine);
            result.status = status;
            StringBuilder headOut = new StringBuilder();
            headOut.append(response.firstLine).append("\r\n");
            Set<String> connTokens = connectionTokens(response);
            for (String[] h : response.headers) {
                String name = h[0].toLowerCase(Locale.ROOT);
                if (HOP_BY_HOP.contains(name) || connTokens.contains(name)) continue;
                headOut.append(h[0]).append(": ").append(h[1]).append("\r\n");
            }
            headOut.append("Connection: close\r\n\r\n");
            clientOut.write(headOut.toString().getBytes(StandardCharsets.ISO_8859_1));
            responseStarted = true;

            boolean noBody = method.equals("HEAD") || status == 204 || status == 304
                    || (status >= 100 && status < 200);
            if (!noBody) {
                String respTe = response.header("transfer-encoding");
                String respCl = response.header("content-length");
                if (respTe != null && respTe.toLowerCase(Locale.ROOT)
                        .contains("chunked")) {
                    result.responseBodyBytes = relayChunked(backend.in(), clientOut);
                } else if (respCl != null) {
                    long len;
                    try { len = Long.parseLong(respCl.trim()); }
                    catch (NumberFormatException e) { len = -1; }
                    if (len > 0) {
                        result.responseBodyBytes =
                                copyExact(backend.in(), clientOut, len);
                    }
                } else {
                    result.responseBodyBytes = copyUntilEof(backend.in(), clientOut);
                }
            }
            clientOut.flush();
            return result;
        } catch (IOException e) {
            result.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            if (!responseStarted && result.status == 0) {
                boolean timeout = e instanceof java.net.SocketTimeoutException;
                result.status = timeout ? 504 : 502;
                try {
                    writeProxyError(clientOut, result.status,
                            timeout ? label(options) + "响应太慢" : "转发失败",
                            timeout ? label(options) + "半天没回话，可能卡在数据库/Redis，"
                                            + "或内存不足。看运行日志。"
                                    : "转发请求时出错了，刷新重试，或看运行日志。");
                } catch (IOException ignored) { }
            }
            return result;
        } finally {
            if (backend != null) backend.close();
        }
    }

    /** 构造转发给后端的请求头（纯函数，可单测）。 */
    static String buildForwardHead(String method, String target, Head request,
                                   ProxyOptions options, boolean chunked) {
        StringBuilder sb = new StringBuilder();
        sb.append(method).append(' ').append(target).append(" HTTP/1.1\r\n");
        Set<String> connTokens = connectionTokens(request);
        String originalHost = request.header("host");
        // v3.7.0: client-claimed XFF chain is dropped, not
        // appended to. options.remoteIp is already the
        // verified visitor (VisitorCore) or loopback.
        for (String[] h : request.headers) {
            String name = h[0].toLowerCase(Locale.ROOT);
            if (HOP_BY_HOP.contains(name) || connTokens.contains(name)) continue;
            if (name.equals("expect")) continue;
            if (name.equals("x-forwarded-for") || name.equals("x-forwarded-host")
                    || name.equals("x-forwarded-proto") || name.equals("x-real-ip")
                    || VisitorCore.isSpoofableHeader(name)) {
                continue; // 下面统一重写，避免伪造链
            }
            if (name.equals("host") && options.rewriteHost) {
                sb.append("Host: 127.0.0.1:").append(options.backendPort).append("\r\n");
                continue;
            }
            if (name.equals("transfer-encoding") && !chunked) continue;
            sb.append(h[0]).append(": ").append(h[1]).append("\r\n");
        }
        if (originalHost == null) {
            sb.append("Host: 127.0.0.1:").append(options.backendPort).append("\r\n");
        } else {
            String fh = options.forwardedHost == null
                    || options.forwardedHost.trim().isEmpty()
                    ? originalHost : options.forwardedHost.trim();
            sb.append("X-Forwarded-Host: ").append(fh).append("\r\n");
        }
        String remote = options.remoteIp == null ? "" : options.remoteIp.trim();
        if (!remote.isEmpty()) {
            sb.append("X-Forwarded-For: ").append(remote)
                    .append("\r\n");
            sb.append("X-Real-IP: ").append(remote).append("\r\n");
        }
        sb.append("X-Forwarded-Proto: ")
          .append(options.scheme == null || options.scheme.isEmpty()
                  ? "http" : options.scheme)
          .append("\r\n");
        sb.append("Connection: close\r\n\r\n");
        return sb.toString();
    }

    private static Set<String> connectionTokens(Head head) {
        Set<String> tokens = new HashSet<>();
        String conn = head.header("connection");
        if (conn != null) {
            for (String t : conn.split(",")) {
                String token = t.trim().toLowerCase(Locale.ROOT);
                if (!token.isEmpty()) tokens.add(token);
            }
        }
        return tokens;
    }

    static final class Head {
        String firstLine = "";
        final List<String[]> headers = new ArrayList<>(); // [name, value] 保序保大小写

        String header(String lowerName) {
            for (String[] h : headers) {
                if (h[0].toLowerCase(Locale.ROOT).equals(lowerName)) return h[1];
            }
            return null;
        }
    }

    /** 读 HTTP 头（请求或响应），上限：单行 8KB、总 64KB、100 个头。EOF 返回 null。 */
    static Head readHead(InputStream in) throws IOException {
        String first = readLineRaw(in, 8192);
        if (first == null || first.isEmpty()) return null;
        Head head = new Head();
        head.firstLine = first;
        int total = first.length();
        String line;
        while ((line = readLineRaw(in, 8192)) != null && !line.isEmpty()) {
            total += line.length();
            if (total > 65536 || head.headers.size() >= 100) {
                throw new IOException("header too large");
            }
            int colon = line.indexOf(':');
            if (colon > 0) {
                head.headers.add(new String[]{
                        line.substring(0, colon).trim(),
                        line.substring(colon + 1).trim()});
            }
        }
        return head;
    }

    /** 逐字节读一行（不含 CRLF），EOF 且无数据返回 null。 */
    private static String readLineRaw(InputStream in, int maxLen) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        boolean any = false;
        while ((b = in.read()) != -1) {
            any = true;
            if (b == '\n') break;
            if (b != '\r') {
                buf.write(b);
                if (buf.size() > maxLen) throw new IOException("line too long");
            }
        }
        if (!any) return null;
        return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static int parseStatusCode(String statusLine) {
        String[] parts = statusLine.split(" ");
        if (parts.length >= 2) {
            try { return Integer.parseInt(parts[1]); }
            catch (NumberFormatException ignored) { }
        }
        return 502;
    }

    private static long copyExact(InputStream in, OutputStream out, long length)
            throws IOException {
        byte[] buf = new byte[16384];
        long remaining = length;
        long copied = 0;
        while (remaining > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
            if (n == -1) break;
            out.write(buf, 0, n);
            remaining -= n;
            copied += n;
        }
        return copied;
    }

    private static long copyUntilEof(InputStream in, OutputStream out)
            throws IOException {
        byte[] buf = new byte[16384];
        long copied = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
            copied += n;
        }
        return copied;
    }

    /** 原样转发 chunked 编码流（含 trailer），返回转发字节数。 */
    private static long relayChunked(InputStream in, OutputStream out)
            throws IOException {
        long total = 0;
        while (true) {
            String sizeLine = readLineRaw(in, 1024);
            if (sizeLine == null) break;
            byte[] sizeBytes = (sizeLine + "\r\n").getBytes(StandardCharsets.ISO_8859_1);
            out.write(sizeBytes);
            total += sizeBytes.length;
            String sizeText = sizeLine.split(";")[0].trim();
            long size;
            try { size = Long.parseLong(sizeText, 16); }
            catch (NumberFormatException e) {
                throw new IOException("bad chunk size: " + sizeLine);
            }
            if (size == 0) {
                // trailer 头直到空行
                String trailer;
                while ((trailer = readLineRaw(in, 8192)) != null
                        && !trailer.isEmpty()) {
                    byte[] tb = (trailer + "\r\n").getBytes(StandardCharsets.ISO_8859_1);
                    out.write(tb);
                    total += tb.length;
                }
                out.write("\r\n".getBytes(StandardCharsets.ISO_8859_1));
                total += 2;
                break;
            }
            total += copyExact(in, out, size);
            // chunk 数据后的 CRLF
            int c1 = in.read();
            int c2 = in.read();
            if (c1 != -1) { out.write(c1); total++; }
            if (c2 != -1) { out.write(c2); total++; }
        }
        return total;
    }

    private static void writeProxyError(OutputStream out, int status,
                                        String title, String message)
            throws IOException {
        String body = "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + HttpServerCore.escapeHtml(title) + "</title></head>"
                + "<body style=\"font-family:sans-serif;padding:24px;line-height:1.6\">"
                + "<h2>" + HttpServerCore.escapeHtml(title) + "</h2><p>"
                + HttpServerCore.escapeHtml(message) + "</p></body></html>";
        byte[] bodyBytes = body.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + status + " "
                + (status == 502 ? "Bad Gateway" : status == 504 ? "Gateway Timeout"
                        : status == 400 ? "Bad Request" : "Error")
                + "\r\nContent-Type: text/html; charset=utf-8"
                + "\r\nContent-Length: " + bodyBytes.length
                + "\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(bodyBytes);
        out.flush();
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------
    /** 读文本文件，超上限只读前 MAX_TEXT_FILE_BYTES，失败返回 null。 */
    private static String readTextCapped(File f) {
        if (f == null || !f.isFile()) return null;
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) != -1) {
                buf.write(chunk, 0, n);
                if (buf.size() > MAX_TEXT_FILE_BYTES) break;
            }
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    /** 相对路径（用 / 分隔），base 本身返回 ""。 */
    static String relPath(File base, File f) {
        if (base == null || f == null) return "";
        String b = base.getAbsolutePath();
        String p = f.getAbsolutePath();
        if (p.equals(b)) return "";
        if (p.startsWith(b + File.separator)) {
            return p.substring(b.length() + 1).replace(File.separatorChar, '/');
        }
        return p.replace(File.separatorChar, '/');
    }

    private static String firstGroup(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static String tagText(String xml, String tag) {
        String v = firstGroup(xml, "<" + tag + ">\\s*([^<]*?)\\s*</" + tag + ">");
        return v == null ? "" : v.trim();
    }

    private static String stripXmlComments(String xml) {
        return xml.replaceAll("(?s)<!--.*?-->", " ");
    }

    /** 解析 pom 里的 ${property}（一层，够用）。 */
    private static String resolveProps(String value, PomInfo p) {
        if (value == null) return "";
        String v = value.trim();
        Matcher m = Pattern.compile("\\$\\{([^}]+)}").matcher(v);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String replacement = p.properties.get(m.group(1));
            if (replacement == null && m.group(1).equals("project.version")) {
                replacement = p.version;
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(
                    replacement == null ? m.group(0) : replacement.trim()));
        }
        m.appendTail(sb);
        return sb.toString().trim();
    }

    private static int firstJavaVersion(PomInfo p, String... keys) {
        for (String key : keys) {
            String v = p.properties.get(key);
            if (v != null) {
                int major = parseJavaMajor(resolveProps(v, p));
                if (major > 0) return major;
            }
        }
        return 0;
    }

    /** "1.8"→8，"17"→17，"21.0.1"→21，"8u392"→8，解析不了返回 0。 */
    public static int parseJavaMajor(String version) {
        if (version == null) return 0;
        String v = version.trim();
        if (v.isEmpty() || v.contains("${")) return 0;
        Matcher m = Pattern.compile("^(\\d+)(?:\\.(\\d+))?").matcher(v);
        if (!m.find()) return 0;
        int first = Integer.parseInt(m.group(1));
        if (first == 1 && m.group(2) != null) return Integer.parseInt(m.group(2));
        return first;
    }

    private static String stripQuotes(String s) {
        if (s == null) return "";
        String v = s.trim();
        if (v.length() >= 2
                && ((v.startsWith("\"") && v.endsWith("\""))
                || (v.startsWith("'") && v.endsWith("'")))) {
            return v.substring(1, v.length() - 1);
        }
        return v;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String firstNonEmpty(String a, String b) {
        if (a != null && !a.trim().isEmpty()) return a;
        return b;
    }

    private static String xmlEscape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
