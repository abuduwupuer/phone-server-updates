package com.phoneserver.app.core;

import java.util.Arrays;
import java.util.List;

/** Registry of bundled PHP versions (v2.0). Pure Java/testable. */
public final class PhpVersionCore {
    public static final class Version {
        public final String id;        // "7.3" .. "8.5"
        public final String full;      // "7.3.33"
        public final String binary;    // jniLibs file name
        public final String opcache;   // null = built into binary (8.5)
        public final boolean eol;
        Version(String id, String full, String binary, String opcache, boolean eol) {
            this.id = id; this.full = full; this.binary = binary;
            this.opcache = opcache; this.eol = eol;
        }
    }

    public static final List<Version> VERSIONS = Arrays.asList(
            new Version("7.3", "7.3.33", "libphp73.so", "libopcache73.so", true),
            new Version("7.4", "7.4.33", "libphp74.so", "libopcache74.so", true),
            new Version("8.2", "8.2.37", "libphp82.so", "libopcache82.so", false),
            new Version("8.3", "8.3.38", "libphp.so", "libopcache.so", false),
            new Version("8.5", "8.5.14", "libphp85.so", null, false));

    public static final String DEFAULT_ID = "8.3";

    private PhpVersionCore() { }

    public static Version byId(String id) {
        if (id != null) {
            for (Version v : VERSIONS) if (v.id.equals(id.trim())) return v;
        }
        for (Version v : VERSIONS) if (v.id.equals(DEFAULT_ID)) return v;
        return VERSIONS.get(0);
    }

    public static String sanitize(String id) { return byId(id).id; }

    public static String eolWarning(String id) {
        Version v = byId(id);
        if (!v.eol) return null;
        return "PHP " + v.full + " 已经停止安全更新（EOL），只建议给跑不了新版的老源码临时用，"
                + "不要长期开外网。能升级源码就尽量用 8.2 以上。";
    }

    /** Composer 2.11 needs PHP >= 7.2.5: one phar covers all bundled
        versions (2.2 LTS is only for PHP 5.3-7.1). */
    public static String composerPharFor(String phpId) {
        return "composer.phar";
    }
}
