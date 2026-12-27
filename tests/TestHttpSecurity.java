import com.phoneserver.app.core.HttpServerCore;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;

public final class TestHttpSecurity {
    static String send(HttpServerCore s, String req, String ip) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        s.handleConnection(new ByteArrayInputStream(req.getBytes(StandardCharsets.UTF_8)), out, ip);
        return out.toString("UTF-8");
    }
    static String get(String pass) {
        return "GET / HTTP/1.1\r\nHost: x\r\nAuthorization: Basic "
                + Base64.getEncoder().encodeToString(("u:" + pass).getBytes()) + "\r\n\r\n";
    }
    static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        System.out.println("PASS " + name);
    }
    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("site").toFile();
        Files.write(new File(root, "index.html").toPath(), "hello".getBytes());
        HttpServerCore.Config c = new HttpServerCore.Config();
        c.rootDir = root; c.password = "right";
        HttpServerCore s = new HttpServerCore(c, line -> { });
        check(send(s, get("right"), "10.0.0.2").startsWith("HTTP/1.1 200"), "correct password");
        for (int i = 0; i < 20; i++) send(s, get("bad" + i), "10.0.0.3");
        check(send(s, get("right"), "10.0.0.3").startsWith("HTTP/1.1 429"), "locked even if guess is right");
        check(send(s, get("right"), "10.0.0.2").startsWith("HTTP/1.1 200"), "other visitor unaffected");
        c.password = null;
        String hidden = "GET /smuggled HTTP/1.1\r\nHost: x\r\n\r\n";
        String r = send(s, "GET / HTTP/1.1\r\nHost: x\r\nContent-Length: " + hidden.length()
                + "\r\n\r\n" + hidden, "10.0.0.4");
        check(r.indexOf("HTTP/1.1") == r.lastIndexOf("HTTP/1.1"), "body not parsed as request");
    }
}
