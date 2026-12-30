package com.phoneserver.app.core;

/**
 * v4.2.8 holographic orbital core: pure state/kinematics logic
 * for the workbench server visual. No Android types, so the
 * state machine is unit-testable on the desktop JVM.
 *
 * One energy value (0..1, brightness) and one speed factor
 * (0..1, orbit angular velocity) ease toward per-state targets,
 * which is what makes start = wake-up acceleration and stop =
 * graceful deceleration instead of a hard cut. Orbit angles only
 * ever integrate forward from the current speed, so direction is
 * preserved through every transition and loops never jump.
 */
public final class HoloCore {

    public static final int STOPPED = 0;
    public static final int RUNNING = 1;
    public static final int ERROR = 2;
    public static final int CONNECTING = 3;
    public static final int STARTING = 4;
    public static final int STOPPING = 5;

    /** Orbit periods in seconds (task sheet: 6-9 / 9-13 / 12-16). */
    public static final double[] PERIODS = {7.5, 11.0, 14.0};
    /** Orbit directions: never all the same way. */
    public static final double[] DIRECTIONS = {1.0, -1.0, 1.0};
    /** Icon breathing period (task sheet: 3-4s). */
    public static final double BREATH_PERIOD = 3.5;
    /** Wake-up ripple duration (start total 1.5-2.5s). */
    public static final double RIPPLE_SECONDS = 1.6;

    private HoloCore() { }

    public static double targetEnergy(int state) {
        switch (state) {
            case RUNNING:
            case CONNECTING:
                return 1.0;
            case STARTING:
                return 0.85;
            case ERROR:
                return 0.35;
            default: // STOPPING, STOPPED
                return 0.0;
        }
    }

    public static double targetSpeed(int state) {
        switch (state) {
            case RUNNING:
            case CONNECTING:
                return 1.0;
            case STARTING:
                return 0.6;
            default: // STOPPING decelerates to 0, ERROR/STOPPED still
                return 0.0;
        }
    }

    /** Mutable animation engine; one instance per visual. */
    public static final class Engine {
        private int state = STOPPED;
        private boolean primed;
        private double energy;
        private double speed;
        private double ripple = 1.0;
        private double breathPhase;
        private double netFactor=1.0, netTarget=1.0, radarPhase;
        private boolean netConnected=true;
        private final double[] angles = {0.6, 2.4, 4.2};

        public int state() { return state; }
        public double energy() { return energy; }
        public double speed() { return speed; }
        public double ripple() { return ripple; }
        public double angle(int orbit) { return angles[orbit]; }
        public double netFactor(){return netFactor;}
        public double radar(){return radarPhase;}
        public boolean netConnected(){return netConnected;}
        /** v6.2: real public-network probe -> animation factor.
         * Latency is not throughput: only orbit speed/brightness
         * follow it, smoothly. <=300ms fast 1.35, <=900 normal 1,
         * >900 slow 0.45, disconnected 0.12 (particles fade). */
        public static double netTargetFor(boolean connected,long latencyMs){
            if(!connected) return 0.12;
            if(latencyMs<0) return 0.8;
            if(latencyMs<=300) return 1.35;
            if(latencyMs<=900) return 1.0;
            if(latencyMs<=2000) return 0.6;
            return 0.45;
        }
        public void setNetwork(boolean connected,long latencyMs){
            netConnected=connected;
            netTarget=netTargetFor(connected,latencyMs);
        }

        /** -1..1 breathing, scaled by energy by the caller. */
        public double breath() {
            return Math.sin(breathPhase * Math.PI * 2.0);
        }

        /** True while frames are still needed. */
        public boolean animating() {
            return targetSpeed(state) > 0 || speed > 0.003
                    || Math.abs(energy - targetEnergy(state)) > 0.003
                    || ripple < 1.0 || Math.abs(netFactor-netTarget)>0.003
                    || (state==RUNNING||state==CONNECTING);
        }

        /**
         * Bind to the real server state. The first bind snaps to
         * the target (reopening the page must not replay a fake
         * start-up); later binds ease. Entering STARTING (or
         * RUNNING straight from rest, if the starting tick was
         * missed) fires the wake-up ripple once.
         */
        public void setState(int newState, boolean reducedMotion) {
            if (primed && newState == state) return;
            boolean fromRest = energy < 0.05 && speed < 0.05;
            state = newState;
            if (!primed || reducedMotion) {
                primed = true;
                energy = targetEnergy(state);
                speed = targetSpeed(state);
                ripple = 1.0;
                return;
            }
            if ((state == STARTING || state == RUNNING
                    || state == CONNECTING) && fromRest) {
                ripple = 0.0;
            }
        }

        /** Advance by dt seconds (clamped by the caller). */
        public void step(double dt) {
            if (dt <= 0) return;
            if (dt > 0.05) dt = 0.05;
            energy = approach(energy, targetEnergy(state),
                    dt / (targetEnergy(state) > energy ? 1.8 : 1.6));
            netFactor = approach(netFactor, netTarget, dt/1.2);
            radarPhase=(radarPhase+dt*0.25*Math.max(0.2,netFactor))%1.0;
            speed = approach(speed, targetSpeed(state),
                    dt / (targetSpeed(state) > speed ? 2.0 : 1.5));
            for (int i = 0; i < angles.length; i++) {
                angles[i] += DIRECTIONS[i] * speed * netFactor
                        * (Math.PI * 2.0 / PERIODS[i]) * dt;
                if (angles[i] > Math.PI * 200.0
                        || angles[i] < -Math.PI * 200.0) {
                    angles[i] %= Math.PI * 2.0;
                }
            }
            breathPhase = (breathPhase + dt / BREATH_PERIOD) % 1.0;
            if (ripple < 1.0) {
                ripple = Math.min(1.0, ripple + dt / RIPPLE_SECONDS);
            }
        }

        private static double approach(double v, double target,
                                       double maxDelta) {
            if (v < target) return Math.min(target, v + maxDelta);
            return Math.max(target, v - maxDelta);
        }
    }
}
