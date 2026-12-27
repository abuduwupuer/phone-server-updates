package com.phoneserver.app.core;

/**
 * Sanitizers for persisted settings. Values written by older versions
 * (or corrupted prefs) must never be trusted blindly on upgrade:
 * an out-of-range port or an unknown domain mode would otherwise
 * surface as a cryptic start failure or a misleading status line.
 * Pure Java so the rules are desktop-testable.
 */
public final class SettingsCore {

    public static final int DEFAULT_PORT = 8080;

    private SettingsCore() { }

    /** Only unprivileged, valid TCP ports are usable by the server. */
    public static int sanitizePort(int port) {
        return port >= 1024 && port <= 65535 ? port : DEFAULT_PORT;
    }

    /** Domain mode is exactly "free" or "custom"; anything else = free. */
    public static String sanitizeDomainMode(String mode) {
        return "custom".equals(mode) ? "custom" : "free";
    }
}
