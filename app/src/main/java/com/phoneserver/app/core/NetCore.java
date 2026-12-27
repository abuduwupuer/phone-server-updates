package com.phoneserver.app.core;

import java.util.List;
import java.util.Locale;

/** Pure-Java LAN address selection (desktop-testable).
 *
 * v1.3 bug: with a VPN on, the app showed the VPN tunnel address
 * (e.g. 10.107.x.x on tun0) as the "局域网地址" — other devices on the
 * Wi-Fi cannot open that. Wi-Fi/ethernet interfaces now win, VPN /
 * tunnel / cellular interfaces are excluded, and if only a VPN address
 * exists it is returned flagged so the UI can label it honestly. */
public final class NetCore {

    private NetCore() { }

    public static final class Iface {
        public final String name;
        public final boolean up;
        public final boolean loopback;
        public final boolean virtual;
        public final List<String> ipv4;

        public Iface(String name, boolean up, boolean loopback,
                     boolean virtual, List<String> ipv4) {
            this.name = name == null ? "" : name;
            this.up = up;
            this.loopback = loopback;
            this.virtual = virtual;
            this.ipv4 = ipv4;
        }
    }

    public static final class LanPick {
        public final String ip;
        /** True when the only candidate was a VPN/tunnel address. */
        public final boolean vpnOnly;

        public LanPick(String ip, boolean vpnOnly) {
            this.ip = ip;
            this.vpnOnly = vpnOnly;
        }
    }

    private static boolean isTunnel(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.startsWith("tun") || n.startsWith("tap")
                || n.startsWith("ppp") || n.startsWith("ipsec")
                || n.startsWith("vpn") || n.contains("wireguard")
                || n.startsWith("wg") || n.startsWith("utun");
    }

    private static boolean isCellular(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.startsWith("rmnet") || n.startsWith("ccmni")
                || n.startsWith("pdp") || n.startsWith("wwan")
                || n.startsWith("v4-rmnet") || n.startsWith("seth")
                || n.startsWith("clat");
    }

    /** Interface preference: Wi-Fi > hotspot/AP > ethernet > other. */
    private static int ifaceScore(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.startsWith("wlan")) return 100;
        if (n.startsWith("ap") || n.contains("softap")) return 80;
        if (n.startsWith("eth") || n.startsWith("en")) return 70;
        if (n.startsWith("bridge") || n.startsWith("br")) return 40;
        return 10;
    }

    /** RFC1918 private IPv4 only; 172.x counts only for 172.16–31. */
    public static boolean isPrivateIpv4(String ip) {
        if (ip == null) return false;
        String[] p = ip.split("\\.");
        if (p.length != 4) return false;
        int[] o = new int[4];
        try {
            for (int i = 0; i < 4; i++) {
                o[i] = Integer.parseInt(p[i]);
                if (o[i] < 0 || o[i] > 255) return false;
            }
        } catch (NumberFormatException e) {
            return false;
        }
        if (o[0] == 192 && o[1] == 168) return true;
        if (o[0] == 10) return true;
        return o[0] == 172 && o[1] >= 16 && o[1] <= 31;
    }

    private static int ipScore(String ip) {
        if (ip.startsWith("192.168.")) return 30;
        if (ip.startsWith("172.")) return 20;
        return 10; // 10.x is also common for VPNs, prefer it last
    }

    /** Pick the address other Wi-Fi devices can actually open. */
    public static LanPick pickLan(List<Iface> ifaces) {
        String best = null;
        int bestScore = -1;
        String vpnFallback = null;
        if (ifaces != null) {
            for (Iface ni : ifaces) {
                if (!ni.up || ni.loopback || ni.ipv4 == null) continue;
                boolean tunnel = isTunnel(ni.name) || ni.virtual;
                boolean cellular = isCellular(ni.name);
                for (String ip : ni.ipv4) {
                    if (!isPrivateIpv4(ip)) continue;
                    if (tunnel) {
                        if (vpnFallback == null) vpnFallback = ip;
                        continue;
                    }
                    if (cellular) continue;
                    int score = ifaceScore(ni.name) + ipScore(ip);
                    if (score > bestScore) {
                        bestScore = score;
                        best = ip;
                    }
                }
            }
        }
        if (best != null) return new LanPick(best, false);
        if (vpnFallback != null) return new LanPick(vpnFallback, true);
        return null;
    }
}
