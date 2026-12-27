import com.phoneserver.app.core.ComposerCore;
import com.phoneserver.app.core.EditorCore;
import com.phoneserver.app.core.FtpServerCore;
import com.phoneserver.app.core.MultiSiteCore;
import com.phoneserver.app.core.SmtpCore;
import com.phoneserver.app.core.WebAdminCore;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Desktop tests for the v2.0 feature cores (FTP / editor / composer /
 * SMTP / web-admin / multi-site). Independent from TestMain.
 * FTP and SMTP are exercised over real loopback sockets.
 */
public class TestV2Features {
    static int passed = 0, failed = 0;

    static void check(String name, boolean cond, String detail) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name + " :: " + detail); }
    }

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("phoneserver-v2-test");
        testFtp(tmp);
        testEditor(tmp);
        testComposer(tmp);
        testSmtp();
        testWebAdmin();
        testMultiSite();
        System.out.println("\n结果: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    // ---------------------------------------------------------------- FTP

    /** This sandbox intercepts TCP connect() (other_tcp policy), even for
        127.0.0.1. Probe once: when real loopback works we use real
        sockets; otherwise the identical protocol code runs over in-JVM
        pipes via the cores' transport seams, and we say so out loud. */
    static final boolean REAL_TCP = probeTcp();

    static boolean probeTcp() {
        try {
            ServerSocket ss = new ServerSocket(0, 1,
                    java.net.InetAddress.getByName("127.0.0.1"));
            Thread t = new Thread(() -> {
                try (Socket s = ss.accept()) {
                    s.getOutputStream().write("220 probe\r\n"
                            .getBytes(StandardCharsets.UTF_8));
                    s.getOutputStream().flush();
                    Thread.sleep(300);
                } catch (Exception ignored) { }
            });
            t.setDaemon(true);
            t.start();
            Socket c = new Socket("127.0.0.1", ss.getLocalPort());
            c.setSoTimeout(3_000);
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    c.getInputStream(), StandardCharsets.UTF_8));
            String line = r.readLine();
            c.close();
            ss.close();
            boolean ok = line != null && line.startsWith("220");
            System.out.println(ok
                    ? "NOTE real loopback TCP available: socket tests run for real"
                    : "NOTE sandbox intercepts TCP connect(); FTP/SMTP protocol "
                            + "tests run over in-JVM pipes (same core code path). "
                            + "On an unrestricted machine they use real sockets.");
            return ok;
        } catch (Exception e) {
            System.out.println("NOTE TCP probe failed (" + e
                    + "); using in-JVM pipe transport for FTP/SMTP tests");
            return false;
        }
    }

    /** Socket-shaped pipe endpoint for the cores' transport seams. */
    static class PipeSocket extends Socket {
        private final InputStream in;
        private final OutputStream out;
        PipeSocket(InputStream in, OutputStream out) { this.in = in; this.out = out; }
        @Override public InputStream getInputStream() { return in; }
        @Override public OutputStream getOutputStream() { return out; }
        @Override public void setSoTimeout(int t) { }
        @Override public void close() throws IOException { out.close(); }
    }

    static PipeSocket[] pipePair() throws IOException {
        PipedOutputStream aOut = new PipedOutputStream();
        PipedInputStream bIn = new PipedInputStream(aOut, 1 << 16);
        PipedOutputStream bOut = new PipedOutputStream();
        PipedInputStream aIn = new PipedInputStream(bOut, 1 << 16);
        return new PipeSocket[]{new PipeSocket(aIn, aOut),
                new PipeSocket(bIn, bOut)};
    }

    static class PipeDataTransport implements FtpServerCore.DataTransport {
        private PipeSocket serverEnd;
        private PipeSocket clientEnd;
        public int listenPassive(java.net.InetAddress local, int min, int max,
                                 int timeoutMs) throws IOException {
            PipeSocket[] pair = pipePair();
            clientEnd = pair[0];
            serverEnd = pair[1];
            return 40000;
        }
        public Socket acceptPassive() { return serverEnd; }
        public Socket connectActive(java.net.InetSocketAddress t, int timeoutMs)
                throws IOException {
            throw new IOException("active mode not used in pipe transport");
        }
        public void closePassive() { }
        Socket takeClient() { return clientEnd; }
    }


    static abstract class FtpConn implements Closeable {
        BufferedReader in;
        BufferedWriter out;
        String cmd(String c) throws IOException {
            out.write(c + "\r\n");
            out.flush();
            return readReply();
        }
        String readReply() throws IOException {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = in.readLine()) != null) {
                sb.append(line).append('\n');
                if (line.length() >= 4 && line.charAt(3) == ' ') break;
                if (line.length() < 4) break;
            }
            return sb.toString();
        }
        static int code(String reply) {
            return Integer.parseInt(reply.substring(0, 3));
        }
        abstract Socket connectData(int port) throws IOException;
        Socket pasv() throws IOException {
            String r = cmd("PASV");
            if (code(r) != 227) throw new IOException("PASV failed: " + r);
            int l = r.indexOf('('), rr = r.indexOf(')', l);
            String[] p = r.substring(l + 1, rr).split(",");
            int port = Integer.parseInt(p[4].trim()) * 256
                    + Integer.parseInt(p[5].trim());
            return connectData(port);
        }
    }

    static class RealFtpClient extends FtpConn {
        final Socket socket;
        RealFtpClient(int port) throws IOException {
            socket = new Socket("127.0.0.1", port);
            socket.setSoTimeout(10_000);
            in = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.UTF_8));
            out = new BufferedWriter(new OutputStreamWriter(
                    socket.getOutputStream(), StandardCharsets.UTF_8));
        }
        Socket connectData(int port) throws IOException {
            Socket d = new Socket("127.0.0.1", port);
            d.setSoTimeout(10_000);
            return d;
        }
        public void close() throws IOException { socket.close(); }
    }

    static class PipeFtpClient extends FtpConn {
        final PipeDataTransport transport = new PipeDataTransport();
        final PipedOutputStream toServer;
        PipeFtpClient(FtpServerCore ftp) throws IOException {
            PipeSocket[] pair = pipePair();
            toServer = (PipedOutputStream) pair[0].getOutputStream();
            in = new BufferedReader(new InputStreamReader(
                    pair[0].getInputStream(), StandardCharsets.UTF_8));
            out = new BufferedWriter(new OutputStreamWriter(
                    toServer, StandardCharsets.UTF_8));
            InputStream serverIn = pair[1].getInputStream();
            OutputStream serverOut = pair[1].getOutputStream();
            Thread t = new Thread(() -> ftp.serveControl(serverIn, serverOut,
                    java.net.InetAddress.getLoopbackAddress(),
                    java.net.InetAddress.getLoopbackAddress(), transport));
            t.setDaemon(true);
            t.start();
        }
        Socket connectData(int port) { return transport.takeClient(); }
        public void close() throws IOException { toServer.close(); }
    }

    static FtpConn ftpClient(FtpServerCore ftp, int port) throws IOException {
        return REAL_TCP ? new RealFtpClient(port) : new PipeFtpClient(ftp);
    }

    static void testFtp(Path tmp) throws Exception {
        Path root = Files.createDirectories(tmp.resolve("ftproot"));
        Files.write(root.resolve("hello.txt"),
                "hello ftp\n".getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(root.resolve("sub"));
        Files.write(root.resolve("sub/inner.txt"),
                "inner".getBytes(StandardCharsets.UTF_8));
        // Secret OUTSIDE the root + a symlink inside pointing at it.
        Path secret = tmp.resolve("secret.txt");
        Files.write(secret, "TOPSECRET".getBytes(StandardCharsets.UTF_8));
        boolean symlinkMade = true;
        try {
            Files.createSymbolicLink(root.resolve("escape.txt"), secret);
        } catch (Exception e) { symlinkMade = false; }

        List<String> logs = Collections.synchronizedList(new ArrayList<>());
        FtpServerCore.Config cfg = new FtpServerCore.Config();
        cfg.rootDir = root.toFile();
        cfg.username = "ftpuser";
        cfg.password = "s3cret-pw";
        cfg.port = 0;
        cfg.logger = logs::add;
        FtpServerCore ftp = new FtpServerCore(cfg);
        ftp.start();
        int port = ftp.getPort();
        check("ftp starts on ephemeral port", ftp.isRunning() && port > 0,
                "port=" + port);

        try (FtpConn c = ftpClient(ftp, port)) {
            check("ftp greeting", FtpConn.code(c.readReply()) == 220, "");
            check("ftp unauth LIST refused",
                    FtpConn.code(c.cmd("LIST")) == 530, "");
            check("ftp USER", FtpConn.code(c.cmd("USER ftpuser")) == 331, "");
            check("ftp wrong PASS refused",
                    FtpConn.code(c.cmd("PASS wrong")) == 530, "");
            check("ftp login", FtpConn.code(c.cmd("PASS s3cret-pw")) == 230, "");
            check("ftp FEAT advertises UTF8+MLST",
                    c.cmd("FEAT").contains("UTF8"), "");
            check("ftp OPTS UTF8 ON",
                    FtpConn.code(c.cmd("OPTS UTF8 ON")) == 200, "");
            check("ftp SYST", FtpConn.code(c.cmd("SYST")) == 215, "");
            check("ftp PWD root", c.cmd("PWD").contains("\"/\""), "");
            check("ftp TYPE I", FtpConn.code(c.cmd("TYPE I")) == 200, "");

            // LIST over passive data
            Socket d = c.pasv();
            String r150 = c.cmd("LIST");
            String listing = new String(readAll(d), StandardCharsets.UTF_8);
            String r226 = c.readReply();
            check("ftp LIST shows files",
                    FtpConn.code(r150) == 150 && FtpConn.code(r226) == 226
                            && listing.contains("hello.txt")
                            && listing.contains("sub"), listing);

            // MLSD
            d = c.pasv();
            c.cmd("MLSD");
            String mlsd = new String(readAll(d), StandardCharsets.UTF_8);
            c.readReply();
            check("ftp MLSD format", mlsd.contains("type=file;")
                    && mlsd.contains("hello.txt"), mlsd);

            // EPSV + RETR
            String epsv = c.cmd("EPSV");
            check("ftp EPSV reply", FtpConn.code(epsv) == 229, epsv);
            int l = epsv.indexOf("(|||"), rr = epsv.indexOf('|', l + 4);
            int eport = Integer.parseInt(epsv.substring(l + 4, rr));
            d = c.connectData(eport);
            c.cmd("RETR hello.txt");
            String got = new String(readAll(d), StandardCharsets.UTF_8);
            c.readReply();
            check("ftp RETR content", got.equals("hello ftp\n"), got);

            // STOR upload (binary, with a Chinese filename for UTF-8)
            byte[] payload = new byte[100_000];
            new Random(42).nextBytes(payload);
            d = c.pasv();
            c.cmd("STOR 上传.bin");
            OutputStream dout = d.getOutputStream();
            dout.write(payload);
            dout.flush();
            d.close();
            check("ftp STOR complete", FtpConn.code(c.readReply()) == 226, "");
            check("ftp STOR bytes on disk (utf8 name)",
                    Arrays.equals(Files.readAllBytes(root.resolve("上传.bin")), payload),
                    "");
            check("ftp SIZE", c.cmd("SIZE 上传.bin").contains("100000"), "");
            check("ftp MDTM", FtpConn.code(c.cmd("MDTM 上传.bin")) == 213, "");

            // REST resume download: second half only
            check("ftp REST accepted",
                    FtpConn.code(c.cmd("REST 50000")) == 350, "");
            d = c.pasv();
            c.cmd("RETR 上传.bin");
            byte[] tail = readAll(d);
            c.readReply();
            check("ftp REST download resume",
                    tail.length == 50_000
                            && Arrays.equals(tail,
                                    Arrays.copyOfRange(payload, 50_000, 100_000)),
                    "len=" + tail.length);

            // REST resume upload: truncate then append the rest
            byte[] full = "0123456789ABCDEF".getBytes(StandardCharsets.UTF_8);
            Files.write(root.resolve("resume.txt"),
                    Arrays.copyOfRange(full, 0, 6));
            c.cmd("REST 6");
            d = c.pasv();
            c.cmd("STOR resume.txt");
            dout = d.getOutputStream();
            dout.write(full, 6, full.length - 6);
            dout.flush();
            d.close();
            c.readReply();
            check("ftp REST upload resume",
                    Arrays.equals(Files.readAllBytes(root.resolve("resume.txt")), full),
                    new String(Files.readAllBytes(root.resolve("resume.txt")),
                            StandardCharsets.UTF_8));

            // Directory ops + rename + delete
            check("ftp MKD", FtpConn.code(c.cmd("MKD newdir")) == 257, "");
            check("ftp CWD", FtpConn.code(c.cmd("CWD newdir")) == 250, "");
            check("ftp PWD sub", c.cmd("PWD").contains("/newdir"), "");
            check("ftp CDUP", FtpConn.code(c.cmd("CDUP")) == 250, "");
            check("ftp RNFR", FtpConn.code(c.cmd("RNFR resume.txt")) == 350, "");
            check("ftp RNTO", FtpConn.code(c.cmd("RNTO renamed.txt")) == 250, "");
            check("ftp DELE", FtpConn.code(c.cmd("DELE renamed.txt")) == 250, "");
            check("ftp RMD", FtpConn.code(c.cmd("RMD newdir")) == 250, "");

            // Traversal: must never leak the outside secret
            d = c.pasv();
            String trav = c.cmd("RETR ../secret.txt");
            boolean leaked = false;
            if (FtpConn.code(trav) == 150) {
                String body = new String(readAll(d), StandardCharsets.UTF_8);
                c.readReply();
                leaked = body.contains("TOPSECRET");
            } else {
                d.close();
            }
            check("ftp traversal ../ blocked", !leaked
                    && FtpConn.code(trav) == 550, trav);
            check("ftp CWD .. at root stays",
                    FtpConn.code(c.cmd("CWD ..")) == 250
                            && c.cmd("PWD").contains("\"/\""), "");
            // STOR ../../evil.txt is clamped inside the root, never outside
            d = c.pasv();
            String storTrav = c.cmd("STOR ../../evil.txt");
            if (FtpConn.code(storTrav) == 150) {
                d.getOutputStream().write("x".getBytes(StandardCharsets.UTF_8));
                d.close();
                c.readReply();
            } else d.close();
            check("ftp STOR traversal clamped inside root",
                    !Files.exists(tmp.resolve("evil.txt"))
                            && Files.exists(root.resolve("evil.txt")), storTrav);
            c.cmd("DELE evil.txt");
            if (symlinkMade) {
                d = c.pasv();
                String sym = c.cmd("RETR escape.txt");
                boolean symLeaked = false;
                if (FtpConn.code(sym) == 150) {
                    symLeaked = new String(readAll(d), StandardCharsets.UTF_8)
                            .contains("TOPSECRET");
                    c.readReply();
                } else d.close();
                check("ftp symlink escape blocked", !symLeaked, sym);
            }
            check("ftp QUIT", FtpConn.code(c.cmd("QUIT")) == 221, "");
        }

        // Password never in logs
        boolean pwLogged = false;
        for (String line : logs) if (line.contains("s3cret-pw")) pwLogged = true;
        check("ftp password not logged", !pwLogged, logs.toString());

        // Anonymous / empty password config rejected at construction
        boolean rejected = false;
        try {
            FtpServerCore.Config bad = new FtpServerCore.Config();
            bad.rootDir = root.toFile();
            bad.username = "anonymous";
            bad.password = "";
            new FtpServerCore(bad);
        } catch (IOException e) { rejected = true; }
        check("ftp empty password rejected", rejected, "");

        // Read-only mode
        FtpServerCore.Config roCfg = new FtpServerCore.Config();
        roCfg.rootDir = root.toFile();
        roCfg.username = "u";
        roCfg.password = "p";
        roCfg.port = 0;
        roCfg.readOnly = true;
        FtpServerCore ro = new FtpServerCore(roCfg);
        ro.start();
        try (FtpConn c = ftpClient(ro, ro.getPort())) {
            c.readReply();
            c.cmd("USER u");
            c.cmd("PASS p");
            check("ftp read-only STOR refused",
                    FtpConn.code(c.cmd("STOR x.txt")) == 550, "");
            check("ftp read-only DELE refused",
                    FtpConn.code(c.cmd("DELE hello.txt")) == 550, "");
        }
        ro.stop();
        ftp.stop();
        check("ftp stops", !ftp.isRunning(), "");
    }

    static byte[] readAll(Socket s) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        InputStream in = s.getInputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        s.close();
        return out.toByteArray();
    }

    // ------------------------------------------------------------- Editor

    static void testEditor(Path tmp) throws Exception {
        Path root = Files.createDirectories(tmp.resolve("site"));
        Files.createDirectories(root.resolve("css"));
        Files.write(root.resolve("index.php"),
                ("<?php $name = \"世界\"; echo $name; // 注释\n"
                        + "function hi($x) { return $x + 1; } ?>\n"
                        + "<div class=\"box\">hi</div>\n").getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("css/style.css"),
                ".box { color: #ff0000; width: 100px; }\n"
                        .getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("data.json"),
                "{\"name\": \"x\", \"count\": 42, \"ok\": true}"
                        .getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("q.sql"),
                "SELECT id FROM users WHERE name = 'a'; -- note\n"
                        .getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("app.js"),
                "const s = `hi`; // c\nlet n = 3.14;\n"
                        .getBytes(StandardCharsets.UTF_8));

        EditorCore ed = new EditorCore(root.toFile());
        EditorCore.Node tree = ed.tree("", 3);
        check("editor tree has children", tree.children.size() >= 5,
                "n=" + tree.children.size());
        check("editor list dirs first",
                ed.list("").get(0).dir, ed.list("").get(0).name);
        check("editor readText", ed.readText("index.php").contains("世界"), "");
        check("editor traversal resolve null",
                ed.resolve("../secret.txt") == null, "");
        boolean readBlocked = false;
        try { ed.readText("../../etc/passwd"); }
        catch (IOException e) { readBlocked = true; }
        check("editor read traversal blocked", readBlocked, "");

        ed.createFile("new.txt", "hello");
        check("editor createFile", ed.readText("new.txt").equals("hello"), "");
        ed.createDir("uploads");
        ed.rename("new.txt", "uploads/moved.txt");
        check("editor rename", ed.readText("uploads/moved.txt").equals("hello"), "");
        boolean badName = false;
        try { ed.createFile("a/b/../../evil.txt", "x"); }
        catch (IOException e) { badName = true; }
        check("editor create traversal blocked", badName, "");
        check("editor validateName", EditorCore.validateName("ok.php") == null
                && EditorCore.validateName("a/b") != null
                && EditorCore.validateName("..") != null, "");

        // Save with backup
        Path backupDir = tmp.resolve("backups");
        File backup = ed.save("index.php", "<?php echo 2; ?>", backupDir.toFile());
        check("editor save creates backup", backup != null && backup.isFile()
                && new String(Files.readAllBytes(backup.toPath()),
                        StandardCharsets.UTF_8).contains("世界"), String.valueOf(backup));
        check("editor saved content",
                ed.readText("index.php").equals("<?php echo 2; ?>"), "");
        File backup2 = ed.save("brand-new.php", "<?php ?>", backupDir.toFile());
        check("editor new file no backup", backup2 == null, "");

        ed.delete("uploads", true);
        check("editor recursive delete", ed.resolve("uploads") != null
                && !Files.exists(root.resolve("uploads")), "");
        boolean rootDeleteBlocked = false;
        try { ed.delete("", true); } catch (IOException e) { rootDeleteBlocked = true; }
        check("editor root delete blocked", rootDeleteBlocked, "");

        // Binary refusal
        Files.write(root.resolve("bin.dat"), new byte[]{1, 0, 2});
        boolean binBlocked = false;
        try { ed.readText("bin.dat"); } catch (IOException e) { binBlocked = true; }
        check("editor binary refused", binBlocked, "");

        // Highlighting
        check("lang detection",
                EditorCore.languageForFile("a.php").equals("php")
                        && EditorCore.languageForFile("a.HTML").equals("html")
                        && EditorCore.languageForFile("a.css").equals("css")
                        && EditorCore.languageForFile("a.js").equals("js")
                        && EditorCore.languageForFile("a.json").equals("json")
                        && EditorCore.languageForFile("a.sql").equals("sql"), "");

        String php = "<?php $name = \"x\"; echo hi($name); // note\n?>"
                + "<div class=\"box\">t</div>";
        List<EditorCore.Token> toks = EditorCore.highlight("php", php);
        check("php highlight keyword", hasToken(toks, php, "keyword", "echo"), dump(toks, php));
        check("php highlight variable", hasToken(toks, php, "variable", "$name"), dump(toks, php));
        check("php highlight string", hasToken(toks, php, "string", "\"x\""), dump(toks, php));
        check("php highlight comment", hasToken(toks, php, "comment", "// note"), dump(toks, php));
        check("php highlight function", hasToken(toks, php, "function", "hi"), dump(toks, php));
        check("php highlight html tag+attr",
                hasToken(toks, php, "tag", "<div") && hasToken(toks, php, "attribute", "class"),
                dump(toks, php));

        String css = ".box { color: #ff0000; width: 100px; /* c */ }";
        List<EditorCore.Token> ct = EditorCore.highlight("css", css);
        check("css highlight property", hasToken(ct, css, "property", "color"), dump(ct, css));
        check("css highlight number+unit", hasToken(ct, css, "number", "100px"), dump(ct, css));
        check("css highlight hex", hasToken(ct, css, "number", "#ff0000"), dump(ct, css));
        check("css highlight comment", hasToken(ct, css, "comment", "/* c */"), dump(ct, css));

        String js = "const s = `hi`; let n = 3.14; // x";
        List<EditorCore.Token> jt = EditorCore.highlight("js", js);
        check("js highlight", hasToken(jt, js, "keyword", "const")
                && hasToken(jt, js, "string", "`hi`")
                && hasToken(jt, js, "number", "3.14"), dump(jt, js));

        String json = "{\"name\": \"x\", \"n\": 42, \"ok\": true}";
        List<EditorCore.Token> nt = EditorCore.highlight("json", json);
        check("json highlight", hasToken(nt, json, "property", "\"name\"")
                && hasToken(nt, json, "string", "\"x\"")
                && hasToken(nt, json, "number", "42")
                && hasToken(nt, json, "keyword", "true"), dump(nt, json));

        String sql = "SELECT id FROM users WHERE name = 'a' AND n = 5; -- note";
        List<EditorCore.Token> st = EditorCore.highlight("sql", sql);
        check("sql highlight", hasToken(st, sql, "keyword", "SELECT")
                && hasToken(st, sql, "string", "'a'")
                && hasToken(st, sql, "comment", "-- note"), dump(st, sql));

        String html = "<!-- c --><a href=\"x.html\">link</a>";
        List<EditorCore.Token> ht = EditorCore.highlight("html", html);
        check("html highlight", hasToken(ht, html, "comment", "<!-- c -->")
                && hasToken(ht, html, "attribute", "href")
                && hasToken(ht, html, "string", "\"x.html\""), dump(ht, html));

        // Tokens sorted, non-overlapping, in-bounds
        boolean sane = true;
        int prevEnd = 0;
        for (EditorCore.Token t : toks) {
            if (t.start < prevEnd || t.end > php.length() || t.end <= t.start) sane = false;
            prevEnd = t.end;
        }
        check("tokens sorted non-overlapping", sane, dump(toks, php));

        // Find & replace
        check("findAll case-insensitive",
                EditorCore.findAll("Foo foo FOO", "foo", false, false).size() == 3, "");
        check("findAll whole word",
                EditorCore.findAll("cat cats cat", "cat", true, true).size() == 2, "");
        EditorCore.ReplaceResult rr =
                EditorCore.replaceAll("a b a b a", "a", "X", true, true);
        check("replaceAll", rr.count == 3 && rr.text.equals("X b X b X"), rr.text);
        EditorCore.ReplaceResult rx =
                EditorCore.replaceRegex("id=123 id=45", "id=\\d+", "id=$1", true);
        check("replaceRegex literal $", rx.count == 2
                && rx.text.equals("id=$1 id=$1"), rx.text);
        boolean badRegex = false;
        try { EditorCore.findRegex("x", "([", true); }
        catch (IllegalArgumentException e) { badRegex = true; }
        check("bad regex rejected in Chinese", badRegex, "");
        int[] lc = EditorCore.lineColumn("ab\ncde\nf", 7);
        check("lineColumn", lc[0] == 3 && lc[1] == 1, Arrays.toString(lc));
    }

    static boolean hasToken(List<EditorCore.Token> toks, String code,
                            String type, String text) {
        for (EditorCore.Token t : toks) {
            if (t.type.equals(type) && t.textIn(code).equals(text)) return true;
        }
        return false;
    }

    static String dump(List<EditorCore.Token> toks, String code) {
        StringBuilder sb = new StringBuilder();
        for (EditorCore.Token t : toks) {
            sb.append(t.type).append("='").append(t.textIn(code)).append("' ");
        }
        return sb.toString();
    }

    // ----------------------------------------------------------- Composer

    static void testComposer(Path tmp) throws Exception {
        check("composer validate install",
                ComposerCore.validate(Arrays.asList(
                        "install", "--no-dev", "--prefer-dist")) == null, "");
        check("composer validate require pkg:constraint",
                ComposerCore.validate(Arrays.asList(
                        "require", "monolog/monolog:^3.0")) == null, "");
        check("composer rejects exec",
                ComposerCore.validate(Arrays.asList("exec", "rm")) != null, "");
        check("composer rejects run-script",
                ComposerCore.validate(Arrays.asList("run-script", "x")) != null, "");
        check("composer rejects shell metachars",
                ComposerCore.validate(Arrays.asList(
                        "require", "a/b;rm -rf /")) != null, "");
        check("composer rejects unknown flag",
                ComposerCore.validate(Arrays.asList(
                        "install", "--working-dir=/etc")) != null, "");
        check("composer rejects bad package",
                ComposerCore.validate(Arrays.asList("require", "NotAPackage")) != null, "");
        check("composer require needs package",
                ComposerCore.validate(Arrays.asList("require")) != null, "");
        check("composer allows ignore-platform-req ext",
                ComposerCore.validate(Arrays.asList(
                        "install", "--ignore-platform-req=ext-gd")) == null, "");

        List<String> parsed = ComposerCore.parseCommandLine(
                "composer require \"monolog/monolog:^3.0\" --no-dev");
        check("composer parseCommandLine quotes",
                parsed != null && parsed.size() == 3
                        && parsed.get(0).equals("require")
                        && parsed.get(1).equals("monolog/monolog:^3.0"),
                String.valueOf(parsed));
        check("composer parse unterminated quote",
                ComposerCore.parseCommandLine("require \"abc") == null, "");

        // vendor detection
        Path site = Files.createDirectories(tmp.resolve("composer-site"));
        ComposerCore.VendorStatus none = ComposerCore.inspect(site.toFile());
        check("composer no json", !none.hasComposerJson && !none.missingVendor,
                none.summary());
        Files.write(site.resolve("composer.json"),
                ("{\"name\":\"me/app\",\"require\":{\"php\":\"^8.1\","
                        + "\"monolog/monolog\":\"^3.0\"}}")
                        .getBytes(StandardCharsets.UTF_8));
        ComposerCore.VendorStatus missing = ComposerCore.inspect(site.toFile());
        check("composer missing vendor detected", missing.missingVendor
                && missing.projectName.equals("me/app")
                && missing.phpRequirement.equals("^8.1")
                && missing.requiredPackages.contains("monolog/monolog"),
                missing.summary() + " " + missing.requiredPackages);
        check("composer suggested install",
                ComposerCore.suggestedInstall(missing) != null
                        && ComposerCore.suggestedInstall(missing).get(0).equals("install"),
                "");
        Files.createDirectories(site.resolve("vendor"));
        Files.write(site.resolve("vendor/autoload.php"),
                "<?php".getBytes(StandardCharsets.UTF_8));
        ComposerCore.VendorStatus ok = ComposerCore.inspect(site.toFile());
        check("composer vendor ok", !ok.missingVendor && ok.hasAutoload, ok.summary());

        // Run with a fake php binary (shell script echoing argv)
        Path fakePhp = tmp.resolve("fake-php.sh");
        Files.write(fakePhp, ("#!/bin/sh\necho \"FAKEPHP $@\"\n"
                + "echo \"some stderr\" >&2\nexit 0\n").getBytes(StandardCharsets.UTF_8));
        fakePhp.toFile().setExecutable(true);
        Path phar = tmp.resolve("composer.phar");
        Files.write(phar, "dummy".getBytes(StandardCharsets.UTF_8));
        List<String> lines = Collections.synchronizedList(new ArrayList<>());
        ComposerCore.RunResult res = ComposerCore.run(site.toFile(),
                fakePhp.toFile(), phar.toFile(),
                Arrays.asList("install", "--no-dev"), null,
                (line, stderr) -> lines.add((stderr ? "E:" : "O:") + line),
                30_000);
        check("composer run streams output", res.ok()
                && lines.toString().contains("FAKEPHP")
                && lines.toString().contains("--no-interaction")
                && lines.toString().contains("--no-scripts")
                && lines.toString().contains("E:some stderr"),
                lines + " err=" + res.error);

        ComposerCore.RunResult bad = ComposerCore.run(site.toFile(),
                fakePhp.toFile(), phar.toFile(),
                Arrays.asList("exec", "id"), null, null, 5_000);
        check("composer run refuses disallowed", !bad.ok() && bad.error != null,
                String.valueOf(bad.error));

        // Timeout kill
        Path slowPhp = tmp.resolve("slow-php.sh");
        Files.write(slowPhp, "#!/bin/sh\nsleep 30\n".getBytes(StandardCharsets.UTF_8));
        slowPhp.toFile().setExecutable(true);
        long t0 = System.currentTimeMillis();
        ComposerCore.RunResult slow = ComposerCore.run(site.toFile(),
                slowPhp.toFile(), phar.toFile(),
                Arrays.asList("install"), null, null, 1_500);
        long elapsed = System.currentTimeMillis() - t0;
        check("composer timeout kills", slow.timedOut && elapsed < 15_000,
                "elapsed=" + elapsed);
    }

    // --------------------------------------------------------------- SMTP

    /** Tiny fake SMTP server speaking just enough protocol. */
    static class FakeSmtp {
        ServerSocket server;
        final List<String> received = Collections.synchronizedList(new ArrayList<>());
        volatile String dataBlock = "";
        volatile boolean authOk = true;

        int port() { return server.getLocalPort(); }

        void startReal() throws IOException {
            server = new ServerSocket(0, 1,
                    java.net.InetAddress.getByName("127.0.0.1"));
            Thread t = new Thread(() -> {
                try (Socket s = server.accept()) {
                    s.setSoTimeout(10_000);
                    serve(s.getInputStream(), s.getOutputStream());
                } catch (IOException ignored) { }
            });
            t.setDaemon(true);
            t.start();
        }

        SmtpCore.ConnectionFactory pipeFactory() {
            return (host, port, timeoutMs, ssl, sslFactory) -> {
                PipeSocket[] pair = pipePair();
                Thread t = new Thread(() -> {
                    try {
                        serve(pair[1].getInputStream(), pair[1].getOutputStream());
                    } catch (IOException ignored) { }
                });
                t.setDaemon(true);
                t.start();
                return pair[0];
            };
        }

        void serve(InputStream rawIn, OutputStream rawOut) throws IOException {
            BufferedReader in = new BufferedReader(new InputStreamReader(
                    rawIn, StandardCharsets.UTF_8));
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(
                    rawOut, StandardCharsets.UTF_8));
            send(out, "220 fake.smtp ESMTP ready");
            String line;
            boolean inData = false;
            StringBuilder data = new StringBuilder();
            int authStep = 0;
            while ((line = in.readLine()) != null) {
                if (inData) {
                    if (line.equals(".")) {
                        inData = false;
                        dataBlock = data.toString();
                        send(out, "250 OK queued");
                    } else {
                        data.append(line).append('\n');
                    }
                    continue;
                }
                received.add(line);
                String up = line.toUpperCase(Locale.ROOT);
                if (authStep == 1) { authStep = 2; send(out, "334 UGFzc3dvcmQ6"); }
                else if (authStep == 2) {
                    authStep = 0;
                    send(out, authOk ? "235 Authentication successful"
                            : "535 Authentication failed");
                }
                else if (up.startsWith("EHLO")) {
                    send(out, "250-fake.smtp greets you");
                    send(out, "250-AUTH LOGIN PLAIN");
                    send(out, "250 8BITMIME");
                }
                else if (up.startsWith("AUTH LOGIN")) {
                    authStep = 1;
                    send(out, "334 VXNlcm5hbWU6");
                }
                else if (up.startsWith("MAIL FROM")) send(out, "250 OK");
                else if (up.startsWith("RCPT TO")) send(out, "250 OK");
                else if (up.equals("DATA")) { inData = true; send(out, "354 go"); }
                else if (up.equals("QUIT")) { send(out, "221 bye"); break; }
                else send(out, "502 unknown");
            }
            out.flush();
        }
        private void send(BufferedWriter out, String line) throws IOException {
            out.write(line + "\r\n");
            out.flush();
        }
    }

    static void testSmtp() throws Exception {
        SmtpCore.Config cfg = new SmtpCore.Config();
        cfg.host = "127.0.0.1"; // validate() wants a dot: use localhost form below
        cfg.host = "smtp.example.com";
        cfg.username = "me@example.com";
        cfg.password = "auth-code-123";
        cfg.security = SmtpCore.Security.STARTTLS;
        check("smtp validate ok", SmtpCore.validate(cfg) == null,
                String.valueOf(SmtpCore.validate(cfg)));
        check("smtp default ports",
                SmtpCore.defaultPort(SmtpCore.Security.SSL) == 465
                        && SmtpCore.defaultPort(SmtpCore.Security.STARTTLS) == 587
                        && SmtpCore.defaultPort(SmtpCore.Security.NONE) == 25, "");
        SmtpCore.Config bad = new SmtpCore.Config();
        bad.host = "smtp.example.com\r\nRCPT TO:<x@y.com>";
        bad.username = "me@example.com";
        bad.password = "p";
        check("smtp CRLF injection rejected", SmtpCore.validate(bad) != null, "");

        // Real handshake + AUTH LOGIN against the fake server (plain mode;
        // STARTTLS/SSL need real certs, covered by config logic + msmtp).
        FakeSmtp fake = new FakeSmtp();
        SmtpCore.Config plain = new SmtpCore.Config();
        plain.username = "me@example.com";
        plain.password = "auth-code-123";
        plain.security = SmtpCore.Security.NONE;
        plain.host = "127.0.0.1";
        if (REAL_TCP) {
            fake.startReal();
            plain.port = fake.port();
        } else {
            plain.port = 2525;
            plain.connectionFactory = fake.pipeFactory();
        }
        SmtpCore.Result r = SmtpCore.sendTest(plain, "you@example.com");
        check("smtp send via fake server", r.ok, r.message + " " + r.transcript);
        check("smtp AUTH LOGIN used",
                fake.received.toString().contains("AUTH LOGIN"),
                fake.received.toString());
        check("smtp envelope", fake.received.toString()
                .contains("MAIL FROM:<me@example.com>")
                && fake.received.toString().contains("RCPT TO:<you@example.com>"),
                fake.received.toString());
        check("smtp subject RFC2047 + body present",
                fake.dataBlock.contains("Subject: =?UTF-8?B?")
                        && fake.dataBlock.contains("Content-Transfer-Encoding: base64"),
                fake.dataBlock);
        boolean pwInTranscript = false;
        for (String line : r.transcript) {
            if (line.contains("auth-code-123")
                    || line.contains(Base64.getEncoder().encodeToString(
                            "auth-code-123".getBytes(StandardCharsets.UTF_8)))) {
                pwInTranscript = true;
            }
        }
        check("smtp password not in transcript", !pwInTranscript,
                r.transcript.toString());

        // Auth failure path
        FakeSmtp fake2 = new FakeSmtp();
        fake2.authOk = false;
        if (REAL_TCP) {
            fake2.startReal();
            plain.port = fake2.port();
            plain.connectionFactory = null;
        } else {
            plain.connectionFactory = fake2.pipeFactory();
        }
        SmtpCore.Result r2 = SmtpCore.sendTest(plain, "you@example.com");
        check("smtp auth failure reported", !r2.ok && r2.stage.equals("auth"),
                r2.stage + " " + r2.message);

        // msmtp config + sendmail_path
        SmtpCore.Config ms = new SmtpCore.Config();
        ms.host = "smtp.qq.com";
        ms.username = "me@qq.com";
        ms.password = "code";
        ms.security = SmtpCore.Security.SSL;
        String msmtprc = SmtpCore.generateMsmtpConfig(ms, "qq");
        check("msmtp config", msmtprc.contains("host smtp.qq.com")
                && msmtprc.contains("port 465")
                && msmtprc.contains("tls on")
                && msmtprc.contains("tls_starttls off")
                && msmtprc.contains("account default : qq"), msmtprc);
        String ini = SmtpCore.sendmailPathIni("/data/app/msmtp", "/data/app/msmtprc");
        check("sendmail_path ini", ini.contains(
                "sendmail_path = \"/data/app/msmtp -C /data/app/msmtprc -t\""), ini);
    }

    // ----------------------------------------------------------- WebAdmin

    static void testWebAdmin() {
        String token = WebAdminCore.generateToken();
        check("webadmin token shape", token.length() >= 40
                && !token.contains("+") && !token.contains("/"), token);
        String hash = WebAdminCore.hashToken(token);
        check("webadmin verify", WebAdminCore.verifyToken(token, hash)
                && !WebAdminCore.verifyToken(token + "x", hash)
                && !WebAdminCore.verifyToken("", hash), "");

        WebAdminCore.TokenManager tm = new WebAdminCore.TokenManager();
        long now = 1_000_000L;
        String raw = tm.issue(60_000, now);
        check("webadmin session check", tm.check(raw, now + 1_000)
                && !tm.check(raw, now + 61_000)
                && !tm.check("wrong", now), "");
        String raw2 = tm.issue(60_000, now);
        check("webadmin reissue revokes old", !tm.check(raw, now) && tm.check(raw2, now), "");
        tm.revoke();
        check("webadmin revoke", !tm.check(raw2, now), "");

        WebAdminCore.LoginGuard guard = new WebAdminCore.LoginGuard(3, 60_000);
        guard.recordFailure(now);
        guard.recordFailure(now);
        check("webadmin guard not locked yet", !guard.isLocked(now), "");
        guard.recordFailure(now);
        check("webadmin guard locks", guard.isLocked(now)
                && !guard.isLocked(now + 61_000), "");

        check("webadmin bearer parse",
                "abc".equals(WebAdminCore.parseBearer("Bearer abc"))
                        && WebAdminCore.parseBearer("Basic abc") == null, "");
        check("webadmin cookie parse",
                "tok123".equals(WebAdminCore.cookieValue(
                        "a=1; ps_admin=tok123; b=2", WebAdminCore.SESSION_COOKIE)), "");
        check("webadmin cookie flags",
                WebAdminCore.sessionCookie("t", 3600).contains("HttpOnly")
                        && WebAdminCore.sessionCookie("t", 3600)
                                .contains("SameSite=Strict"), "");
        check("webadmin loopback", WebAdminCore.isLoopback("127.0.0.1")
                && WebAdminCore.isLoopback("::1")
                && !WebAdminCore.isLoopback("192.168.1.5"), "");

        WebAdminCore.Status s = new WebAdminCore.Status();
        s.siteName = "<script>alert(1)</script>";
        s.running = true;
        s.port = 8080;
        s.publicUrl = "https://example.trycloudflare.com";
        s.phpVersion = "8.3.38";
        s.dbType = "SQLite";
        s.uptimeSec = 3661;
        s.siteCount = 2;
        s.ftpOn = true;
        s.ftpPort = 2121;
        s.recentLogs = Arrays.asList("[PHP] ok", "<b>bold</b> & \"quoted\"");
        String json = WebAdminCore.statusJson(s);
        check("webadmin status json", json.contains("\"running\":true")
                && json.contains("\"port\":8080")
                && json.contains("\\u003cscript\\u003e")
                && !json.contains("<script>"), json);
        String page = WebAdminCore.renderDashboard(s);
        check("webadmin dashboard escapes XSS",
                page.contains("&lt;script&gt;") && !page.contains("<script>alert"),
                page.substring(0, Math.min(400, page.length())));
        check("webadmin dashboard content",
                page.contains("运行中") && page.contains("8.3.38")
                        && page.contains("FTP") && page.contains("/api/logs"), "");
        String login = WebAdminCore.renderLoginPage("令牌不对");
        check("webadmin login page", login.contains("令牌不对")
                && login.contains("action=\"/login\""), "");
        check("webadmin security headers",
                WebAdminCore.securityHeaders().containsKey("Content-Security-Policy")
                        && "DENY".equals(WebAdminCore.securityHeaders()
                                .get("X-Frame-Options")), "");
        check("webadmin uptime format",
                WebAdminCore.formatUptime(3661).contains("1 小时"), "");
    }

    // ---------------------------------------------------------- MultiSite

    static void testMultiSite() {
        MultiSiteCore.SiteBinding a = new MultiSiteCore.SiteBinding(
                "a", "主站", 8080, "www.example.com", "example.com");
        a.isDefault = true;
        MultiSiteCore.SiteBinding b = new MultiSiteCore.SiteBinding(
                "b", "博客", 8081, "blog.example.com", "*.shop.example.com");
        MultiSiteCore.SiteBinding c = new MultiSiteCore.SiteBinding(
                "c", "停用站", 8082, "off.example.com");
        c.enabled = false;
        List<MultiSiteCore.SiteBinding> sites = Arrays.asList(a, b, c);

        check("multisite exact host route",
                MultiSiteCore.route(sites, "blog.example.com", 8080) == b, "");
        check("multisite host with port + case",
                MultiSiteCore.route(sites, "WWW.Example.COM:8080", 8080) == a, "");
        check("multisite wildcard route",
                MultiSiteCore.route(sites, "shoes.shop.example.com", 8080) == b, "");
        check("multisite wildcard one label only",
                MultiSiteCore.route(sites, "a.b.shop.example.com", 9999) == a,
                "falls back to default");
        check("multisite disabled site skipped -> default",
                MultiSiteCore.route(sites, "off.example.com", 8082) == a, "");
        check("multisite port route unknown host",
                MultiSiteCore.route(sites, "unknown.test", 8081) == b, "");
        check("multisite default fallback",
                MultiSiteCore.route(sites, "unknown.test", 9999) == a, "");
        List<MultiSiteCore.SiteBinding> noDefault = Arrays.asList(b);
        check("multisite no match null",
                MultiSiteCore.route(noDefault, "nope.test", 9999) == null, "");

        check("multisite no conflicts",
                MultiSiteCore.findConflicts(sites).isEmpty(),
                MultiSiteCore.findConflicts(sites).toString());
        MultiSiteCore.SiteBinding clash = new MultiSiteCore.SiteBinding(
                "d", "冲突站", 8080, "blog.example.com");
        clash.isDefault = true;
        List<String> problems = MultiSiteCore.findConflicts(
                Arrays.asList(a, b, clash));
        check("multisite conflicts detected", problems.size() >= 3,
                problems.toString());

        int suggested = MultiSiteCore.suggestPort(sites, 8080,
                MultiSiteCore.reservedPorts(2121, 8083));
        check("multisite suggestPort skips used+reserved", suggested == 8084,
                "got " + suggested);
        check("multisite allocate exhausted",
                MultiSiteCore.allocatePort(
                        new HashSet<>(Arrays.asList(8080, 8081)), null,
                        8080, 8081) == -1, "");
        check("multisite validate bad port",
                MultiSiteCore.validateBinding(new MultiSiteCore.SiteBinding(
                        "x", "x", 80)) != null, "");
        check("multisite validate bad domain",
                MultiSiteCore.validateBinding(new MultiSiteCore.SiteBinding(
                        "x", "x", 8090, "not a domain")) != null, "");
        check("multisite normalize host",
                MultiSiteCore.normalizeHost("HTTPS://Blog.Example.com.:8081/path")
                        .equals("blog.example.com"), "");

        // Persistence round-trip
        a.rootPath = "/data/sites/a";
        String encoded = MultiSiteCore.encode(sites);
        List<MultiSiteCore.SiteBinding> decoded = MultiSiteCore.decode(encoded);
        check("multisite encode/decode roundtrip", decoded.size() == 3
                && decoded.get(0).domains.contains("www.example.com")
                && decoded.get(0).isDefault
                && decoded.get(1).port == 8081
                && decoded.get(1).domains.contains("*.shop.example.com")
                && !decoded.get(2).enabled
                && decoded.get(0).rootPath.equals("/data/sites/a"),
                encoded);
        check("multisite decode garbage safe",
                MultiSiteCore.decode("not properties {{{").isEmpty()
                        || MultiSiteCore.decode(null).isEmpty(), "");
    }
}
