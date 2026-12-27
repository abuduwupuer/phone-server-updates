import com.phoneserver.app.core.JavaProjectCore;
import com.phoneserver.app.core.JavaProjectCore.AppConfig;
import com.phoneserver.app.core.JavaProjectCore.BuildOptions;
import com.phoneserver.app.core.JavaProjectCore.BuildPlan;
import com.phoneserver.app.core.JavaProjectCore.Diagnosis;
import com.phoneserver.app.core.JavaProjectCore.ProjectInfo;
import com.phoneserver.app.core.JavaProjectCore.ProxyOptions;
import com.phoneserver.app.core.JavaProjectCore.ProxyResult;
import com.phoneserver.app.core.JavaProjectCore.Readiness;
import com.phoneserver.app.core.JavaProjectCore.ReadinessChecker;
import com.phoneserver.app.core.JavaProjectCore.RestartPolicy;
import com.phoneserver.app.core.JavaProjectCore.RunOptions;
import com.phoneserver.app.core.JavaProjectCore.RunPlan;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * JavaProjectCore 的桌面 JVM 测试：构造临时样例项目验证识别/构建计划/
 * 运行计划/日志翻译/反向代理。代理用管道流假后端（沙箱拦 TCP 回环，
 * 且流路径与真 socket 是同一套代码）。
 *
 * 运行（在工程根目录）：
 *   javac -encoding UTF-8 -cp third_party/zxing/core-3.5.3.jar -d /tmp/jpc \
 *     app/src/main/java/com/phoneserver/app/core/*.java tests/TestJavaProject.java
 *   java -cp /tmp/jpc TestJavaProject
 */
public class TestJavaProject {
    static int passed = 0, failed = 0;

    static void check(String name, boolean cond, String detail) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name + " :: " + detail); }
    }

    static void write(File f, String content) throws IOException {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    static File dir(File parent, String name) {
        File d = new File(parent, name);
        d.mkdirs();
        return d;
    }

    static void writeJar(File jar, String manifest) throws IOException {
        jar.getParentFile().mkdirs();
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(jar))) {
            z.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            z.write(manifest.getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
            z.putNextEntry(new ZipEntry("BOOT-INF/classes/App.class"));
            z.write(new byte[]{1, 2, 3});
            z.closeEntry();
        }
    }

    static boolean risksContain(ProjectInfo info, String needle) {
        for (String r : info.risks) if (r.contains(needle)) return true;
        return false;
    }

    static boolean cmdContains(List<String> cmd, String... parts) {
        for (String p : parts) if (!cmd.contains(p)) return false;
        return true;
    }

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("javaproject-test");
        File base = tmp.toFile();

        testSingleModuleMaven(base);
        testMultiModule(base);
        testGradle(base);
        testPureJar(base);
        testNotJavaAndUnwrap(base);
        testBuildPlans(base);
        testFindBuiltJar(base);
        testRunPlan(base);
        testReadinessAndRestart();
        testTranslateLog();
        testProxy();
        testParseHelpers();
        testMultiServiceCloud(base);

        System.out.println();
        System.out.println("TestJavaProject: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    // ------------------------------------------------------------------
    static void testSingleModuleMaven(File base) throws Exception {
        File root = dir(base, "single");
        write(new File(root, "pom.xml"),
                "<?xml version=\"1.0\"?>\n<project>\n"
                + "  <parent><groupId>org.springframework.boot</groupId>"
                + "<artifactId>spring-boot-starter-parent</artifactId>"
                + "<version>3.2.5</version></parent>\n"
                + "  <artifactId>demo-shop</artifactId><version>1.0.0</version>\n"
                + "  <properties><java.version>17</java.version></properties>\n"
                + "  <dependencies>"
                + "<dependency><artifactId>spring-boot-starter-web</artifactId></dependency>"
                + "<dependency><artifactId>mysql-connector-j</artifactId></dependency>"
                + "<dependency><artifactId>spring-boot-starter-data-redis</artifactId></dependency>"
                + "</dependencies>\n"
                + "  <build><finalName>demo-shop</finalName><plugins><plugin>"
                + "<artifactId>spring-boot-maven-plugin</artifactId>"
                + "</plugin></plugins></build>\n</project>\n");
        write(new File(root, "src/main/java/com/demo/DemoApplication.java"),
                "package com.demo;\n@SpringBootApplication\n"
                + "public class DemoApplication {}\n");
        write(new File(root, "src/main/resources/application.yml"),
                "server:\n  port: 9090\n  servlet:\n    context-path: /shop\n"
                + "spring:\n  profiles:\n    active: dev\n"
                + "  datasource:\n"
                + "    url: jdbc:mysql://localhost:3306/shop_db?useSSL=false\n"
                + "    username: ${DB_USER:root}\n"
                + "    password: ${DB_PASS:}\n"
                + "  data:\n    redis:\n      host: 127.0.0.1\n      port: 6380\n"
                + "---\n"
                + "spring:\n  config:\n    activate:\n      on-profile: prod\n"
                + "server:\n  port: 80\n");
        write(new File(root, "sql/init.sql"), "CREATE TABLE t(x int);");
        write(new File(root, "web/package.json"),
                "{\"name\":\"shop-web\",\"scripts\":{\"build\":\"vite build\"},"
                + "\"dependencies\":{\"vue\":\"^3.4.0\"}}");
        write(new File(root, "web/dist/index.html"), "<h1>shop</h1>");

        ProjectInfo info = JavaProjectCore.detect(root);
        check("single kind maven", JavaProjectCore.KIND_MAVEN.equals(info.kind), info.kind);
        check("single spring boot 3.2.5", "3.2.5".equals(info.springBootVersion),
                info.springBootVersion);
        check("single java 17", info.javaVersion == 17, String.valueOf(info.javaVersion));
        check("single not multi", !info.multiModule, "multiModule");
        check("single boot module root", "".equals(info.bootModuleRel),
                String.valueOf(info.bootModuleRel));
        check("single main class", "com.demo.DemoApplication".equals(info.mainClass),
                info.mainClass);
        check("single finalName", "demo-shop".equals(info.finalName), info.finalName);
        check("single needs build", info.needsBuild, "needsBuild");
        AppConfig cfg = info.config;
        // 多文档：后一个文档覆盖 port（近似 Spring 行为，记录现状）
        check("single config port parsed", cfg.serverPort == 80,
                String.valueOf(cfg.serverPort));
        check("single context path", "/shop".equals(cfg.contextPath), cfg.contextPath);
        check("single active profile", "dev".equals(cfg.activeProfile), cfg.activeProfile);
        check("single prod profile found", cfg.profiles.contains("prod"),
                cfg.profiles.toString());
        check("single db name", "shop_db".equals(cfg.databaseName), cfg.databaseName);
        check("single db kind mysql", "mysql".equals(cfg.databaseKind), cfg.databaseKind);
        check("single username placeholder default", "root".equals(cfg.datasourceUsername),
                cfg.datasourceUsername);
        check("single password presence only", cfg.datasourceHasPassword, "hasPassword");
        check("single placeholders recorded",
                cfg.placeholders.contains("DB_USER") && cfg.placeholders.contains("DB_PASS"),
                cfg.placeholders.toString());
        check("single needs mysql+redis", info.needsMysql && info.needsRedis,
                info.needsMysql + "/" + info.needsRedis);
        check("single redis port", cfg.redisPort == 6380, String.valueOf(cfg.redisPort));
        check("single sql found", info.sqlFiles.contains("sql/init.sql"),
                info.sqlFiles.toString());
        check("single frontend vue+dist", info.frontends.size() == 1
                && "vue".equals(info.frontends.get(0).framework)
                && info.frontends.get(0).hasDist,
                info.frontends.isEmpty() ? "none" : info.frontends.get(0).framework);
        check("single summary mentions spring boot",
                info.summary.contains("Spring Boot 3.2.5"), info.summary);
        check("single risk redis", risksContain(info, "Redis"), info.risks.toString());
        check("single risk db name", risksContain(info, "shop_db"), info.risks.toString());
    }

    // ------------------------------------------------------------------
    static void testMultiModule(File base) throws Exception {
        File root = dir(base, "roncoo-like");
        write(new File(root, "pom.xml"),
                "<project>\n"
                + "  <parent><artifactId>spring-boot-starter-parent</artifactId>"
                + "<version>2.7.18</version></parent>\n"
                + "  <artifactId>roncoo-education</artifactId>"
                + "<packaging>pom</packaging>\n"
                + "  <properties><java.version>1.8</java.version></properties>\n"
                + "  <modules><module>roncoo-common</module>"
                + "<module>roncoo-admin</module></modules>\n</project>\n");
        write(new File(root, "roncoo-common/pom.xml"),
                "<project><parent><artifactId>roncoo-education</artifactId></parent>"
                + "<artifactId>roncoo-common</artifactId></project>\n");
        write(new File(root, "roncoo-admin/pom.xml"),
                "<project><parent><artifactId>roncoo-education</artifactId></parent>"
                + "<artifactId>roncoo-admin</artifactId>"
                + "<dependencies>"
                + "<dependency><artifactId>mysql-connector-java</artifactId></dependency>"
                + "<dependency><artifactId>spring-boot-starter-data-redis</artifactId></dependency>"
                + "</dependencies>"
                + "<build><plugins><plugin>"
                + "<artifactId>spring-boot-maven-plugin</artifactId>"
                + "</plugin></plugins></build></project>\n");
        write(new File(root, "roncoo-admin/src/main/java/com/roncoo/AdminApplication.java"),
                "package com.roncoo;\n@SpringBootApplication\n"
                + "public class AdminApplication {}\n");
        write(new File(root, "roncoo-admin/src/main/resources/application.properties"),
                "server.port=8081\n"
                + "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/roncoo_education\n"
                + "spring.datasource.username=root\n"
                + "spring.redis.host=127.0.0.1\n"
                + "spring.redis.port=6379\n");
        write(new File(root, "doc/sql/roncoo_education.sql"), "CREATE TABLE t(x int);");
        write(new File(root, "roncoo-ui/package.json"),
                "{\"name\":\"roncoo-ui\",\"scripts\":{\"build\":\"vue-cli-service build\"},"
                + "\"dependencies\":{\"vue\":\"^2.6.0\"}}");
        // node_modules 里的 package.json 不应被当成子项目
        write(new File(root, "roncoo-ui/node_modules/leftpad/package.json"),
                "{\"name\":\"leftpad\"}");

        JavaProjectCore.DetectOptions opts = new JavaProjectCore.DetectOptions();
        opts.bundledJdkMajor = 17;
        ProjectInfo info = JavaProjectCore.detect(root, opts);
        check("multi kind maven", JavaProjectCore.KIND_MAVEN.equals(info.kind), info.kind);
        check("multi is multiModule", info.multiModule, "multiModule");
        check("multi boot 2.7.18", "2.7.18".equals(info.springBootVersion),
                info.springBootVersion);
        check("multi java 8 from 1.8", info.javaVersion == 8,
                String.valueOf(info.javaVersion));
        check("multi modules listed", info.modules.size() == 2,
                String.valueOf(info.modules.size()));
        check("multi boot module admin", "roncoo-admin".equals(info.bootModuleRel),
                String.valueOf(info.bootModuleRel));
        check("multi main class", "com.roncoo.AdminApplication".equals(info.mainClass),
                info.mainClass);
        check("multi config port", info.config.serverPort == 8081,
                String.valueOf(info.config.serverPort));
        check("multi db name", "roncoo_education".equals(info.config.databaseName),
                info.config.databaseName);
        check("multi needs redis (boot2 key)", info.needsRedis, "needsRedis");
        check("multi sql found",
                info.sqlFiles.contains("doc/sql/roncoo_education.sql"),
                info.sqlFiles.toString());
        check("multi frontend no dist risk",
                info.frontends.size() == 1 && !info.frontends.get(0).hasDist
                        && risksContain(info, "dist"),
                info.frontends.size() + " " + info.risks);
        check("multi node_modules ignored", info.frontends.size() == 1,
                String.valueOf(info.frontends.size()));
        check("multi summary", info.summary.contains("多模块"), info.summary);
    }

    // ------------------------------------------------------------------
    static void testGradle(File base) throws Exception {
        File root = dir(base, "gradle-app");
        write(new File(root, "build.gradle.kts"),
                "plugins {\n"
                + "    java\n"
                + "    id(\"org.springframework.boot\") version \"3.2.1\"\n"
                + "}\n"
                + "java { toolchain { languageVersion = "
                + "JavaLanguageVersion.of(17) } }\n"
                + "tasks.bootJar { archiveFileName.set(\"app.jar\") }\n"
                + "dependencies {\n"
                + "    implementation(\"org.springframework.boot:spring-boot-starter-web\")\n"
                + "    runtimeOnly(\"com.mysql:mysql-connector-j\")\n"
                + "}\n");
        write(new File(root, "settings.gradle.kts"),
                "rootProject.name = \"gradle-app\"\ninclude(\"core\")\n");
        write(new File(root, "gradlew"), "#!/bin/sh\n");
        write(new File(root, "src/main/java/com/g/GradleApplication.java"),
                "package com.g;\n@SpringBootApplication\n"
                + "public class GradleApplication {}\n");
        write(new File(root, "src/main/resources/application.yml"),
                "server:\n  port: ${PORT:8080}\n");

        ProjectInfo info = JavaProjectCore.detect(root);
        check("gradle kind", JavaProjectCore.KIND_GRADLE.equals(info.kind), info.kind);
        check("gradle boot version", "3.2.1".equals(info.springBootVersion),
                info.springBootVersion);
        check("gradle java 17 toolchain", info.javaVersion == 17,
                String.valueOf(info.javaVersion));
        check("gradle main class", "com.g.GradleApplication".equals(info.mainClass),
                info.mainClass);
        check("gradle needs mysql from dep", info.needsMysql, "needsMysql");
        check("gradle port placeholder default", info.config.serverPort == 8080,
                String.valueOf(info.config.serverPort));
        check("gradle multi via settings", info.multiModule, "multiModule");
    }

    // ------------------------------------------------------------------
    static void testPureJar(File base) throws Exception {
        File root = dir(base, "jar-only");
        writeJar(new File(root, "shop.jar"),
                "Manifest-Version: 1.0\n"
                + "Main-Class: org.springframework.boot.loader.JarLauncher\n"
                + "Start-Class: com.shop.ShopApplication\n"
                + "Spring-Boot-Version: 2.7.18\n"
                + "Build-Jdk-Spec: 1.8\n\n");
        writeJar(new File(root, "shop-sources.jar"),
                "Manifest-Version: 1.0\nMain-Class: com.shop.ShopApplication\n\n");
        write(new File(root, "application.yml"),
                "spring:\n  datasource:\n"
                + "    url: jdbc:mysql://localhost:3306/shop\n"
                + "    username: root\n");

        ProjectInfo info = JavaProjectCore.detect(root);
        check("jar kind", JavaProjectCore.KIND_JAR.equals(info.kind), info.kind);
        check("jar runnable picked", "shop.jar".equals(info.runnableJarRel),
                String.valueOf(info.runnableJarRel));
        check("jar spring boot", info.isSpringBoot && info.jarIsSpringBoot, "boot");
        check("jar main class start-class",
                "com.shop.ShopApplication".equals(info.mainClass), info.mainClass);
        check("jar boot version from manifest",
                "2.7.18".equals(info.springBootVersion), info.springBootVersion);
        check("jar java from Build-Jdk-Spec", info.javaVersion == 8,
                String.valueOf(info.javaVersion));
        check("jar no build needed", !info.needsBuild, "needsBuild");
        check("jar needs mysql from config", info.needsMysql, "needsMysql");

        File plain = dir(base, "plain-jar");
        writeJar(new File(plain, "lib.jar"), "Manifest-Version: 1.0\n\n");
        ProjectInfo plainInfo = JavaProjectCore.detect(plain);
        check("non-runnable jar not java",
                JavaProjectCore.KIND_NOT_JAVA.equals(plainInfo.kind), plainInfo.kind);
    }

    // ------------------------------------------------------------------
    static void testNotJavaAndUnwrap(File base) throws Exception {
        File staticSite = dir(base, "static-site");
        write(new File(staticSite, "index.html"), "<h1>hi</h1>");
        ProjectInfo info = JavaProjectCore.detect(staticSite);
        check("static not java", JavaProjectCore.KIND_NOT_JAVA.equals(info.kind),
                info.kind);
        check("static summary", info.summary.contains("没识别到"), info.summary);

        File wrapped = dir(base, "wrapped");
        write(new File(wrapped, "my-project/pom.xml"),
                "<project><artifactId>wrapped</artifactId></project>\n");
        ProjectInfo w = JavaProjectCore.detect(wrapped);
        check("unwrap single child", JavaProjectCore.KIND_MAVEN.equals(w.kind)
                && "my-project".equals(w.projectRootRel),
                w.kind + " " + w.projectRootRel);

        // 超过扫描深度的 pom 不应被识别（防大目录卡死）
        File deep = dir(base, "deep/a/b/c/d/e/f/g");
        write(new File(deep, "pom.xml"), "<project><artifactId>x</artifactId></project>");
        ProjectInfo d = JavaProjectCore.detect(new File(base, "deep"));
        check("too deep pom ignored",
                JavaProjectCore.KIND_NOT_JAVA.equals(d.kind), d.kind);
    }

    // ------------------------------------------------------------------
    static void testBuildPlans(File base) throws Exception {
        ProjectInfo single = JavaProjectCore.detect(new File(base, "single"));
        BuildOptions o = new BuildOptions();
        o.mvnExecutable = "/data/app/maven/bin/mvn";
        o.javaHome = "/data/app/jdk17";
        o.localRepoDir = new File(base, "m2repo");
        o.settingsFile = new File(base, "settings.xml");
        o.mirror = JavaProjectCore.MIRROR_ALIYUN;
        BuildPlan plan = JavaProjectCore.buildPlan(single, o);
        check("maven plan needs build", plan.needsBuild, "needsBuild");
        check("maven plan cmd", cmdContains(plan.command,
                "/data/app/maven/bin/mvn", "-B", "-DskipTests", "package", "-s"),
                plan.command.toString());
        check("maven plan settings path", plan.command.contains(
                o.settingsFile.getAbsolutePath()), plan.command.toString());
        check("maven settings aliyun mirror", plan.settingsXmlContent != null
                && plan.settingsXmlContent.contains("maven.aliyun.com")
                && plan.settingsXmlContent.contains("<mirrorOf>central</mirrorOf>"),
                String.valueOf(plan.settingsXmlContent));
        check("maven settings local repo", plan.settingsXmlContent != null
                && plan.settingsXmlContent.contains("<localRepository>"),
                String.valueOf(plan.settingsXmlContent));
        check("maven plan JAVA_HOME", "/data/app/jdk17".equals(plan.env.get("JAVA_HOME")),
                plan.env.toString());

        String official = JavaProjectCore.mavenSettingsXml(
                JavaProjectCore.MIRROR_OFFICIAL, null);
        check("official settings no mirror", !official.contains("<mirror>"), official);

        ProjectInfo multi = JavaProjectCore.detect(new File(base, "roncoo-like"));
        BuildPlan multiPlan = JavaProjectCore.buildPlan(multi, new BuildOptions());
        check("multi plan -pl -am", cmdContains(multiPlan.command,
                "-pl", "roncoo-admin", "-am"), multiPlan.command.toString());

        ProjectInfo gradle = JavaProjectCore.detect(new File(base, "gradle-app"));
        BuildPlan gradlePlan = JavaProjectCore.buildPlan(gradle, new BuildOptions());
        check("gradle plan wrapper preferred",
                gradlePlan.command.get(0).endsWith("gradlew"),
                gradlePlan.command.toString());
        check("gradle plan bootJar no-daemon", cmdContains(gradlePlan.command,
                "bootJar", "--no-daemon"), gradlePlan.command.toString());

        ProjectInfo jar = JavaProjectCore.detect(new File(base, "jar-only"));
        BuildPlan jarPlan = JavaProjectCore.buildPlan(jar, new BuildOptions());
        check("jar plan no build", !jarPlan.needsBuild, "needsBuild");
    }

    // ------------------------------------------------------------------
    static void testFindBuiltJar(File base) throws Exception {
        File root = new File(base, "single");
        writeJar(new File(root, "target/original-demo-shop.jar"),
                "Manifest-Version: 1.0\nMain-Class: com.demo.DemoApplication\n\n");
        writeJar(new File(root, "target/demo-shop-sources.jar"),
                "Manifest-Version: 1.0\n\n");
        writeJar(new File(root, "target/demo-shop.jar"),
                "Manifest-Version: 1.0\n"
                + "Main-Class: org.springframework.boot.loader.JarLauncher\n"
                + "Start-Class: com.demo.DemoApplication\n\n");
        ProjectInfo info = JavaProjectCore.detect(root);
        File built = JavaProjectCore.findBuiltJar(info);
        check("findBuiltJar picks fat jar", built != null
                && built.getName().equals("demo-shop.jar"),
                String.valueOf(built));
        check("built candidates exclude sources/original",
                JavaProjectCore.builtJarCandidates(info).size() == 1,
                JavaProjectCore.builtJarCandidates(info).toString());
    }

    // ------------------------------------------------------------------
    static void testRunPlan(File base) throws Exception {
        check("heap 2G", JavaProjectCore.heapMbForRam(2048) == 256, "");
        check("heap 4G", JavaProjectCore.heapMbForRam(4096) == 512, "");
        check("heap 8G", JavaProjectCore.heapMbForRam(8192) == 1024, "");
        check("heap unknown", JavaProjectCore.heapMbForRam(0) == 512, "");

        ProjectInfo info = JavaProjectCore.detect(new File(base, "single"));
        RunOptions o = new RunOptions();
        o.javaExecutable = "/data/app/jdk17/bin/java";
        o.jarFile = new File(base, "single/target/demo-shop.jar");
        o.port = 18080;
        o.deviceRamMb = 4096;
        o.mysqlPort = 3306;
        o.mysqlUsername = "phoneserver";
        o.mysqlPassword = "secret";
        o.redisPort = 6379;
        o.logFile = new File(base, "run.log");
        RunPlan plan = JavaProjectCore.runPlan(info, o);
        check("run cmd java+xmx", cmdContains(plan.command,
                "/data/app/jdk17/bin/java", "-Xmx512m", "-jar"),
                plan.command.toString());
        check("run cmd port+loopback", cmdContains(plan.command,
                "-Dserver.port=18080", "-Dserver.address=127.0.0.1"),
                plan.command.toString());
        check("run cmd profile", plan.command.contains("-Dspring.profiles.active=dev"),
                plan.command.toString());
        String url = plan.env.get("SPRING_DATASOURCE_URL");
        check("run env datasource url", url != null
                && url.startsWith("jdbc:mysql://127.0.0.1:3306/shop_db?"),
                String.valueOf(url));
        check("run env datasource user",
                "phoneserver".equals(plan.env.get("SPRING_DATASOURCE_USERNAME")),
                plan.env.toString());
        check("run env redis both names",
                "6379".equals(plan.env.get("SPRING_DATA_REDIS_PORT"))
                        && "6379".equals(plan.env.get("SPRING_REDIS_PORT")),
                plan.env.toString());
        check("run health path context", "/shop/".equals(plan.healthPath),
                plan.healthPath);
    }

    // ------------------------------------------------------------------
    static JavaProjectCore.Probe probe(final boolean alive, final boolean open,
                                       final int status) {
        return new JavaProjectCore.Probe() {
            @Override public boolean processAlive() { return alive; }
            @Override public boolean portOpen() { return open; }
            @Override public int httpStatus() { return status; }
        };
    }

    static void testReadinessAndRestart() {
        ReadinessChecker c = new ReadinessChecker(0, 120000);
        check("ready waiting port closed",
                c.poll(1000, probe(true, false, -1)) == Readiness.WAITING, "");
        check("ready waiting 503",
                c.poll(2000, probe(true, true, 503)) == Readiness.WAITING, "");
        check("ready on 404 (spring up)",
                c.poll(3000, probe(true, true, 404)) == Readiness.READY, "");
        check("ready sticky",
                c.poll(4000, probe(false, false, -1)) == Readiness.READY, "");

        ReadinessChecker dead = new ReadinessChecker(0, 120000);
        check("ready process exited",
                dead.poll(1000, probe(false, false, -1))
                        == Readiness.FAILED_PROCESS_EXITED, "");

        ReadinessChecker slow = new ReadinessChecker(0, 30000);
        check("ready timeout",
                slow.poll(30001, probe(true, false, -1)) == Readiness.TIMEOUT, "");
        check("poll delay tiers", new ReadinessChecker(0, 120000)
                .nextPollDelayMs(1000) == 500, "");

        check("backoff 1", RestartPolicy.backoffDelayMs(1) == 2000, "");
        check("backoff cap", RestartPolicy.backoffDelayMs(99) == 60000, "");
        check("restart within limit", RestartPolicy.shouldRestart(5, 1000), "");
        check("restart over limit", !RestartPolicy.shouldRestart(6, 1000), "");
        check("restart after stable", RestartPolicy.shouldRestart(99, 10 * 60 * 1000), "");
        check("crash count reset", RestartPolicy.nextCrashCount(4, 10 * 60 * 1000) == 1
                && RestartPolicy.nextCrashCount(4, 1000) == 5, "");
    }

    // ------------------------------------------------------------------
    static void testTranslateLog() {
        check("log dep download", hasCode(
                "[ERROR] Could not resolve dependencies for project", "dep-download"), "");
        check("log jdk version", hasCode(
                "java.lang.UnsupportedClassVersionError: class file version 61.0",
                "jdk-version"), "");
        check("log port in use", hasCode(
                "Web server failed to start. Port 8080 was already in use.",
                "port-in-use"), "");
        check("log db connect", hasCode(
                "com.mysql.cj.jdbc.exceptions.CommunicationsException: "
                        + "Communications link failure", "db-connect"), "");
        check("log redis", hasCode(
                "org.springframework.data.redis.RedisConnectionFailureException: "
                        + "Unable to connect to Redis", "redis-connect"), "");
        check("log main class", hasCode(
                "no main manifest attribute, in app.jar", "main-class"), "");
        check("log oom", hasCode(
                "java.lang.OutOfMemoryError: Java heap space", "oom"), "");
        check("log table missing", hasCode(
                "Table 'shop.t_user' doesn't exist", "table-missing"), "");
        check("log build failure fallback", hasCode(
                "[INFO] BUILD FAILURE", "build-failure"), "");
        check("log empty", JavaProjectCore.translateLog("").isEmpty()
                && JavaProjectCore.translateLog(null).isEmpty(), "");
        List<Diagnosis> multi = JavaProjectCore.translateLog(
                "Communications link failure\nOutOfMemoryError: Java heap space");
        check("log multi sorted oom first", multi.size() == 2
                && multi.get(0).code.equals("oom"), multi.toString());
        check("log diagnosis has next step",
                !multi.get(0).nextStep.isEmpty() && !multi.get(0).title.isEmpty(), "");
    }

    static boolean hasCode(String log, String code) {
        for (Diagnosis d : JavaProjectCore.translateLog(log)) {
            if (d.code.equals(code)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------
    /** 管道流假后端：读请求头+body，记录下来，回固定响应。 */
    static class FakeBackend implements JavaProjectCore.BackendConnector {
        final String response;
        volatile String capturedHead = "";
        volatile String capturedBody = "";
        Thread thread;

        FakeBackend(String response) { this.response = response; }

        @Override
        public JavaProjectCore.BackendConnection connect(int port, int ct, int rt)
                throws IOException {
            final PipedOutputStream toBackend = new PipedOutputStream();
            final PipedInputStream backendIn = new PipedInputStream(toBackend, 65536);
            final PipedOutputStream fromBackend = new PipedOutputStream();
            final PipedInputStream clientSideIn =
                    new PipedInputStream(fromBackend, 65536);
            thread = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        StringBuilder head = new StringBuilder();
                        int matched = 0;
                        int b;
                        while ((b = backendIn.read()) != -1) {
                            head.append((char) b);
                            if (head.toString().endsWith("\r\n\r\n")) break;
                            if (++matched > 65536) break;
                        }
                        capturedHead = head.toString();
                        int cl = 0;
                        for (String line : capturedHead.split("\r\n")) {
                            if (line.toLowerCase().startsWith("content-length:")) {
                                cl = Integer.parseInt(line.split(":")[1].trim());
                            }
                        }
                        ByteArrayOutputStream body = new ByteArrayOutputStream();
                        for (int i = 0; i < cl; i++) {
                            int x = backendIn.read();
                            if (x == -1) break;
                            body.write(x);
                        }
                        capturedBody = body.toString(StandardCharsets.UTF_8);
                        fromBackend.write(response.getBytes(StandardCharsets.UTF_8));
                        fromBackend.flush();
                        fromBackend.close();
                    } catch (IOException ignored) { }
                }
            });
            thread.setDaemon(true);
            thread.start();
            return new JavaProjectCore.BackendConnection() {
                @Override public InputStream in() { return clientSideIn; }
                @Override public OutputStream out() { return toBackend; }
                @Override public void close() {
                    try { toBackend.close(); } catch (IOException ignored) { }
                }
            };
        }
    }

    static ProxyOptions proxyOpts(JavaProjectCore.BackendConnector connector) {
        ProxyOptions o = new ProxyOptions();
        o.backendPort = 18080;
        o.remoteIp = "203.0.113.7";
        o.scheme = "https";
        o.connector = connector;
        return o;
    }

    static void testProxy() throws Exception {
        // GET：X-Forwarded-* 注入、hop-by-hop 剥离、Host 保留
        FakeBackend backend = new FakeBackend(
                "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n"
                + "Content-Length: 5\r\nConnection: keep-alive\r\n\r\nhello");
        ByteArrayOutputStream clientOut = new ByteArrayOutputStream();
        ProxyResult r = JavaProjectCore.proxyOnce(
                new ByteArrayInputStream((
                        "GET /shop/items?page=1 HTTP/1.1\r\n"
                        + "Host: example.com\r\n"
                        + "Connection: keep-alive, X-Secret-Hop\r\n"
                        + "X-Secret-Hop: 1\r\n"
                        + "User-Agent: test\r\n\r\n").getBytes(StandardCharsets.UTF_8)),
                clientOut, proxyOpts(backend));
        backend.thread.join(5000);
        String resp = clientOut.toString(StandardCharsets.UTF_8);
        check("proxy get status", r.status == 200 && r.backendReached,
                r.status + " " + r.error);
        check("proxy get body", resp.endsWith("hello"), resp);
        check("proxy resp connection close", resp.contains("Connection: close"), resp);
        check("proxy xff", backend.capturedHead.contains(
                "X-Forwarded-For: 203.0.113.7"), backend.capturedHead);
        check("proxy xfp", backend.capturedHead.contains("X-Forwarded-Proto: https"),
                backend.capturedHead);
        check("proxy xfh", backend.capturedHead.contains(
                "X-Forwarded-Host: example.com"), backend.capturedHead);
        check("proxy host kept", backend.capturedHead.contains("Host: example.com"),
                backend.capturedHead);
        check("proxy hop-by-hop stripped",
                !backend.capturedHead.contains("X-Secret-Hop")
                        && !backend.capturedHead.contains("keep-alive"),
                backend.capturedHead);
        check("proxy request line", backend.capturedHead.startsWith(
                "GET /shop/items?page=1 HTTP/1.1"), backend.capturedHead);

        // POST body 转发
        FakeBackend postBackend = new FakeBackend(
                "HTTP/1.1 201 Created\r\nContent-Length: 2\r\n\r\nok");
        ByteArrayOutputStream postOut = new ByteArrayOutputStream();
        ProxyResult pr = JavaProjectCore.proxyOnce(
                new ByteArrayInputStream((
                        "POST /api/login HTTP/1.1\r\nHost: example.com\r\n"
                        + "Content-Type: application/json\r\n"
                        + "Content-Length: 7\r\n\r\n{\"a\":1}")
                        .getBytes(StandardCharsets.UTF_8)),
                postOut, proxyOpts(postBackend));
        postBackend.thread.join(5000);
        check("proxy post status+body", pr.status == 201
                && "{\"a\":1}".equals(postBackend.capturedBody)
                && pr.requestBodyBytes == 7,
                pr.status + " " + postBackend.capturedBody);

        // chunked 响应原样转发
        FakeBackend chunkBackend = new FakeBackend(
                "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n"
                + "5\r\nhello\r\n0\r\n\r\n");
        ByteArrayOutputStream chunkOut = new ByteArrayOutputStream();
        ProxyResult cr = JavaProjectCore.proxyOnce(
                new ByteArrayInputStream(
                        "GET / HTTP/1.1\r\nHost: x\r\n\r\n"
                                .getBytes(StandardCharsets.UTF_8)),
                chunkOut, proxyOpts(chunkBackend));
        chunkBackend.thread.join(5000);
        check("proxy chunked response", cr.status == 200
                && chunkOut.toString(StandardCharsets.UTF_8)
                        .contains("5\r\nhello\r\n0\r\n\r\n"),
                chunkOut.toString(StandardCharsets.UTF_8));

        // absolute-form：主机丢弃，只留路径（防 SSRF）
        FakeBackend absBackend = new FakeBackend(
                "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
        JavaProjectCore.proxyOnce(
                new ByteArrayInputStream(
                        ("GET http://evil.example.com/steal HTTP/1.1\r\n"
                                + "Host: evil.example.com\r\n\r\n")
                                .getBytes(StandardCharsets.UTF_8)),
                new ByteArrayOutputStream(), proxyOpts(absBackend));
        absBackend.thread.join(5000);
        check("proxy absolute-form path only",
                absBackend.capturedHead.startsWith("GET /steal HTTP/1.1"),
                absBackend.capturedHead);

        // 后端连不上 → 502 中文页
        ProxyOptions downOpts = proxyOpts(new JavaProjectCore.BackendConnector() {
            @Override
            public JavaProjectCore.BackendConnection connect(int p, int ct, int rt)
                    throws IOException {
                throw new IOException("Connection refused");
            }
        });
        ByteArrayOutputStream downOut = new ByteArrayOutputStream();
        ProxyResult dr = JavaProjectCore.proxyOnce(
                new ByteArrayInputStream(
                        "GET / HTTP/1.1\r\nHost: x\r\n\r\n"
                                .getBytes(StandardCharsets.UTF_8)),
                downOut, downOpts);
        check("proxy backend down 502", dr.status == 502
                && downOut.toString(StandardCharsets.UTF_8).contains("502"),
                dr.status + " " + downOut.toString(StandardCharsets.UTF_8));

        // CONNECT 不支持
        ByteArrayOutputStream connectOut = new ByteArrayOutputStream();
        ProxyResult connR = JavaProjectCore.proxyOnce(
                new ByteArrayInputStream(
                        "CONNECT example.com:443 HTTP/1.1\r\nHost: x\r\n\r\n"
                                .getBytes(StandardCharsets.UTF_8)),
                connectOut, proxyOpts(new FakeBackend("")));
        check("proxy CONNECT rejected", connR.status == 501,
                String.valueOf(connR.status));
    }

    // ------------------------------------------------------------------
    // ------------------------------------------------------------------
    // v2.4 多服务 Spring Cloud（roncoo 风格合成 fixture，不含第三方源码）
    static void testMultiServiceCloud(File base) throws Exception {
        File root = dir(base, "cloud-app");
        write(new File(root, "pom.xml"),
                "<project>\n"
                + "  <parent><artifactId>spring-boot-starter-parent</artifactId>"
                + "<version>3.4.5</version></parent>\n"
                + "  <artifactId>edu</artifactId><packaging>pom</packaging>\n"
                + "  <properties><java.version>17</java.version></properties>\n"
                + "  <dependencyManagement><dependencies><dependency>"
                + "<artifactId>spring-cloud-starter-alibaba-nacos-discovery</artifactId>"
                + "</dependency></dependencies></dependencyManagement>\n"
                + "  <modules><module>edu-common</module><module>edu-feign</module>"
                + "<module>edu-gateway</module><module>edu-service</module></modules>\n"
                + "</project>\n");
        write(new File(root, "edu-common/pom.xml"),
                "<project><artifactId>edu-common</artifactId><dependencies>"
                + "<dependency><artifactId>spring-boot-starter</artifactId></dependency>"
                + "</dependencies></project>\n");
        write(new File(root, "edu-feign/pom.xml"),
                "<project><artifactId>edu-feign</artifactId><dependencies>"
                + "<dependency><artifactId>spring-cloud-starter-openfeign</artifactId></dependency>"
                + "</dependencies></project>\n");
        write(new File(root, "edu-gateway/pom.xml"),
                "<project><artifactId>edu-gateway</artifactId><dependencies>"
                + "<dependency><artifactId>spring-cloud-starter-gateway</artifactId></dependency>"
                + "<dependency><artifactId>spring-cloud-starter-alibaba-nacos-discovery</artifactId></dependency>"
                + "<dependency><artifactId>spring-cloud-starter-alibaba-nacos-config</artifactId></dependency>"
                + "</dependencies><build><plugins><plugin>"
                + "<artifactId>spring-boot-maven-plugin</artifactId>"
                + "</plugin></plugins></build></project>\n");
        write(new File(root, "edu-gateway/src/main/java/com/edu/GatewayApplication.java"),
                "package com.edu;\n@SpringBootApplication\n"
                + "public class GatewayApplication {}\n");
        write(new File(root, "edu-gateway/src/main/resources/application.yml"),
                "server:\n  port: 7700\nspring:\n  application:\n    name: edu-gateway\n"
                + "  cloud:\n    nacos:\n      discovery:\n        server-addr: 127.0.0.1:8848\n"
                + "    gateway:\n      routes:\n        - id: course\n"
                + "          uri: lb://edu-service-course\n"
                + "          predicates:\n            - Path=/course/**\n");
        write(new File(root, "edu-service/pom.xml"),
                "<project><artifactId>edu-service</artifactId>"
                + "<packaging>pom</packaging><modules>"
                + "<module>edu-service-course</module>"
                + "<module>edu-service-user</module></modules></project>\n");
        for (String svc : new String[]{"course", "user"}) {
            String mod = "edu-service/edu-service-" + svc;
            write(new File(root, mod + "/pom.xml"),
                    "<project><artifactId>edu-service-" + svc + "</artifactId>"
                    + "<dependencies>"
                    + "<dependency><artifactId>spring-boot-starter-web</artifactId></dependency>"
                    + "<dependency><artifactId>spring-cloud-starter-alibaba-nacos-discovery</artifactId></dependency>"
                    + "<dependency><artifactId>seata-spring-boot-starter</artifactId></dependency>"
                    + "<dependency><artifactId>mysql-connector-j</artifactId></dependency>"
                    + "<dependency><artifactId>spring-boot-starter-data-redis</artifactId></dependency>"
                    + "</dependencies><build><plugins><plugin>"
                    + "<artifactId>spring-boot-maven-plugin</artifactId>"
                    + "</plugin></plugins></build></project>\n");
            String cls = svc.equals("course") ? "Course" : "User";
            write(new File(root, mod + "/src/main/java/com/edu/" + cls
                            + "Application.java"),
                    "package com.edu;\n@SpringBootApplication\n"
                    + "public class " + cls + "Application {}\n");
            write(new File(root, mod + "/src/main/resources/application.yml"),
                    "server:\n  port: " + (svc.equals("course") ? 7710 : 7720)
                    + "\nspring:\n  application:\n    name: edu-service-" + svc
                    + "\n  datasource:\n    url: jdbc:mysql://localhost:3306/edu_db\n"
                    + "    username: root\n  data:\n    redis:\n      host: 127.0.0.1\n"
                    + "  cloud:\n    nacos:\n      server-addr: 127.0.0.1:8848\n");
        }
        write(new File(root, "doc/edu.sql"), "CREATE TABLE t(x int);");

        JavaProjectCore.DetectOptions opts = new JavaProjectCore.DetectOptions();
        opts.bundledJdkMajor = 17;
        ProjectInfo info = JavaProjectCore.detect(root, opts);
        List<JavaProjectCore.ModuleInfo> runnable =
                JavaProjectCore.runnableModules(info);
        check("cloud nested modules found", info.modules.size() == 6,
                String.valueOf(info.modules.size()));
        check("cloud multiService", info.multiService && runnable.size() == 3,
                runnable.size() + " " + info.summary);
        check("cloud gateway entry last in start order",
                "gateway".equals(runnable.get(2).role)
                        && "edu-gateway".equals(info.gatewayModuleRel)
                        && "edu-gateway".equals(info.bootModuleRel),
                runnable.get(2).relativePath);
        check("cloud service names from config",
                "edu-service-course".equals(runnable.get(0).serviceName)
                        && "edu-service-user".equals(runnable.get(1).serviceName),
                runnable.get(0).serviceName + "/" + runnable.get(1).serviceName);
        check("cloud nacos+seata detected", info.needsNacos && info.hasSeata,
                info.needsNacos + "/" + info.hasSeata);
        check("cloud mysql+redis", info.needsMysql && info.needsRedis, "");
        check("cloud backendOnly", info.backendOnly, info.summary);
        check("cloud gateway route parsed",
                JavaProjectCore.apiPathHints(info).contains("/course/**"),
                JavaProjectCore.apiPathHints(info).toString());
        check("cloud summary multi", info.summary.contains("3 个服务"),
                info.summary);
        check("cloud risk nacos explained", risksContain(info, "Nacos"),
                info.risks.toString());

        // 构建计划：一次构建全部服务
        BuildOptions bo = new BuildOptions();
        BuildPlan bp = JavaProjectCore.buildPlan(info, bo);
        check("cloud build all services -pl",
                bp.command.contains(
                        "edu-service/edu-service-course,edu-service/edu-service-user,edu-gateway")
                        && bp.command.contains("-am"),
                bp.command.toString());

        // 编排计划：端口/内存/注入
        JavaProjectCore.MultiOptions mo = new JavaProjectCore.MultiOptions();
        mo.deviceRamMb = 8192;
        mo.mysqlDatabase = "edu_db";
        mo.mysqlUsername = "edu_db";
        mo.mysqlPassword = "x";
        mo.redisPort = 16379;
        mo.freePorts.addAll(Arrays.asList(18081, 18082, 18083));
        List<JavaProjectCore.ServicePlan> plans =
                JavaProjectCore.multiServicePlan(info, mo);
        check("cloud plans count+order", plans.size() == 3
                && "gateway".equals(plans.get(2).role)
                && plans.get(0).startOrder == 0, plans.size() + "");
        Set<Integer> ports = new HashSet<>();
        int totalHeap = 0;
        for (JavaProjectCore.ServicePlan sp : plans) {
            ports.add(sp.port);
            totalHeap += sp.heapMb;
        }
        check("cloud ports distinct", ports.size() == 3, ports.toString());
        check("cloud heap within budget", totalHeap
                <= JavaProjectCore.totalHeapBudgetMb(8192)
                && plans.get(2).heapMb <= plans.get(0).heapMb,
                totalHeap + " gw=" + plans.get(2).heapMb);
        String gwProps = plans.get(2).systemProps.toString();
        check("cloud nacos disabled + simple instances",
                gwProps.contains("spring.cloud.nacos.discovery.enabled=false")
                        && gwProps.contains("spring.cloud.nacos.config.enabled=false")
                        && gwProps.contains("instances.edu-service-course[0].uri=http://127.0.0.1:18081")
                        && gwProps.contains("instances.edu-service-user[0].uri=http://127.0.0.1:18082"),
                gwProps);
        check("cloud gateway local routes kept (no synth)",
                !gwProps.contains("phoneserver-"), gwProps);
        String courseProps = plans.get(0).systemProps.toString();
        check("cloud seata disabled", courseProps.contains("seata.enabled=false"),
                courseProps);
        check("cloud db injected per service",
                plans.get(0).env.getOrDefault("SPRING_DATASOURCE_URL", "")
                        .contains("/edu_db?")
                        && plans.get(1).env.containsKey("SPRING_DATASOURCE_URL"),
                plans.get(0).env.toString());
        check("cloud redis injected",
                "16379".equals(plans.get(0).env.get("SPRING_DATA_REDIS_PORT")),
                plans.get(0).env.toString());
        check("cloud gateway no datasource",
                !plans.get(2).env.containsKey("SPRING_DATASOURCE_URL"),
                plans.get(2).env.toString());
        check("cloud entry is gateway",
                JavaProjectCore.entryPlan(plans).port == plans.get(2).port, "");

        // 网关无本地路由时补路由
        ProjectInfo noRoutes = JavaProjectCore.detect(root, opts);
        for (JavaProjectCore.ModuleInfo mi : noRoutes.modules) {
            mi.gatewayRoutePaths.clear();
        }
        List<JavaProjectCore.ServicePlan> plans2 =
                JavaProjectCore.multiServicePlan(noRoutes, mo);
        String gw2 = plans2.get(2).systemProps.toString();
        check("cloud synth routes when nacos-only",
                gw2.contains("Path=/course/**")
                        && gw2.contains("Path=/api/course/**")
                        && gw2.contains("StripPrefix=1")
                        && gw2.contains("uri=http://127.0.0.1:18081"),
                gw2);

        // 产物逐模块定位 + 停止清理语义（计划层：每服务独立 jar/端口）
        writeJar(new File(root,
                "edu-service/edu-service-course/target/course.jar"),
                "Manifest-Version: 1.0\n"
                + "Main-Class: org.springframework.boot.loader.JarLauncher\n"
                + "Start-Class: com.edu.CourseApplication\n\n");
        writeJar(new File(root,
                "edu-service/edu-service-course/target/course-sources.jar"),
                "Manifest-Version: 1.0\nMain-Class: x.Y\n\n");
        File courseJar = JavaProjectCore.findBuiltJarForModule(
                info, runnable.get(0));
        check("cloud per-module jar", courseJar != null
                && courseJar.getName().equals("course.jar"),
                String.valueOf(courseJar));

        // 纯后端说明页
        String page = JavaProjectCore.backendOnlyPageHtml(info.summary,
                Arrays.asList("edu-gateway（网关入口）：运行中"),
                JavaProjectCore.apiPathHints(info));
        check("cloud landing page", page.contains("后端已经启动")
                && page.contains("/course/**")
                && page.contains("前端"), page);

        // 小内存分档不超预算太多且有提示
        JavaProjectCore.MultiOptions small = new JavaProjectCore.MultiOptions();
        small.deviceRamMb = 2048;
        List<JavaProjectCore.ServicePlan> smallPlans =
                JavaProjectCore.multiServicePlan(info, small);
        check("cloud small ram heap floor",
                smallPlans.get(0).heapMb >= 160
                        && smallPlans.get(0).heapMb <= 256,
                String.valueOf(smallPlans.get(0).heapMb));

        // Java 21 提前拦截
        File j21 = dir(base, "java21-app");
        write(new File(j21, "pom.xml"),
                "<project><parent><artifactId>spring-boot-starter-parent</artifactId>"
                + "<version>3.4.5</version></parent>"
                + "<artifactId>j21</artifactId>"
                + "<properties><java.version>21</java.version></properties>"
                + "<dependencies><dependency>"
                + "<artifactId>spring-boot-starter-web</artifactId></dependency>"
                + "</dependencies></project>\n");
        write(new File(j21, "src/main/java/com/j/JApplication.java"),
                "package com.j;\n@SpringBootApplication\n"
                + "public class JApplication {}\n");
        ProjectInfo j21info = JavaProjectCore.detect(j21, opts);
        check("java21 blocked early", j21info.javaTooNew
                && j21info.javaTooNewText.contains("Java 21")
                && j21info.javaTooNewText.contains("构建前"),
                j21info.javaTooNewText);

        // 单服务不回退：旧单模块仍是单服务、构建计划不变
        ProjectInfo single = JavaProjectCore.detect(new File(base, "single"), opts);
        check("single not multiService", !single.multiService
                && JavaProjectCore.runnableModules(single).size() == 1, "");
        BuildPlan singlePlan = JavaProjectCore.buildPlan(single, new BuildOptions());
        check("single build plan no -pl", !singlePlan.command.contains("-pl"),
                singlePlan.command.toString());

        // Nacos/无实例日志翻译
        check("log nacos", hasCode(
                "com.alibaba.nacos.api.exception.NacosException: "
                        + "failed to connect to nacos", "nacos-connect"), "");
        check("log no instances", hasCode(
                "No instances available for edu-service-course",
                "no-instances"), "");
        check("short name", "course".equals(
                JavaProjectCore.shortServiceName(
                        "roncoo-education-service-course", "")), "");
    }

    // ------------------------------------------------------------------
    static void testParseHelpers() {
        check("java major 1.8", JavaProjectCore.parseJavaMajor("1.8") == 8, "");
        check("java major 17", JavaProjectCore.parseJavaMajor("17") == 17, "");
        check("java major 21.0.1", JavaProjectCore.parseJavaMajor("21.0.1") == 21, "");
        check("java major placeholder", JavaProjectCore.parseJavaMajor("${x}") == 0, "");
        check("java major empty", JavaProjectCore.parseJavaMajor("") == 0, "");
    }
}
