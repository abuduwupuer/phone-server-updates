import com.phoneserver.app.core.AttemptGate;

/**
 * Dependency-free regression tests for the remaining hardening
 * logic (attempt limiting / in-flight dedupe). v6.0.0 removed
 * the payment system, so its parsing tests are gone; this file
 * now covers only the pure-server AttemptGate.
 */
public final class TestHardening {
    private static int passed;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        passed++;
    }

    public static void main(String[] args) {
        AttemptGate.Limiter lim = new AttemptGate.Limiter(1000);
        lim.fail("a", 0);
        lim.fail("a", 1);
        check(lim.blocked("a", 2, 2), "limit reached");
        check(!lim.blocked("b", 2, 2), "other key free");
        check(!lim.blocked("a", 2, 2000), "window expires");
        AttemptGate.Dedupe d = new AttemptGate.Dedupe(90);
        check(d.begin("k", 0), "first accepted");
        check(!d.begin("k", 1), "in-flight duplicate rejected");
        d.end("k", false, 2);
        check(d.begin("k", 3), "failed attempt retryable");
        d.end("k", true, 89);
        check(!d.begin("k", 91), "no bucket-boundary escape");
        check(d.begin("k", 179), "window expires");

        System.out.println("TestHardening: " + passed + " assertions passed");
    }
}
