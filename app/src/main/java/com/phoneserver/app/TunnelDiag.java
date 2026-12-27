package com.phoneserver.app;

import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * One-tap public-channel diagnostics: for every free provider, test
 * DNS resolution, TCP connect (IPv4 first) and the first protocol
 * step (SSH banner / TLS handshake), with raw exception types. The
 * report is meant to be copied/screenshot-sent to the developer so a
 * single screenshot localizes which stage the user's network blocks.
 * Runs on a background thread; no credentials involved.
 */
final class TunnelDiag {

    private TunnelDiag() { }

    private static final class Endpoint {
        final String label;
        final String host;
        final int port;
        /** ssh = read banner, tls = TLS handshake, tcp = connect only. */
        final String kind;
        Endpoint(String label, String host, int port, String kind) {
            this.label = label; this.host = host;
            this.port = port; this.kind = kind;
        }
    }

    static String run() {
        List<Endpoint> eps = new ArrayList<>();
        eps.add(new Endpoint("Pinggy（SSH 443）", "free.pinggy.io", 443, "ssh"));
        eps.add(new Endpoint("Serveo（SSH 443）", "serveo.net", 443, "ssh"));
        eps.add(new Endpoint("localhost.run（SSH 22）", "localhost.run", 22, "ssh"));
        eps.add(new Endpoint("tunnelmole（WSS 8083）",
                "service.tunnelmole.com", 8083, "tls"));
        eps.add(new Endpoint("Cloudflare 申请网址（HTTPS 443）",
                "api.trycloudflare.com", 443, "tls"));
        eps.add(new Endpoint("Cloudflare 边缘节点（7844）",
                "region1.v2.argotunnel.com", 7844, "tcp"));
        eps.add(new Endpoint("bore（7835）", "bore.pub", 7835, "tcp"));

        StringBuilder sb = new StringBuilder();
        sb.append("外网通道诊断（每项：DNS → TCP 连接 → 协议第一步）\n");
        sb.append("说明：开着 VPN/代理时，结果代表 VPN 出口的网络。\n");
        for (Endpoint ep : eps) {
            sb.append("\n【").append(ep.label).append("】")
                    .append(ep.host).append(":").append(ep.port).append("\n");
            long t0 = System.currentTimeMillis();
            InetAddress[] addrs;
            try {
                addrs = InetAddress.getAllByName(ep.host);
                StringBuilder ips = new StringBuilder();
                for (InetAddress a : addrs) {
                    if (ips.length() > 0) ips.append(", ");
                    ips.append(a.getHostAddress())
                            .append(a instanceof Inet4Address ? "(v4)" : "(v6)");
                }
                sb.append("DNS 正常（").append(System.currentTimeMillis() - t0)
                        .append("ms）：").append(ips).append("\n");
            } catch (Exception e) {
                sb.append("DNS 失败：").append(raw(e)).append("\n");
                continue;
            }
            // IPv4 first, like the tunnel itself.
            List<InetAddress> ordered = new ArrayList<>();
            for (InetAddress a : addrs) {
                if (a instanceof Inet4Address) ordered.add(a);
            }
            for (InetAddress a : addrs) {
                if (!(a instanceof Inet4Address)) ordered.add(a);
            }
            Socket sock = null;
            String tcpErr = null;
            for (InetAddress a : ordered) {
                long c0 = System.currentTimeMillis();
                Socket s = new Socket();
                try {
                    s.connect(new InetSocketAddress(a, ep.port), 6000);
                    sb.append("TCP 连上 ").append(a.getHostAddress())
                            .append("（").append(System.currentTimeMillis() - c0)
                            .append("ms）\n");
                    sock = s;
                    break;
                } catch (Exception e) {
                    tcpErr = a.getHostAddress() + " " + raw(e);
                    try { s.close(); } catch (Exception ignored) { }
                }
            }
            if (sock == null) {
                sb.append("TCP 失败：").append(tcpErr).append("\n");
                continue;
            }
            try {
                if (ep.kind.equals("ssh")) {
                    sock.setSoTimeout(6000);
                    InputStream in = sock.getInputStream();
                    byte[] buf = new byte[256];
                    int n = in.read(buf);
                    if (n > 0) {
                        String banner = new String(buf, 0, n, "UTF-8")
                                .replaceAll("[\\r\\n]+", " ").trim();
                        sb.append("SSH 横幅正常：")
                                .append(banner.length() > 80
                                        ? banner.substring(0, 80) : banner)
                                .append("\n");
                    } else {
                        sb.append("SSH 横幅失败：对方直接关闭了连接\n");
                    }
                } else if (ep.kind.equals("tls")) {
                    SSLSocket tls = (SSLSocket) ((SSLSocketFactory)
                            SSLSocketFactory.getDefault())
                            .createSocket(sock, ep.host, ep.port, true);
                    tls.setSoTimeout(6000);
                    tls.startHandshake();
                    sb.append("TLS 握手正常：")
                            .append(tls.getSession().getProtocol()).append("\n");
                    tls.close();
                    sock = null;
                } else {
                    sb.append("TCP 层通（此通道只测到这一步）\n");
                }
            } catch (Exception e) {
                sb.append(ep.kind.equals("tls") ? "TLS 握手失败：" : "协议第一步失败：")
                        .append(raw(e)).append("\n");
            } finally {
                if (sock != null) {
                    try { sock.close(); } catch (Exception ignored) { }
                }
            }
        }
        sb.append("\n怎么看：DNS 失败=域名被拦/污染；TCP 超时=端口被运营商或 VPN 拦；")
                .append("横幅/TLS 失败=连接被中间设备掐断。")
                .append("把这份结果复制或截图发给开发者即可定位。");
        return sb.toString();
    }

    private static String raw(Exception e) {
        return e.getClass().getSimpleName()
                + (e.getMessage() != null ? ": " + e.getMessage() : "");
    }
}
