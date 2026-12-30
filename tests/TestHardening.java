import com.phoneserver.app.core.PayWatchCore;

/** Dependency-free regression tests for payment amount parsing hardening. */
public final class TestHardening {
    private static int passed;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        passed++;
    }

    public static void main(String[] args) {
        check(PayWatchCore.parseCents("0.01") == 1, "one fen");
        check(PayWatchCore.parse(PayWatchCore.PKG_WECHAT,
                "微信收款助手", "收款到账 0.01 已存入零钱") != null
                && PayWatchCore.parse(PayWatchCore.PKG_WECHAT,
                "微信收款助手", "收款到账 0.01 已存入零钱")
                .amountCents == 1, "v5.1.1 no-marker amount");
        check(PayWatchCore.parse(PayWatchCore.PKG_ALIPAY,
                "支付宝", "收钱码收款 ¥10.03") != null,
                "alipay receipt still parses");
        check(PayWatchCore.parse(PayWatchCore.PKG_WECHAT,
                "微信支付", "支付成功 ¥10.03") == null,
                "spending still excluded");
        check(PayWatchCore.parseCents("10") == 1000, "whole yuan");
        check(PayWatchCore.parseCents("10.5") == 1050, "single decimal");
        check(PayWatchCore.parseCents("1,234.56") == 123456, "grouped amount");
        check(PayWatchCore.parseCents(".01") == 1, "fraction-only amount");
        check(PayWatchCore.parseCents("92233720368547759") == -1,
                "multiply overflow rejected");
        check(PayWatchCore.parseCents("92233720368547758.08") == -1,
                "add overflow rejected");
        check(PayWatchCore.parseCents("999999999999999999999") == -1,
                "long parse overflow rejected");
        check(PayWatchCore.parseCents("1.2.3") == -1, "multiple decimals rejected");
        check(PayWatchCore.parseCents("1.-2") == -1, "signed fraction rejected");
        check(PayWatchCore.parseCents("-1") == -1, "negative amount rejected");
        check(PayWatchCore.parseCents("1.234") == -1, "third decimal rejected");
        check(PayWatchCore.parseCents(null) == -1, "null rejected");
        PayWatchCore.Receipt receipt = new PayWatchCore.Receipt(
                PayWatchCore.CHANNEL_WECHAT, 1);
        check(PayWatchCore.dedupeKey(receipt, 1000, 0).contains("|1000"),
                "zero window does not divide by zero");
        check(PayWatchCore.dedupeKey(receipt, 1000, -10).contains("|1000"),
                "negative window does not divide by zero");
        com.phoneserver.app.core.AttemptGate.Limiter lim =
                new com.phoneserver.app.core.AttemptGate.Limiter(1000);
        lim.fail("a", 0);
        lim.fail("a", 1);
        check(lim.blocked("a", 2, 2), "limit reached");
        check(!lim.blocked("b", 2, 2), "other key free");
        check(!lim.blocked("a", 2, 2000), "window expires");
        com.phoneserver.app.core.AttemptGate.Dedupe d =
                new com.phoneserver.app.core.AttemptGate.Dedupe(90);
        check(d.begin("k", 0), "first accepted");
        check(!d.begin("k", 1), "in-flight duplicate rejected");
        d.end("k", false, 2);
        check(d.begin("k", 3), "failed callback retryable");
        d.end("k", true, 89);
        check(!d.begin("k", 91), "no bucket-boundary escape");
        check(d.begin("k", 179), "window expires");

        System.out.println("TestHardening: " + passed + " assertions passed");
    }
}
