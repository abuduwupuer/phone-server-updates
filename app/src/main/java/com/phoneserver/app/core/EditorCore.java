package com.phoneserver.app.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Code-editor core (pure Java, desktop-testable): safe file tree operations
 * inside one site root, syntax-highlight tokenizing for PHP/HTML/CSS/JS/
 * JSON/SQL, find & replace, and backup-before-save.
 *
 * The Android layer only renders: it asks for {@link #tree} nodes, paints
 * {@link Token}s with its own colors, and calls {@link #save} — every path
 * is re-validated here so a buggy or malicious relative path ("../..",
 * symlinks out of the site) can never touch files outside the root.
 */
public final class EditorCore {

    public static final int DEFAULT_MAX_TEXT_BYTES = 2 * 1024 * 1024;
    private static final int MAX_TREE_ENTRIES = 5000;

    private final File rootCanonical;

    public EditorCore(File rootDir) throws IOException {
        if (rootDir == null || !rootDir.isDirectory()) {
            throw new IOException("编辑器根目录不存在。先打开一个站点再编辑文件。");
        }
        this.rootCanonical = rootDir.getCanonicalFile();
    }

    public File root() { return rootCanonical; }

    // ------------------------------------------------------------------
    // Path safety
    // ------------------------------------------------------------------

    /** Resolve a site-relative path, or null when it escapes the root
        (via "..", an absolute path, or a symlink pointing outside). */
    public File resolve(String relPath) {
        if (relPath == null) return null;
        String rel = relPath.trim().replace('\\', '/');
        while (rel.startsWith("/")) rel = rel.substring(1);
        if (rel.indexOf('\0') >= 0) return null;
        // The editor UI only ever produces clean relative paths; any ".."
        // segment is a traversal attempt, reject it outright (FTP clamps
        // instead, because real FTP clients send ".." routinely).
        for (String seg : rel.split("/")) {
            if (seg.equals("..")) return null;
        }
        File f = rel.isEmpty() || rel.equals(".")
                ? rootCanonical : new File(rootCanonical, rel);
        try {
            File canon = f.getCanonicalFile();
            String rootPath = rootCanonical.getPath();
            if (canon.getPath().equals(rootPath)
                    || canon.getPath().startsWith(rootPath + File.separator)) {
                return canon;
            }
            return null;
        } catch (IOException e) {
            return null;
        }
    }

    private File require(String relPath) throws IOException {
        File f = resolve(relPath);
        if (f == null) {
            throw new IOException("路径不合法：只能操作站点目录里面的文件。");
        }
        return f;
    }

    private String relOf(File f) {
        String rootPath = rootCanonical.getPath();
        String p = f.getPath();
        if (p.equals(rootPath)) return "";
        return p.substring(rootPath.length() + 1).replace(File.separatorChar, '/');
    }

    /** Validate a single new file/dir name (no separators, no traversal). */
    public static String validateName(String name) {
        if (name == null || name.trim().isEmpty()) return "名字不能为空。";
        String n = name.trim();
        if (n.equals(".") || n.equals("..")) return "这个名字不合法。";
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (c < 0x20 || "/\\:*?\"<>|".indexOf(c) >= 0) {
                return "名字里不能有 / \\ : * ? \" < > | 这些字符。";
            }
        }
        if (n.endsWith(".") || n.endsWith(" ")) return "名字不能以点或空格结尾。";
        if (n.length() > 200) return "名字太长了。";
        return null;
    }

    // ------------------------------------------------------------------
    // File tree
    // ------------------------------------------------------------------

    public static final class Node {
        public final String name;
        public final String relPath;
        public final boolean dir;
        public final long size;
        public final long modifiedMs;
        public final List<Node> children = new ArrayList<>();

        Node(String name, String relPath, boolean dir, long size, long modifiedMs) {
            this.name = name;
            this.relPath = relPath;
            this.dir = dir;
            this.size = size;
            this.modifiedMs = modifiedMs;
        }
    }

    /** Shallow listing of one directory (dirs first, then name). */
    public List<Node> list(String relDir) throws IOException {
        File dir = require(relDir);
        if (!dir.isDirectory()) throw new IOException("这不是一个目录。");
        List<Node> out = new ArrayList<>();
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File k : kids) {
                // Skip entries whose canonical path escapes (symlinks out).
                if (resolve(relOf(k)) == null && !k.getCanonicalPath()
                        .startsWith(rootCanonical.getPath() + File.separator)) {
                    continue;
                }
                out.add(new Node(k.getName(), relOf(k), k.isDirectory(),
                        k.isFile() ? k.length() : 0, k.lastModified()));
            }
        }
        sortNodes(out);
        return out;
    }

    /** Recursive tree up to maxDepth (root = depth 0), entry-capped so a
        huge vendor/ directory cannot hang the UI. */
    public Node tree(String relDir, int maxDepth) throws IOException {
        File dir = require(relDir);
        if (!dir.isDirectory()) throw new IOException("这不是一个目录。");
        int[] budget = {MAX_TREE_ENTRIES};
        Node root = new Node(dir.getName(), relOf(dir), true, 0, dir.lastModified());
        fillTree(root, dir, Math.max(0, maxDepth), budget);
        return root;
    }

    private void fillTree(Node node, File dir, int depthLeft, int[] budget) {
        if (depthLeft <= 0 || budget[0] <= 0) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        List<File> sorted = new ArrayList<>(Arrays.asList(kids));
        Collections.sort(sorted, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File k : sorted) {
            if (budget[0]-- <= 0) return;
            try {
                String canon = k.getCanonicalPath();
                if (!canon.equals(rootCanonical.getPath())
                        && !canon.startsWith(rootCanonical.getPath() + File.separator)) {
                    continue; // symlink out of the site: hide it
                }
            } catch (IOException e) {
                continue;
            }
            Node child = new Node(k.getName(), relOf(k), k.isDirectory(),
                    k.isFile() ? k.length() : 0, k.lastModified());
            node.children.add(child);
            if (k.isDirectory()) fillTree(child, k, depthLeft - 1, budget);
        }
    }

    private static void sortNodes(List<Node> nodes) {
        Collections.sort(nodes, new Comparator<Node>() {
            @Override public int compare(Node a, Node b) {
                if (a.dir != b.dir) return a.dir ? -1 : 1;
                return a.name.compareToIgnoreCase(b.name);
            }
        });
    }

    // ------------------------------------------------------------------
    // Create / rename / delete / read / save
    // ------------------------------------------------------------------

    public File createFile(String relPath, String initialContent) throws IOException {
        File f = require(relPath);
        String nameError = validateName(f.getName());
        if (nameError != null) throw new IOException(nameError);
        if (f.exists()) throw new IOException("文件已存在：" + relPath);
        File parent = f.getParentFile();
        if (parent == null || !parent.isDirectory()) {
            throw new IOException("上级目录不存在，先建目录。");
        }
        writeBytes(f, (initialContent == null ? "" : initialContent)
                .getBytes(StandardCharsets.UTF_8));
        return f;
    }

    public File createDir(String relPath) throws IOException {
        File f = require(relPath);
        String nameError = validateName(f.getName());
        if (nameError != null) throw new IOException(nameError);
        if (f.exists()) throw new IOException("已存在：" + relPath);
        File parent = f.getParentFile();
        if (parent == null || !parent.isDirectory()) {
            throw new IOException("上级目录不存在，先建目录。");
        }
        if (!f.mkdir()) throw new IOException("建目录失败：" + relPath);
        return f;
    }

    public File rename(String fromRel, String toRel) throws IOException {
        File src = require(fromRel);
        File dst = require(toRel);
        if (src.equals(rootCanonical)) throw new IOException("不能重命名站点根目录。");
        if (!src.exists()) throw new IOException("要重命名的文件不存在。");
        String nameError = validateName(dst.getName());
        if (nameError != null) throw new IOException(nameError);
        if (dst.exists()) throw new IOException("目标已存在：" + toRel);
        File parent = dst.getParentFile();
        if (parent == null || !parent.isDirectory()) {
            throw new IOException("目标上级目录不存在。");
        }
        // A directory may not be moved into itself.
        if (src.isDirectory() && dst.getPath().startsWith(src.getPath() + File.separator)) {
            throw new IOException("不能把目录移动到它自己里面。");
        }
        if (!src.renameTo(dst)) throw new IOException("重命名失败。");
        return dst;
    }

    /** Delete a file, or a directory (recursive only when asked). */
    public void delete(String relPath, boolean recursive) throws IOException {
        File f = require(relPath);
        if (f.equals(rootCanonical)) throw new IOException("不能删除站点根目录。");
        if (!f.exists()) throw new IOException("文件不存在。");
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null && kids.length > 0 && !recursive) {
                throw new IOException("目录不是空的。确认要连同里面文件一起删吗？");
            }
            deleteRecursively(f);
        } else if (!f.delete()) {
            throw new IOException("删除失败：" + relPath);
        }
    }

    private void deleteRecursively(File f) throws IOException {
        // Re-check canonical containment at every level: a symlinked dir
        // inside must not let recursive delete wander outside the root.
        String canon = f.getCanonicalPath();
        if (!canon.startsWith(rootCanonical.getPath() + File.separator)) {
            throw new IOException("拒绝删除站点目录外的内容。");
        }
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                if (k.isDirectory() && !isSymlink(k)) deleteRecursively(k);
                else if (!k.delete()) throw new IOException("删除失败：" + k.getName());
            }
        }
        if (!f.delete()) throw new IOException("删除失败：" + f.getName());
    }

    private static boolean isSymlink(File f) throws IOException {
        return !f.getCanonicalPath().equals(f.getAbsolutePath());
    }

    /** Read a text file as UTF-8. Binary or oversized files are refused
        with a plain-Chinese reason instead of mojibake. */
    public String readText(String relPath, int maxBytes) throws IOException {
        File f = require(relPath);
        if (!f.isFile()) throw new IOException("文件不存在。");
        int cap = maxBytes > 0 ? maxBytes : DEFAULT_MAX_TEXT_BYTES;
        if (f.length() > cap) {
            throw new IOException("文件太大（" + (f.length() / 1024)
                    + " KB），编辑器最多打开 " + (cap / 1024) + " KB 的文本文件。");
        }
        byte[] bytes = readBytes(f);
        for (byte b : bytes) {
            if (b == 0) throw new IOException("这是二进制文件，不能用代码编辑器打开。");
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public String readText(String relPath) throws IOException {
        return readText(relPath, DEFAULT_MAX_TEXT_BYTES);
    }

    /**
     * Save text, first copying the previous version into backupDir
     * (timestamped, outside the served tree — the app passes a private
     * dir). Returns the backup file, or null for a brand-new file /
     * when backupDir is null. Write is atomic via temp file + rename.
     */
    public File save(String relPath, String content, File backupDir) throws IOException {
        File f = require(relPath);
        if (f.equals(rootCanonical) || f.isDirectory()) {
            throw new IOException("保存目标不是文件。");
        }
        File parent = f.getParentFile();
        if (parent == null || !parent.isDirectory()) {
            throw new IOException("上级目录不存在。");
        }
        File backup = null;
        if (backupDir != null && f.isFile()) {
            if (!backupDir.isDirectory() && !backupDir.mkdirs()) {
                throw new IOException("备份目录建不出来，已取消保存，避免改坏没法恢复。");
            }
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US)
                    .format(new Date());
            String safeRel = relOf(f).replace('/', '_').replace('\\', '_');
            backup = new File(backupDir, safeRel + "." + stamp + ".bak");
            copyFile(f, backup);
        }
        File tmp = new File(parent, "." + f.getName() + ".tmp-" + System.nanoTime());
        try {
            writeBytes(tmp, (content == null ? "" : content)
                    .getBytes(StandardCharsets.UTF_8));
            if (!tmp.renameTo(f)) {
                // Some filesystems refuse rename-over; fall back to copy.
                copyFile(tmp, f);
                tmp.delete();
            }
        } finally {
            if (tmp.exists()) tmp.delete();
        }
        return backup;
    }

    /** Keep only the newest {@code keep} backups in backupDir. */
    public static int pruneBackups(File backupDir, int keep) {
        if (backupDir == null || !backupDir.isDirectory()) return 0;
        File[] files = backupDir.listFiles();
        if (files == null) return 0;
        List<File> baks = new ArrayList<>();
        for (File f : files) if (f.isFile() && f.getName().endsWith(".bak")) baks.add(f);
        Collections.sort(baks, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        int removed = 0;
        for (int i = Math.max(0, keep); i < baks.size(); i++) {
            if (baks.get(i).delete()) removed++;
        }
        return removed;
    }

    private static byte[] readBytes(File f) throws IOException {
        try (InputStream in = new FileInputStream(f);
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static void writeBytes(File f, byte[] bytes) throws IOException {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(bytes);
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    // ------------------------------------------------------------------
    // Language detection + syntax highlighting
    // ------------------------------------------------------------------

    public static final String LANG_PHP = "php";
    public static final String LANG_HTML = "html";
    public static final String LANG_CSS = "css";
    public static final String LANG_JS = "js";
    public static final String LANG_JSON = "json";
    public static final String LANG_SQL = "sql";
    public static final String LANG_TEXT = "text";

    public static String languageForFile(String fileName) {
        if (fileName == null) return LANG_TEXT;
        String n = fileName.toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        String ext = dot >= 0 ? n.substring(dot + 1) : "";
        switch (ext) {
            case "php": case "phtml": case "inc": return LANG_PHP;
            case "html": case "htm": case "xml": case "vue": return LANG_HTML;
            case "css": case "scss": case "less": return LANG_CSS;
            case "js": case "mjs": case "ts": case "jsx": case "tsx": return LANG_JS;
            case "json": return LANG_JSON;
            case "sql": return LANG_SQL;
            default: return LANG_TEXT;
        }
    }

    public static final class Token {
        public static final String KEYWORD = "keyword";
        public static final String STRING = "string";
        public static final String COMMENT = "comment";
        public static final String NUMBER = "number";
        public static final String VARIABLE = "variable";
        public static final String TAG = "tag";
        public static final String ATTRIBUTE = "attribute";
        public static final String PROPERTY = "property";
        public static final String FUNCTION = "function";
        public static final String PLAIN = "plain";

        public final String type;
        public final int start; // inclusive char offset
        public final int end;   // exclusive char offset

        Token(String type, int start, int end) {
            this.type = type;
            this.start = start;
            this.end = end;
        }

        public String textIn(String code) {
            return code.substring(start, Math.min(end, code.length()));
        }

        @Override public String toString() {
            return type + "[" + start + "," + end + ")";
        }
    }

    private static Set<String> wordSet(String words) {
        return new HashSet<>(Arrays.asList(words.split(" ")));
    }

    private static final Set<String> PHP_KEYWORDS = wordSet(
            "echo print function return if elseif else endif foreach endforeach "
            + "for endfor while endwhile do switch endswitch case default break "
            + "continue class interface trait extends implements public private "
            + "protected static final abstract const var new clone try catch "
            + "finally throw global isset empty unset array list include "
            + "include_once require require_once as fn match enum namespace use "
            + "true false null and or xor instanceof declare goto yield from "
            + "int float string bool void iterable callable self parent this");
    private static final Set<String> JS_KEYWORDS = wordSet(
            "const let var function return if else for while do switch case "
            + "default break continue class extends new try catch finally throw "
            + "typeof instanceof in of async await yield import export from "
            + "true false null undefined this super delete void static get set");
    private static final Set<String> SQL_KEYWORDS = wordSet(
            "select from where insert into values update set delete create "
            + "table primary key not null default alter drop index join left "
            + "right inner outer on group by order limit offset as and or "
            + "like in is between exists case when then else end distinct "
            + "count sum avg max min having union all auto_increment engine");
    private static final Set<String> CSS_KEYWORDS = wordSet(
            "important media import font-face keyframes supports charset "
            + "root hover focus active visited before after first-child "
            + "last-child nth-child not");

    /** Tokenize code for highlighting. Only non-plain tokens are returned,
        sorted by offset and non-overlapping; the UI paints the rest plain. */
    public static List<Token> highlight(String language, String code) {
        List<Token> out = new ArrayList<>();
        if (code == null || code.isEmpty()) return out;
        String lang = language == null ? LANG_TEXT : language.toLowerCase(Locale.ROOT);
        switch (lang) {
            case LANG_PHP: highlightPhp(code, out); break;
            case LANG_HTML: highlightHtml(code, 0, code.length(), out); break;
            case LANG_CSS: highlightCss(code, out); break;
            case LANG_JS: highlightCLike(code, 0, code.length(), JS_KEYWORDS, false, out); break;
            case LANG_JSON: highlightJson(code, out); break;
            case LANG_SQL: highlightSql(code, out); break;
            default: break;
        }
        Collections.sort(out, new Comparator<Token>() {
            @Override public int compare(Token a, Token b) {
                return Integer.compare(a.start, b.start);
            }
        });
        return out;
    }

    private static void highlightPhp(String code, List<Token> out) {
        int i = 0;
        int len = code.length();
        while (i < len) {
            int open = code.indexOf("<?", i);
            if (open < 0) {
                highlightHtml(code, i, len, out);
                return;
            }
            if (open > i) highlightHtml(code, i, open, out);
            int tagEnd = Math.min(len, open + (code.startsWith("<?php", open) ? 5
                    : code.startsWith("<?=", open) ? 3 : 2));
            out.add(new Token(Token.TAG, open, tagEnd));
            int close = code.indexOf("?>", tagEnd);
            int segEnd = close < 0 ? len : close;
            highlightCLike(code, tagEnd, segEnd, PHP_KEYWORDS, true, out);
            if (close < 0) return;
            out.add(new Token(Token.TAG, close, close + 2));
            i = close + 2;
        }
    }

    /** Shared scanner for PHP-inside-&lt;?php ?&gt; and JS. */
    private static void highlightCLike(String code, int from, int to,
                                       Set<String> keywords, boolean php,
                                       List<Token> out) {
        int i = from;
        while (i < to) {
            char c = code.charAt(i);
            // Comments
            if (c == '/' && i + 1 < to && code.charAt(i + 1) == '/') {
                int e = lineEnd(code, i, to);
                out.add(new Token(Token.COMMENT, i, e));
                i = e;
                continue;
            }
            if (php && c == '#') {
                int e = lineEnd(code, i, to);
                out.add(new Token(Token.COMMENT, i, e));
                i = e;
                continue;
            }
            if (c == '/' && i + 1 < to && code.charAt(i + 1) == '*') {
                int e = code.indexOf("*/", i + 2);
                e = (e < 0 || e + 2 > to) ? to : e + 2;
                out.add(new Token(Token.COMMENT, i, e));
                i = e;
                continue;
            }
            // Strings ('...' "..." and JS `...`)
            if (c == '\'' || c == '"' || (!php && c == '`')) {
                int e = stringEnd(code, i, to, c);
                out.add(new Token(Token.STRING, i, e));
                i = e;
                continue;
            }
            // PHP variables $name
            if (php && c == '$' && i + 1 < to && isIdentStart(code.charAt(i + 1))) {
                int e = i + 2;
                while (e < to && isIdentPart(code.charAt(e))) e++;
                out.add(new Token(Token.VARIABLE, i, e));
                i = e;
                continue;
            }
            // Numbers
            if (Character.isDigit(c)) {
                int e = i + 1;
                while (e < to && (Character.isDigit(code.charAt(e))
                        || code.charAt(e) == '.' || code.charAt(e) == 'x'
                        || code.charAt(e) == 'X'
                        || (code.charAt(e) >= 'a' && code.charAt(e) <= 'f')
                        || (code.charAt(e) >= 'A' && code.charAt(e) <= 'F'))) e++;
                out.add(new Token(Token.NUMBER, i, e));
                i = e;
                continue;
            }
            // Identifiers / keywords / function calls
            if (isIdentStart(c)) {
                int e = i + 1;
                while (e < to && isIdentPart(code.charAt(e))) e++;
                String word = code.substring(i, e);
                if (keywords.contains(word.toLowerCase(Locale.ROOT))) {
                    out.add(new Token(Token.KEYWORD, i, e));
                } else {
                    int j = e;
                    while (j < to && (code.charAt(j) == ' ' || code.charAt(j) == '\t')) j++;
                    if (j < to && code.charAt(j) == '(') {
                        out.add(new Token(Token.FUNCTION, i, e));
                    }
                }
                i = e;
                continue;
            }
            i++;
        }
    }

    private static void highlightHtml(String code, int from, int to, List<Token> out) {
        int i = from;
        while (i < to) {
            int lt = code.indexOf('<', i);
            if (lt < 0 || lt >= to) return;
            if (code.startsWith("<!--", lt)) {
                int e = code.indexOf("-->", lt + 4);
                e = (e < 0 || e + 3 > to) ? to : e + 3;
                out.add(new Token(Token.COMMENT, lt, e));
                i = e;
                continue;
            }
            int gt = code.indexOf('>', lt);
            if (gt < 0 || gt >= to) return;
            // Tag name
            int j = lt + 1;
            if (j < gt && code.charAt(j) == '/') j++;
            int nameStart = j;
            while (j < gt && (isIdentPart(code.charAt(j)) || code.charAt(j) == '-'
                    || code.charAt(j) == '!')) j++;
            if (j > nameStart) {
                out.add(new Token(Token.TAG, lt, j));
            } else {
                i = lt + 1;
                continue;
            }
            // Attributes + quoted values inside the tag
            while (j < gt) {
                char c = code.charAt(j);
                if (c == '"' || c == '\'') {
                    int e = stringEnd(code, j, gt + 1, c);
                    out.add(new Token(Token.STRING, j, Math.min(e, gt + 1)));
                    j = e;
                } else if (isIdentStart(c)) {
                    int e = j + 1;
                    while (e < gt && (isIdentPart(code.charAt(e))
                            || code.charAt(e) == '-' || code.charAt(e) == ':')) e++;
                    int k = e;
                    while (k < gt && code.charAt(k) == ' ') k++;
                    if (k < gt && code.charAt(k) == '=') {
                        out.add(new Token(Token.ATTRIBUTE, j, e));
                    }
                    j = e;
                } else {
                    j++;
                }
            }
            i = gt + 1;
        }
    }

    private static void highlightCss(String code, List<Token> out) {
        int i = 0;
        int len = code.length();
        int braceDepth = 0;
        while (i < len) {
            char c = code.charAt(i);
            if (c == '{') { braceDepth++; i++; continue; }
            if (c == '}') { braceDepth = Math.max(0, braceDepth - 1); i++; continue; }
            if (c == '/' && i + 1 < len && code.charAt(i + 1) == '*') {
                int e = code.indexOf("*/", i + 2);
                e = e < 0 ? len : e + 2;
                out.add(new Token(Token.COMMENT, i, e));
                i = e;
                continue;
            }
            if (c == '"' || c == '\'') {
                int e = stringEnd(code, i, len, c);
                out.add(new Token(Token.STRING, i, e));
                i = e;
                continue;
            }
            if (c == '#' && i + 1 < len && isHex(code.charAt(i + 1))) {
                int e = i + 1;
                while (e < len && isHex(code.charAt(e))) e++;
                if (braceDepth > 0) out.add(new Token(Token.NUMBER, i, e));
                i = e;
                continue;
            }
            if (Character.isDigit(c)
                    || (c == '.' && i + 1 < len && Character.isDigit(code.charAt(i + 1)))) {
                int e = i + 1;
                while (e < len && (Character.isDigit(code.charAt(e))
                        || code.charAt(e) == '.')) e++;
                while (e < len && (Character.isLetter(code.charAt(e))
                        || code.charAt(e) == '%')) e++; // unit: px, rem, %
                out.add(new Token(Token.NUMBER, i, e));
                i = e;
                continue;
            }
            if (c == '@' || c == ':' || c == '.' || c == '#' || isIdentStart(c) || c == '-') {
                int start = i;
                if (c == '@' || c == ':' || c == '.' || c == '#') i++;
                int nameStart = i;
                while (i < len && (isIdentPart(code.charAt(i))
                        || code.charAt(i) == '-')) i++;
                if (i == nameStart) { i = start + 1; continue; }
                String word = code.substring(nameStart, i).toLowerCase(Locale.ROOT);
                if (c == '@' || CSS_KEYWORDS.contains(word)) {
                    out.add(new Token(Token.KEYWORD, start, i));
                } else if (braceDepth > 0) {
                    int j = i;
                    while (j < len && (code.charAt(j) == ' ' || code.charAt(j) == '\t')) j++;
                    if (j < len && code.charAt(j) == ':') {
                        out.add(new Token(Token.PROPERTY, nameStart, i));
                    }
                } else if (c == '.' || c == '#') {
                    out.add(new Token(Token.TAG, start, i)); // selector
                }
                continue;
            }
            i++;
        }
    }

    private static void highlightJson(String code, List<Token> out) {
        int i = 0;
        int len = code.length();
        while (i < len) {
            char c = code.charAt(i);
            if (c == '"') {
                int e = stringEnd(code, i, len, '"');
                int j = e;
                while (j < len && Character.isWhitespace(code.charAt(j))) j++;
                boolean key = j < len && code.charAt(j) == ':';
                out.add(new Token(key ? Token.PROPERTY : Token.STRING, i, e));
                i = e;
            } else if (Character.isDigit(c) || c == '-') {
                int e = i + 1;
                while (e < len && "0123456789.eE+-".indexOf(code.charAt(e)) >= 0) e++;
                out.add(new Token(Token.NUMBER, i, e));
                i = e;
            } else if (isIdentStart(c)) {
                int e = i + 1;
                while (e < len && isIdentPart(code.charAt(e))) e++;
                String w = code.substring(i, e);
                if (w.equals("true") || w.equals("false") || w.equals("null")) {
                    out.add(new Token(Token.KEYWORD, i, e));
                }
                i = e;
            } else {
                i++;
            }
        }
    }

    private static void highlightSql(String code, List<Token> out) {
        int i = 0;
        int len = code.length();
        while (i < len) {
            char c = code.charAt(i);
            if (c == '-' && i + 1 < len && code.charAt(i + 1) == '-') {
                int e = lineEnd(code, i, len);
                out.add(new Token(Token.COMMENT, i, e));
                i = e;
            } else if (c == '/' && i + 1 < len && code.charAt(i + 1) == '*') {
                int e = code.indexOf("*/", i + 2);
                e = e < 0 ? len : e + 2;
                out.add(new Token(Token.COMMENT, i, e));
                i = e;
            } else if (c == '\'' || c == '"') {
                int e = stringEnd(code, i, len, c);
                out.add(new Token(Token.STRING, i, e));
                i = e;
            } else if (Character.isDigit(c)) {
                int e = i + 1;
                while (e < len && (Character.isDigit(code.charAt(e))
                        || code.charAt(e) == '.')) e++;
                out.add(new Token(Token.NUMBER, i, e));
                i = e;
            } else if (isIdentStart(c)) {
                int e = i + 1;
                while (e < len && isIdentPart(code.charAt(e))) e++;
                if (SQL_KEYWORDS.contains(
                        code.substring(i, e).toLowerCase(Locale.ROOT))) {
                    out.add(new Token(Token.KEYWORD, i, e));
                }
                i = e;
            } else {
                i++;
            }
        }
    }

    private static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_' || c >= 0x80;
    }

    private static boolean isIdentPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c >= 0x80;
    }

    private static boolean isHex(char c) {
        return Character.isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static int lineEnd(String code, int from, int to) {
        int e = code.indexOf('\n', from);
        return (e < 0 || e > to) ? to : e;
    }

    /** End offset (exclusive) of a quoted string starting at {@code from},
        honoring backslash escapes and SQL '' doubling. Unterminated strings
        run to the line end so one missing quote cannot paint the file. */
    private static int stringEnd(String code, int from, int to, char quote) {
        int i = from + 1;
        while (i < to) {
            char c = code.charAt(i);
            if (c == '\\') { i += 2; continue; }
            if (c == quote) {
                if (quote == '\'' && i + 1 < to && code.charAt(i + 1) == '\'') {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            if (c == '\n' && quote != '`') return i;
            i++;
        }
        return to;
    }

    // ------------------------------------------------------------------
    // Find & replace
    // ------------------------------------------------------------------

    public static final class Match {
        public final int start;
        public final int end;
        Match(int start, int end) { this.start = start; this.end = end; }
    }

    public static final class ReplaceResult {
        public final String text;
        public final int count;
        ReplaceResult(String text, int count) { this.text = text; this.count = count; }
    }

    public static List<Match> findAll(String text, String query,
                                      boolean caseSensitive, boolean wholeWord) {
        List<Match> out = new ArrayList<>();
        if (text == null || query == null || query.isEmpty()) return out;
        String hay = caseSensitive ? text : text.toLowerCase(Locale.ROOT);
        String needle = caseSensitive ? query : query.toLowerCase(Locale.ROOT);
        int from = 0;
        while (true) {
            int idx = hay.indexOf(needle, from);
            if (idx < 0) break;
            int end = idx + needle.length();
            if (!wholeWord || isWordBoundary(text, idx, end)) {
                out.add(new Match(idx, end));
            }
            from = idx + 1;
        }
        return out;
    }

    private static boolean isWordBoundary(String text, int start, int end) {
        boolean beforeOk = start == 0 || !isIdentPart(text.charAt(start - 1));
        boolean afterOk = end >= text.length() || !isIdentPart(text.charAt(end));
        return beforeOk && afterOk;
    }

    public static ReplaceResult replaceAll(String text, String query,
                                           String replacement,
                                           boolean caseSensitive,
                                           boolean wholeWord) {
        if (text == null) return new ReplaceResult("", 0);
        List<Match> matches = findAll(text, query, caseSensitive, wholeWord);
        if (matches.isEmpty()) return new ReplaceResult(text, 0);
        String repl = replacement == null ? "" : replacement;
        StringBuilder sb = new StringBuilder();
        int pos = 0;
        for (Match m : matches) {
            sb.append(text, pos, m.start).append(repl);
            pos = m.end;
        }
        sb.append(text.substring(pos));
        return new ReplaceResult(sb.toString(), matches.size());
    }

    /** Regex find; throws IllegalArgumentException with a Chinese message
        when the pattern is invalid. */
    public static List<Match> findRegex(String text, String pattern,
                                        boolean caseSensitive) {
        List<Match> out = new ArrayList<>();
        if (text == null || pattern == null || pattern.isEmpty()) return out;
        Pattern p;
        try {
            p = Pattern.compile(pattern,
                    caseSensitive ? 0 : Pattern.CASE_INSENSITIVE);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException(
                    "正则表达式写错了：" + e.getDescription());
        }
        Matcher m = p.matcher(text);
        while (m.find()) {
            out.add(new Match(m.start(), m.end()));
            if (m.end() == m.start()) {
                if (m.end() >= text.length()) break;
                m.region(m.end() + 1, text.length());
            }
        }
        return out;
    }

    public static ReplaceResult replaceRegex(String text, String pattern,
                                             String replacement,
                                             boolean caseSensitive) {
        if (text == null) return new ReplaceResult("", 0);
        List<Match> matches = findRegex(text, pattern, caseSensitive);
        if (matches.isEmpty()) return new ReplaceResult(text, 0);
        // Literal replacement ($ and \ are not group references here, so a
        // user typing "$1" in a PHP file gets "$1", not a surprise).
        String repl = replacement == null ? "" : replacement;
        StringBuilder sb = new StringBuilder();
        int pos = 0;
        for (Match m : matches) {
            sb.append(text, pos, m.start).append(repl);
            pos = m.end;
        }
        sb.append(text.substring(pos));
        return new ReplaceResult(sb.toString(), matches.size());
    }

    /** 1-based {line, column} for a char offset (status bar display). */
    public static int[] lineColumn(String text, int offset) {
        int line = 1;
        int col = 1;
        int limit = Math.min(Math.max(0, offset), text == null ? 0 : text.length());
        for (int i = 0; i < limit; i++) {
            if (text.charAt(i) == '\n') { line++; col = 1; }
            else col++;
        }
        return new int[]{line, col};
    }
}
