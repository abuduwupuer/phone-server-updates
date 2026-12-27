package com.phoneserver.app.core;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Pattern;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * SMTP client core (pure Java, desktop-testable): plain / STARTTLS / SSL,
 * AUTH LOGIN (PLAIN fallback), test-send, plus msmtp config generation so
 * PHP's mail() can work through sendmail_path on the phone.
 *
 * Safety: header values are rejected if they contain CR/LF (header
 * injection), the password and AUTH payloads never reach the log or the
 * returned transcript, and every socket operation has a timeout.
 */
public final class SmtpCore {

    private SmtpCore() { }

    public interface Logger {
        void log(String line);
    }

    public enum Security { NONE, STARTTLS, SSL }

    public static final class Config {
        public String host = "";
        public int port = 0; // 0 = default for the security mode
        public Security security = Security.STARTTLS;
        public String username = "";
        public String password = "";
        /** Envelope/header From. Defaults to username when empty. */
        public String from = "";
        public String heloName = "phoneserver.local";
        public int timeoutMs = 15_000;
        public Logger logger = null;
        /** Optional custom TLS factory (tests / pinned CA). Null = platform. */
        public SSLSocketFactory sslSocketFactory = null;
        /** Optional transport override (desktop tests / sandboxes that
            intercept TCP). Null = real sockets, which is what the app uses. */
        public ConnectionFactory connectionFactory = null;

        public int effectivePort() {
            return port > 0 ? port : defaultPort(security);
        }

        public String effectiveFrom() {
            return from != null && !from.trim().isEmpty() ? from.trim()
                    : (username == null ? "" : username.trim());
        }
    }

    /** Creates the connected socket for one SMTP session. */
    public interface ConnectionFactory {
        Socket connect(String host, int port, int timeoutMs, boolean ssl,
                       SSLSocketFactory sslFactory) throws IOException;
    }

    public static int defaultPort(Security security) {
        if (security == Security.SSL) return 465;
        if (security == Security.STARTTLS) return 587;
        return 25;
    }

    private static final Pattern EMAIL = Pattern.compile(
            "^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    private static final Pattern HOST = Pattern.compile(
            "^[A-Za-z0-9.-]+$");

    public static boolean isValidEmail(String email) {
        return email != null && EMAIL.matcher(email.trim()).matches();
    }

    private static boolean hasCrlf(String s) {
        return s != null && (s.indexOf('\r') >= 0 || s.indexOf('\n') >= 0
                || s.indexOf('\0') >= 0);
    }

    /** Plain-Chinese config error, or null when usable. */
    public static String validate(Config cfg) {
        if (cfg == null) return "还没填邮件服务器设置。";
        String host = cfg.host == null ? "" : cfg.host.trim();
        if (host.isEmpty()) return "填邮件服务器地址，比如 smtp.qq.com。";
        if (hasCrlf(host) || !HOST.matcher(host).matches() || !host.contains(".")) {
            return "邮件服务器地址格式不对，比如 smtp.qq.com、smtp.163.com。";
        }
        if (cfg.port < 0 || cfg.port > 65535) return "端口不合法。";
        if (hasCrlf(cfg.username) || hasCrlf(cfg.password)) {
            return "账号或密码里有换行，检查是不是复制多了。";
        }
        if (cfg.username == null || cfg.username.trim().isEmpty()) {
            return "填发信邮箱账号。";
        }
        if (cfg.password == null || cfg.password.isEmpty()) {
            return "填邮箱授权码/密码。注意很多邮箱要用「授权码」不是登录密码。";
        }
        String from = cfg.effectiveFrom();
        if (!isValidEmail(from)) return "发件人邮箱格式不对：" + from;
        if (hasCrlf(cfg.heloName)) return "HELO 名称不合法。";
        return null;
    }

    public static final class Result {
        public final boolean ok;
        /** Stage that failed (connect/ehlo/starttls/auth/mail/rcpt/data), "" on success. */
        public final String stage;
        public final int code;
        public final String message; // Chinese, user-facing
        /** Sanitized protocol transcript (no credentials) for diagnostics. */
        public final List<String> transcript;

        Result(boolean ok, String stage, int code, String message,
               List<String> transcript) {
            this.ok = ok;
            this.stage = stage;
            this.code = code;
            this.message = message;
            this.transcript = transcript;
        }
    }

    /** Send a test mail to {@code to} (usually the user's own inbox). */
    public static Result sendTest(Config cfg, String to) {
        return send(cfg, to, "手机服务器测试邮件",
                "这是一封来自手机服务器 APP 的测试邮件。\n"
                        + "收到它说明 SMTP 设置正确，网站程序发信（注册验证、找回密码等）"
                        + "可以正常工作。\n");
    }

    public static Result send(Config cfg, String to, String subject, String body) {
        List<String> transcript = new ArrayList<>();
        String invalid = validate(cfg);
        if (invalid != null) return new Result(false, "config", 0, invalid, transcript);
        if (!isValidEmail(to == null ? "" : to.trim())) {
            return new Result(false, "config", 0, "收件人邮箱格式不对。", transcript);
        }
        if (hasCrlf(subject)) {
            return new Result(false, "config", 0, "邮件标题不合法。", transcript);
        }
        Session s = new Session(cfg, transcript);
        try {
            return s.run(to.trim(), subject == null ? "" : subject,
                    body == null ? "" : body);
        } catch (SmtpFailure f) {
            log(cfg, "发送失败（" + f.stage + "）：" + f.getMessage());
            return new Result(false, f.stage, f.code, f.getMessage(), transcript);
        } catch (IOException e) {
            String msg = friendlyIoError(cfg, e);
            log(cfg, "发送失败：" + msg);
            return new Result(false, "connect", 0, msg, transcript);
        } finally {
            s.closeQuietly();
        }
    }

    private static String friendlyIoError(Config cfg, IOException e) {
        String m = String.valueOf(e.getMessage());
        if (e instanceof java.net.UnknownHostException) {
            return "找不到邮件服务器 " + cfg.host + "，检查地址拼写和网络。";
        }
        if (e instanceof java.net.ConnectException) {
            return "连不上 " + cfg.host + ":" + cfg.effectivePort()
                    + "。检查端口和加密方式（SSL 一般 465，STARTTLS 一般 587），"
                    + "也可能是网络/运营商封了这个端口。";
        }
        if (e instanceof java.net.SocketTimeoutException) {
            return "连接邮件服务器超时。检查网络，或换端口（465/587）再试。";
        }
        if (e instanceof javax.net.ssl.SSLException) {
            return "TLS 加密握手失败：" + m
                    + "。确认加密方式和端口配对（465=SSL，587=STARTTLS）。";
        }
        return "发送失败：" + m;
    }

    private static void log(Config cfg, String line) {
        if (cfg != null && cfg.logger != null) {
            try { cfg.logger.log("[SMTP] " + line); } catch (Exception ignored) { }
        }
    }

    private static final class SmtpFailure extends Exception {
        final String stage;
        final int code;
        SmtpFailure(String stage, int code, String message) {
            super(message);
            this.stage = stage;
            this.code = code;
        }
    }

    private static final class Reply {
        final int code;
        final List<String> lines;
        Reply(int code, List<String> lines) { this.code = code; this.lines = lines; }
        String text() { return String.join(" ", lines); }
    }

    private static final class Session {
        private final Config cfg;
        private final List<String> transcript;
        private Socket socket;
        private BufferedReader in;
        private BufferedWriter out;
        private final Set<String> extensions = new HashSet<>();

        Session(Config cfg, List<String> transcript) {
            this.cfg = cfg;
            this.transcript = transcript;
        }

        void closeQuietly() {
            if (socket != null) {
                try { socket.close(); } catch (IOException ignored) { }
                socket = null;
            }
        }

        Result run(String to, String subject, String body)
                throws IOException, SmtpFailure {
            int timeout = Math.max(3_000, cfg.timeoutMs);
            String host = cfg.host.trim();
            int port = cfg.effectivePort();
            if (cfg.connectionFactory != null) {
                socket = cfg.connectionFactory.connect(host, port, timeout,
                        cfg.security == Security.SSL, cfg.sslSocketFactory);
            } else if (cfg.security == Security.SSL) {
                SSLSocketFactory factory = cfg.sslSocketFactory != null
                        ? cfg.sslSocketFactory
                        : (SSLSocketFactory) SSLSocketFactory.getDefault();
                SSLSocket ssl = (SSLSocket) factory.createSocket();
                ssl.connect(new InetSocketAddress(host, port), timeout);
                ssl.setSoTimeout(timeout);
                ssl.startHandshake();
                socket = ssl;
            } else {
                Socket plain = new Socket();
                plain.connect(new InetSocketAddress(host, port), timeout);
                plain.setSoTimeout(timeout);
                socket = plain;
            }
            attachStreams();
            Reply greeting = readReply();
            expect(greeting, 220, "connect", "服务器没有正常响应");
            ehlo();
            if (cfg.security == Security.STARTTLS) {
                if (!extensions.contains("STARTTLS")) {
                    throw new SmtpFailure("starttls", 0,
                            "服务器不支持 STARTTLS。把加密方式改成 SSL（465 端口）试试。");
                }
                Reply r = command("STARTTLS", false);
                expect(r, 220, "starttls", "STARTTLS 被服务器拒绝");
                SSLSocketFactory factory = cfg.sslSocketFactory != null
                        ? cfg.sslSocketFactory
                        : (SSLSocketFactory) SSLSocketFactory.getDefault();
                if (cfg.connectionFactory != null
                        && !(socket instanceof SSLSocket)) {
                    throw new SmtpFailure("starttls", 0,
                            "当前传输不支持 STARTTLS 升级。");
                }
                SSLSocket ssl = (SSLSocket) factory.createSocket(
                        socket, host, port, true);
                ssl.setSoTimeout(timeout);
                ssl.startHandshake();
                socket = ssl;
                attachStreams();
                ehlo(); // extensions change after TLS; must re-EHLO
            }
            authenticate();
            String from = cfg.effectiveFrom();
            Reply r = command("MAIL FROM:<" + from + ">", false);
            expect(r, 250, "mail", "发件人被拒绝（" + r.text() + "）");
            r = command("RCPT TO:<" + to + ">", false);
            if (r.code != 250 && r.code != 251) {
                throw new SmtpFailure("rcpt", r.code,
                        "收件人被拒绝：" + r.text());
            }
            r = command("DATA", false);
            expect(r, 354, "data", "服务器不接受邮件内容");
            writeMessage(from, to, subject, body);
            r = readReply();
            expect(r, 250, "data", "邮件被服务器拒收：" + r.text());
            try { command("QUIT", false); } catch (Exception ignored) { }
            log(cfg, "已发送到 " + to);
            return new Result(true, "", 250,
                    "发送成功，去 " + to + " 收件箱（和垃圾箱）看看。", transcript);
        }

        private void attachStreams() throws IOException {
            in = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.UTF_8));
            out = new BufferedWriter(new OutputStreamWriter(
                    socket.getOutputStream(), StandardCharsets.UTF_8));
        }

        private void ehlo() throws IOException, SmtpFailure {
            String helo = cfg.heloName == null || cfg.heloName.trim().isEmpty()
                    ? "phoneserver.local" : cfg.heloName.trim();
            Reply r = command("EHLO " + helo, false);
            if (r.code != 250) {
                r = command("HELO " + helo, false);
                expect(r, 250, "ehlo", "服务器拒绝了 EHLO/HELO");
                extensions.clear();
                return;
            }
            extensions.clear();
            for (String line : r.lines) {
                String up = line.toUpperCase(Locale.ROOT);
                if (up.contains("STARTTLS")) extensions.add("STARTTLS");
                if (up.contains("AUTH")) {
                    if (up.contains("LOGIN")) extensions.add("AUTH LOGIN");
                    if (up.contains("PLAIN")) extensions.add("AUTH PLAIN");
                }
            }
        }

        private void authenticate() throws IOException, SmtpFailure {
            String user = cfg.username.trim();
            String pass = cfg.password;
            if (extensions.contains("AUTH LOGIN") || extensions.isEmpty()) {
                Reply r = command("AUTH LOGIN", false);
                if (r.code == 334) {
                    r = command(b64(user), true);
                    if (r.code == 334) r = command(b64(pass), true);
                    if (r.code != 235) {
                        throw new SmtpFailure("auth", r.code,
                                "登录失败。确认账号和授权码（很多邮箱要用授权码，"
                                        + "不是登录密码）。服务器说：" + r.text());
                    }
                    return;
                }
                if (r.code == 235) return;
                // Fall through to PLAIN when LOGIN is refused outright.
                if (!extensions.contains("AUTH PLAIN")) {
                    throw new SmtpFailure("auth", r.code,
                            "服务器拒绝 AUTH LOGIN：" + r.text());
                }
            }
            if (extensions.contains("AUTH PLAIN")) {
                String payload = b64("\0" + user + "\0" + pass);
                Reply r = command("AUTH PLAIN " + payload, true);
                if (r.code != 235) {
                    throw new SmtpFailure("auth", r.code,
                            "登录失败。确认账号和授权码。服务器说：" + r.text());
                }
                return;
            }
            throw new SmtpFailure("auth", 0,
                    "服务器没有提供可用的登录方式（AUTH LOGIN/PLAIN）。");
        }

        private void writeMessage(String from, String to,
                                  String subject, String body) throws IOException {
            StringBuilder sb = new StringBuilder();
            sb.append("From: <").append(from).append(">\r\n");
            sb.append("To: <").append(to).append(">\r\n");
            sb.append("Subject: ").append(encodeHeader(subject)).append("\r\n");
            SimpleDateFormat fmt =
                    new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US);
            fmt.setTimeZone(TimeZone.getDefault());
            sb.append("Date: ").append(fmt.format(new Date())).append("\r\n");
            sb.append("MIME-Version: 1.0\r\n");
            sb.append("Content-Type: text/plain; charset=UTF-8\r\n");
            sb.append("Content-Transfer-Encoding: base64\r\n");
            sb.append("\r\n");
            String encoded = Base64.getMimeEncoder(76, "\r\n".getBytes(StandardCharsets.UTF_8))
                    .encodeToString(body.getBytes(StandardCharsets.UTF_8));
            sb.append(encoded).append("\r\n");
            // Dot-stuffing: a lone "." line would end DATA early. Base64
            // output cannot contain '.', but headers already written are
            // safe too; keep the guard for future plain bodies.
            String msg = sb.toString().replace("\r\n.", "\r\n..");
            out.write(msg);
            out.write(".\r\n");
            out.flush();
            transcript.add("C: [邮件内容 " + body.length() + " 字]");
        }

        /** RFC 2047 encoded-word for non-ASCII subjects. */
        private String encodeHeader(String value) {
            boolean ascii = true;
            for (int i = 0; i < value.length(); i++) {
                if (value.charAt(i) > 0x7E) { ascii = false; break; }
            }
            if (ascii) return value;
            return "=?UTF-8?B?"
                    + Base64.getEncoder().encodeToString(
                            value.getBytes(StandardCharsets.UTF_8))
                    + "?=";
        }

        private String b64(String s) {
            return Base64.getEncoder()
                    .encodeToString(s.getBytes(StandardCharsets.UTF_8));
        }

        private Reply command(String cmd, boolean secret) throws IOException {
            transcript.add("C: " + (secret ? "[已隐藏]" : cmd));
            out.write(cmd);
            out.write("\r\n");
            out.flush();
            return readReply();
        }

        private Reply readReply() throws IOException {
            List<String> lines = new ArrayList<>();
            int code = -1;
            String line;
            while ((line = in.readLine()) != null) {
                transcript.add("S: " + line);
                if (line.length() >= 3 && Character.isDigit(line.charAt(0))) {
                    try {
                        code = Integer.parseInt(line.substring(0, 3));
                    } catch (NumberFormatException ignored) { }
                    lines.add(line.length() > 4 ? line.substring(4) : "");
                    if (line.length() < 4 || line.charAt(3) == ' ') break;
                    // "250-..." continues
                } else {
                    lines.add(line);
                    break;
                }
            }
            if (code < 0) throw new IOException("服务器断开了连接");
            return new Reply(code, lines);
        }

        private void expect(Reply r, int wanted, String stage, String what)
                throws SmtpFailure {
            if (r.code != wanted) {
                throw new SmtpFailure(stage, r.code, what + "（" + r.code + "）");
            }
        }
    }

    // ------------------------------------------------------------------
    // msmtp / PHP mail() integration
    // ------------------------------------------------------------------

    /**
     * Generate an msmtprc for this account. The file contains the password
     * in plain text (msmtp's design): the app must store it in private
     * storage with mode 0600 and never serve it over HTTP/FTP.
     */
    public static String generateMsmtpConfig(Config cfg, String accountName) {
        String invalid = validate(cfg);
        if (invalid != null) throw new IllegalArgumentException(invalid);
        String account = accountName == null || accountName.trim().isEmpty()
                ? "default" : accountName.trim().replaceAll("[^A-Za-z0-9_-]", "-");
        StringBuilder sb = new StringBuilder();
        sb.append("# 由手机服务器 APP 生成，含邮箱授权码，请勿外发。\n");
        sb.append("defaults\n");
        sb.append("auth on\n");
        sb.append(cfg.security == Security.NONE ? "tls off\n" : "tls on\n");
        if (cfg.security == Security.STARTTLS) sb.append("tls_starttls on\n");
        if (cfg.security == Security.SSL) sb.append("tls_starttls off\n");
        sb.append("tls_trust_file /etc/ssl/certs/ca-certificates.crt\n");
        sb.append("logfile -\n\n");
        sb.append("account ").append(account).append('\n');
        sb.append("host ").append(cfg.host.trim()).append('\n');
        sb.append("port ").append(cfg.effectivePort()).append('\n');
        sb.append("from ").append(cfg.effectiveFrom()).append('\n');
        sb.append("user ").append(cfg.username.trim()).append('\n');
        sb.append("password ").append(cfg.password).append('\n');
        sb.append("\naccount default : ").append(account).append('\n');
        return sb.toString();
    }

    /** php.ini snippet that routes PHP mail() through msmtp. */
    public static String sendmailPathIni(String msmtpBinaryPath, String msmtpConfigPath) {
        return "; 手机服务器 APP：让 PHP mail() 通过 msmtp 发信\n"
                + "sendmail_path = \"" + msmtpBinaryPath
                + " -C " + msmtpConfigPath + " -t\"\n";
    }

    public static final String SENDMAIL_EXPLANATION =
            "PHP 的 mail() 本身不会连 SMTP 服务器，它把邮件交给本机的 sendmail 程序。"
            + "手机上没有 sendmail，所以 APP 用 msmtp 代替：把上面的 sendmail_path "
            + "写进 php.ini，mail() 就会通过你填的 SMTP 账号发信。"
            + "注意 msmtp 配置文件里有邮箱授权码，只能放在 APP 私有目录（权限 0600），"
            + "不能放在网站目录里，否则会被下载走。"
            + "如果网站程序自带 SMTP 设置（如 WordPress 的邮件插件），"
            + "直接在程序里填同样的 SMTP 账号即可，不需要 msmtp。";
}
