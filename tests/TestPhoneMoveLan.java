import com.phoneserver.app.core.PhoneMoveLanCore;
import com.phoneserver.app.core.QrCore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;

/** v4.2.6 扫码搬家 LAN direct transfer tests. */
public class TestPhoneMoveLan {
    static int passed, failed;

    static void check(String name, boolean ok) {
        if (ok) { passed++; }
        else { failed++; System.out.println("FAIL: " + name); }
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("move-lan").toFile();
        // payload roundtrip + rejects foreign QR text
        String pw = PhoneMoveLanCore.newPassword(null);
        check("password length", pw.length() == 36);
        String text = PhoneMoveLanCore.payloadText(
                "192.168.1.8", 45678, "0123456789abcdef0123456789abcdef", pw);
        PhoneMoveLanCore.Payload p =
                PhoneMoveLanCore.parsePayload(text);
        check("payload parse", p != null && p.port == 45678
                && "192.168.1.8".equals(p.host)
                && pw.equals(p.password));
        check("foreign qr rejected",
                PhoneMoveLanCore.parsePayload("https://example.com")
                        == null);
        check("short token rejected", PhoneMoveLanCore.parsePayload(
                "PSMOVE1|1.2.3.4|80|abc|" + pw) == null);
        check("qr encodes payload",
                QrCore.encode(text, 200).length == 200);

        // pack file 3MB random
        File pack = new File(dir, "pack.bin");
        byte[] data = new byte[3 * 1024 * 1024 + 12345];
        new Random(42).nextBytes(data);
        try (FileOutputStream os = new FileOutputStream(pack)) {
            os.write(data);
        }

        final String[] lastState = {""};
        final long[] lastSent = {0};
        PhoneMoveLanCore.MoveServer server =
                new PhoneMoveLanCore.MoveServer(pack, "127.0.0.1",
                        60000, new PhoneMoveLanCore.Listener() {
                    public void onState(String t) { lastState[0] = t; }
                    public void onSent(long s, long total) {
                        lastSent[0] = s;
                    }
                });
        // Sandbox intercepts TCP connect() even on loopback, so
        // the download runs over in-JVM pipes into the identical
        // handleConnection code; phones use real sockets.
        PhoneMoveLanCore.Connector pipes = payload -> {
            java.io.PipedInputStream clientIn =
                    new java.io.PipedInputStream(65536);
            java.io.PipedOutputStream serverOut =
                    new java.io.PipedOutputStream(clientIn);
            java.io.PipedInputStream serverIn =
                    new java.io.PipedInputStream(65536);
            java.io.PipedOutputStream clientOut =
                    new java.io.PipedOutputStream(serverIn);
            Thread t = new Thread(() -> server.handleConnection(
                    serverIn, serverOut));
            t.setDaemon(true);
            t.start();
            return new PhoneMoveLanCore.Connection(
                    clientIn, clientOut, () -> {
                        try { clientOut.close(); }
                        catch (Exception ignored) { }
                    });
        };
        try {
            // wrong token -> 404, nothing served
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            server.handleConnection(new java.io.ByteArrayInputStream(
                    ("GET /m/00000000000000000000000000000000/pack"
                            + " HTTP/1.1\r\nHost: x\r\n\r\n")
                            .getBytes("UTF-8")), out);
            check("wrong token 404",
                    out.toString("UTF-8").contains("404"));

            PhoneMoveLanCore.Payload payload =
                    PhoneMoveLanCore.parsePayload(
                            PhoneMoveLanCore.payloadText(
                                    "127.0.0.1", 45678,
                                    server.token(), pw));
            check("qr payload from server", payload != null
                    && server.token().equals(payload.token));

            // resume: pre-seed first 1MB, download rest
            File part = new File(dir, "recv.part");
            try (FileOutputStream os = new FileOutputStream(part)) {
                os.write(data, 0, 1024 * 1024);
            }
            final long[] progressDone = {0};
            long total = PhoneMoveLanCore.download(payload, part,
                    new PhoneMoveLanCore.Progress() {
                        public boolean isCancelled() { return false; }
                        public void onProgress(long d, long t) {
                            progressDone[0] = d;
                        }
                    }, 3, 10, pipes);
            check("resume total", total == data.length);
            check("resume bytes identical", Arrays.equals(
                    Files.readAllBytes(part.toPath()), data));
            check("progress reached total",
                    progressDone[0] == data.length);
            check("server completed one-time", server.isCompleted());
            check("server sent progress", lastSent[0] == data.length);
            check("done state text",
                    lastState[0].contains("传输完成"));

            // one-time: second download refused as expired/used
            File part2 = new File(dir, "recv2.part");
            boolean refused = false;
            try {
                PhoneMoveLanCore.download(payload, part2, null, 1, 0, pipes);
            } catch (Exception e) {
                refused = e.getMessage() != null
                        && e.getMessage().contains("已失效");
            }
            check("token one-time", refused);
        } finally {
            server.close();
        }

        // retry exhausts on dead address, keeps partial, plain text
        PhoneMoveLanCore.Payload dead = PhoneMoveLanCore.parsePayload(
                PhoneMoveLanCore.payloadText("127.0.0.1", 1,
                        "0123456789abcdef0123456789abcdef", pw));
        File part3 = new File(dir, "recv3.part");
        try (FileOutputStream os = new FileOutputStream(part3)) {
            os.write(new byte[100]);
        }
        String failMsg = "";
        try {
            PhoneMoveLanCore.download(dead, part3, null, 2, 10,
                    payload -> { throw new java.io.IOException(
                            "Connection refused"); });
        } catch (Exception e) {
            failMsg = e.getMessage() == null ? "" : e.getMessage();
        }
        check("retry failure plain text",
                failMsg.contains("同一个 Wi-Fi")
                        && failMsg.contains("重试"));
        check("partial kept for resume", part3.length() == 100);

        // cancel stops immediately
        boolean cancelled = false;
        try {
            PhoneMoveLanCore.download(dead, part3,
                    new PhoneMoveLanCore.Progress() {
                        public boolean isCancelled() { return true; }
                        public void onProgress(long d, long t) { }
                    }, 3, 10, pipes);
        } catch (Exception e) {
            cancelled = "已取消".equals(e.getMessage());
        }
        check("cancel", cancelled);

        // version assertion
        String manifest = new String(Files.readAllBytes(new File(
                "app/src/main/AndroidManifest.xml").toPath()),
                "UTF-8");
        check("version 6.5.9/127",
                manifest.contains("android:versionName=\"6.5.9\"")
                        && manifest.contains(
                                "android:versionCode=\"127\""));
        check("camera permission declared",
                manifest.contains("android.permission.CAMERA"));
        check("scan activity declared",
                manifest.contains(".QrScanActivity"));

        System.out.println("TestPhoneMoveLan: " + passed
                + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
