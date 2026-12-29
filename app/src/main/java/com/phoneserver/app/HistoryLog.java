package com.phoneserver.app;

import android.content.Context;

import com.phoneserver.app.core.HistoryCore;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * v3.7.0 persisted history events (访问/收款/通道/探活/备份/
 * 数据库/异常), one line per event in history-events.log.
 * Survives process death and restarts, unlike in-memory tunnel
 * state; capped at HistoryCore.MAX_LINES newest lines.
 * Secrets are redacted exactly like the server log before
 * anything reaches disk. Writes are async on one thread so
 * HTTP workers never block on history IO.
 */
public final class HistoryLog {

    private HistoryLog() { }

    private static final String FILE_NAME = "history-events.log";
    private static final long ROTATE_BYTES = 512 * 1024;

    private static final ExecutorService WRITER =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "history-log");
                t.setDaemon(true);
                return t;
            });

    private static File file(Context ctx) {
        return new File(ctx.getFilesDir(), FILE_NAME);
    }

    /** Record one event (async, never throws). */
    public static void record(Context ctx, String type,
                              String detail) {
        if (ctx == null || detail == null || detail.isEmpty()) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final String line = HistoryCore.format(
                System.currentTimeMillis(), type, detail);
        if (line.isEmpty()) return;
        try {
            WRITER.execute(() -> append(app, line));
        } catch (Throwable ignored) { }
    }

    private static synchronized void append(Context app,
                                            String line) {
        try {
            File f = file(app);
            String safe = SecureStore.redactAll(line);
            if (f.exists() && f.length() > ROTATE_BYTES) {
                List<String> kept = HistoryCore.prune(
                        readLines(app, HistoryCore.MAX_LINES));
                try (Writer w = new OutputStreamWriter(
                        new FileOutputStream(f, false),
                        StandardCharsets.UTF_8)) {
                    for (String l : kept) w.write(l + "\n");
                }
            }
            try (Writer w = new OutputStreamWriter(
                    new FileOutputStream(f, true),
                    StandardCharsets.UTF_8)) {
                w.write(safe + "\n");
            }
        } catch (Throwable ignored) {
            // History must never break serving or payments.
        }
    }

    /** Raw history lines, oldest first, capped. */
    public static synchronized List<String> readLines(
            Context ctx, int maxLines) {
        List<String> all = new ArrayList<>();
        try {
            File f = file(ctx);
            if (!f.isFile()) return all;
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(new FileInputStream(f),
                            StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (!line.trim().isEmpty()) all.add(line);
                }
            }
        } catch (Throwable ignored) { }
        if (all.size() > maxLines) {
            return new ArrayList<>(all.subList(
                    all.size() - maxLines, all.size()));
        }
        return all;
    }

    /** Newest-first human lines for the record page. */
    public static List<String> displayLines(Context ctx, int cap) {
        return HistoryCore.displayLines(
                readLines(ctx, HistoryCore.MAX_LINES), cap);
    }
}
