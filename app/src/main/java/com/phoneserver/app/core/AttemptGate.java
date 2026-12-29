package com.phoneserver.app.core;

import java.util.HashMap;
import java.util.Map;

/**
 * Small thread-safe gates: a per-key failure limiter for logins, and an
 * in-flight + recently-done dedupe for payment notifications.
 */
public final class AttemptGate {

    /** Fixed-window failure counter. */
    public static final class Limiter {
        private final long windowMs;
        private final Map<String, long[]> failures = new HashMap<>();

        public Limiter(long windowMs) { this.windowMs = windowMs; }

        public synchronized boolean blocked(String key, int max, long now) {
            long[] r = failures.get(key);
            return r != null && now - r[1] <= windowMs && r[0] >= max;
        }

        /** Count one attempt (success or failure) in the window. */
        public synchronized void hit(String key, long now) {
            fail(key, now);
        }

        /** Attempts counted in the current window for a key. */
        public synchronized int count(String key, long now) {
            long[] r = failures.get(key);
            return r == null || now - r[1] > windowMs ? 0 : (int) r[0];
        }

        public synchronized void fail(String key, long now) {
            if (failures.size() > 1000) {
                failures.values().removeIf(r -> now - r[1] > windowMs);
            }
            long[] r = failures.get(key);
            if (r == null || now - r[1] > windowMs) {
                failures.put(key, new long[]{1, now});
            } else {
                r[0]++;
            }
        }
    }

    /** Sliding-window dedupe that also covers requests still in progress. */
    public static final class Dedupe {
        private final long windowMs;
        private final Map<String, Long> done = new HashMap<>();
        private final java.util.Set<String> busy = new java.util.HashSet<>();

        public Dedupe(long windowMs) { this.windowMs = windowMs; }

        /** False: same key is running now or succeeded within the window. */
        public synchronized boolean begin(String key, long now) {
            done.values().removeIf(t -> now - t >= windowMs);
            if (done.containsKey(key)) return false;
            return busy.add(key);
        }

        /** processed=false leaves the key free so a re-post can retry. */
        public synchronized void end(String key, boolean processed, long now) {
            busy.remove(key);
            if (processed) done.put(key, now);
        }
    }
}
