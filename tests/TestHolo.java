import com.phoneserver.app.core.HoloCore;

import java.nio.file.Files;
import java.nio.file.Paths;

/** v4.2.8 holographic orbital core tests. */
public class TestHolo {
    static int passed, failed;

    static void check(String name, boolean ok) {
        if (ok) { passed++; }
        else { failed++; System.out.println("FAIL: " + name); }
    }

    static void run(HoloCore.Engine e, double seconds) {
        for (double t = 0; t < seconds; t += 1.0 / 60.0) {
            e.step(1.0 / 60.0);
        }
    }

    public static void main(String[] args) throws Exception {
        // Periods/directions per task sheet, never synchronised.
        check("periods in range",
                HoloCore.PERIODS[0] >= 6 && HoloCore.PERIODS[0] <= 9
                && HoloCore.PERIODS[1] >= 9
                && HoloCore.PERIODS[1] <= 13
                && HoloCore.PERIODS[2] >= 12
                && HoloCore.PERIODS[2] <= 16);
        check("directions differ",
                HoloCore.DIRECTIONS[0] != HoloCore.DIRECTIONS[1]);
        check("breath 3-4s", HoloCore.BREATH_PERIOD >= 3
                && HoloCore.BREATH_PERIOD <= 4);

        // First bind snaps: reopening page while running must
        // not replay a fake start-up.
        HoloCore.Engine e = new HoloCore.Engine();
        e.setState(HoloCore.RUNNING, false);
        check("first bind snaps to running",
                e.energy() == 1.0 && e.speed() == 1.0
                && e.ripple() == 1.0);

        // Running: angles advance, opposite directions.
        double a0 = e.angle(0), a1 = e.angle(1);
        run(e, 1.0);
        check("orbit0 advances", e.angle(0) > a0);
        check("orbit1 counter-rotates", e.angle(1) < a1);
        check("running stays animating", e.animating());

        // Stop: graceful deceleration, not a hard cut.
        e.setState(HoloCore.STOPPING, false);
        run(e, 0.3);
        check("stopping still moving after 0.3s", e.speed() > 0.3);
        check("stopping energy falling", e.energy() < 1.0);
        run(e, 2.0);
        check("stopped settles to rest",
                e.speed() == 0.0 && e.energy() == 0.0);
        e.setState(HoloCore.STOPPED, false);
        check("stopped needs no frames", !e.animating());
        double rest = e.angle(0);
        run(e, 1.0);
        check("stopped angle frozen", e.angle(0) == rest);

        // Start: wake ripple + acceleration, then full running.
        e.setState(HoloCore.STARTING, false);
        check("starting fires ripple", e.ripple() == 0.0);
        run(e, 0.5);
        check("starting accelerating",
                e.speed() > 0.1 && e.speed() < 0.6);
        e.setState(HoloCore.RUNNING, false);
        run(e, 2.5);
        check("running full energy/speed",
                e.energy() == 1.0 && e.speed() == 1.0
                && e.ripple() == 1.0);

        // Failed start: error is still, never running speed.
        HoloCore.Engine f = new HoloCore.Engine();
        f.setState(HoloCore.STOPPED, false);
        f.setState(HoloCore.STARTING, false);
        run(f, 0.8);
        f.setState(HoloCore.ERROR, false);
        run(f, 2.0);
        check("error speed zero", f.speed() == 0.0);
        check("error dim energy", f.energy() > 0
                && f.energy() < 0.5);

        // Rapid toggling: no jump, bounded values.
        HoloCore.Engine g = new HoloCore.Engine();
        g.setState(HoloCore.STOPPED, false);
        for (int i = 0; i < 20; i++) {
            g.setState(i % 2 == 0 ? HoloCore.STARTING
                    : HoloCore.STOPPING, false);
            run(g, 0.2);
            check("toggle bounded " + i, g.energy() >= 0
                    && g.energy() <= 1 && g.speed() >= 0
                    && g.speed() <= 1);
        }

        // Reduced motion snaps static.
        HoloCore.Engine r = new HoloCore.Engine();
        r.setState(HoloCore.RUNNING, true);
        check("reduced motion static running frame",
                r.energy() == 1.0 && r.ripple() == 1.0);

        // Wiring: view + service phase + manifest version.
        String ui = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/com/phoneserver/app/UiKit.java")),
                "UTF-8");
        check("view uses HoloCore engine",
                ui.contains("HoloCore.Engine")
                && ui.contains("postInvalidateOnAnimation")
                && ui.contains("onDetachedFromWindow")
                && ui.contains("STATE_STARTING")
                && ui.contains("STATE_STOPPING"));
        String svc = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/com/phoneserver/app"
                + "/ServerService.java")), "UTF-8");
        check("service exposes real phases",
                svc.contains("isStarting()")
                && svc.contains("isStopping()"));
        String manifest = new String(Files.readAllBytes(
                Paths.get("app/src/main/AndroidManifest.xml")),
                "UTF-8");
        check("version 6.4.2/116",
                manifest.contains(
                        "android:versionName=\"6.4.2\"")
                && manifest.contains(
                        "android:versionCode=\"116\""));

        System.out.println("TestHolo: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
