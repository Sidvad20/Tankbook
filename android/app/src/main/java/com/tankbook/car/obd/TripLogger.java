package com.tankbook.car.obd;

/** Turns readings into drives: starts one when the engine runs, ends it when the engine has been off for a while. */
public final class TripLogger {
    /** Long enough for a fuel stop or a long signal with the engine stopped. */
    static final long END_AFTER_MS = 4 * 60_000L;
    /** Longer silences than this aren't filled in by joining the two speeds. */
    static final long MAX_GAP_MS = 10_000L;
    static final double MIN_KM = 0.3;

    public interface Done { void trip(Trip t); }

    private final Done done;
    private Trip trip;
    private long lastAt = -1, fuelAt = -1;
    private double lastSpeed, lastGrams;

    public TripLogger(Done done) { this.done = done; }

    public Trip current() { return trip; }

    /** Carries on a drive that was being recorded when the app was stopped. */
    public void resume(Trip t) { trip = t; lastAt = -1; fuelAt = -1; }

    /** One set of readings; anything the car didn't answer is null. {@code gramsPerSec} is fuel. */
    public void reading(long now, Double speed, Double rpm, Double gramsPerSec) {
        if (now < 0 || (speed == null && rpm == null)) { quiet(now); return; }
        quiet(now);
        boolean running = (rpm != null && rpm >= 400) || (speed != null && speed >= 1);
        if (trip == null) {
            if (!running) return;
            trip = new Trip();
            trip.start = trip.lastRun = now;
            lastAt = -1;
            fuelAt = -1;
        }
        if (speed != null) {
            if (lastAt >= 0 && now > lastAt && now - lastAt <= MAX_GAP_MS) {
                trip.km += (speed + lastSpeed) / 2 * (now - lastAt) / 3_600_000.0;
                if (speed >= 1 || lastSpeed >= 1) trip.movingMs += now - lastAt;
            }
            lastAt = now;
            lastSpeed = speed;
            if (speed > trip.top) trip.top = speed;
        }
        if (gramsPerSec != null) {
            if (fuelAt >= 0 && now - fuelAt <= MAX_GAP_MS) trip.fuelGrams += (gramsPerSec + lastGrams) / 2 * (now - fuelAt) / 1000.0;
            else trip.fuelGapMs += now - (fuelAt >= 0 ? fuelAt : trip.start);
            fuelAt = now;
            lastGrams = gramsPerSec;
        }
        if (running) trip.lastRun = now;
    }

    /** The car's own distance counter (PID 31), whole km since its codes were last cleared. */
    public void carKm(int km) {
        if (trip == null) return;
        // Cleared or rolled over mid-drive: no use for this drive.
        if (trip.carStart >= 0 && km < trip.carNow) { trip.carStart = -1; trip.carNow = -1; return; }
        if (trip.carStart < 0) trip.carStart = km;
        trip.carNow = km;
    }

    public void coolant(int c) { if (trip != null && c > trip.coolantMax) trip.coolantMax = c; }

    /** Nothing heard from the car. Ends the drive once the engine has been off long enough. */
    public void quiet(long now) {
        if (trip == null || now - trip.lastRun < END_AFTER_MS) return;
        Trip t = trip;
        trip = null;
        lastAt = -1;
        if (t.distance() >= MIN_KM) done.trip(t);
    }
}
