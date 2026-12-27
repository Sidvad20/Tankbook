package com.tankbook.car.obd;

import java.io.IOException;

/**
 * Talks to one connected adapter. While the car is off it only asks the adapter for the battery voltage, which
 * doesn't touch the car, and tries the engine computer again once the voltage says the engine is running.
 */
public final class CarSession {
    /** After connecting, try the engine computer for this long whatever the voltage: someone just got in. */
    static final long EAGER_MS = 3 * 60_000L;
    static final double CHARGING = 13.1;

    private final Link link;
    private final TripLogger trips;

    public volatile boolean car;
    public volatile Double volts, speed, rpm, coolant, boost;
    public volatile String adapter = "";

    private final long connectedAt;
    private long carLostAt;
    private boolean eagerDone;
    private int misses, round;
    private boolean ready;
    private final boolean[] has = new boolean[256];
    private Double baro;

    public CarSession(Link link, TripLogger trips, long now) {
        this.link = link;
        this.trips = trips;
        connectedAt = now;
        carLostAt = now;
    }

    /** How long the car has been silent. */
    public long idleFor(long now) { return car ? 0 : now - carLostAt; }

    private String ask(String cmd, int timeout) throws IOException {
        if (!Elm.allowed(cmd)) throw new IllegalArgumentException("Not a read: " + cmd);
        return link.ask(cmd, timeout);
    }

    private int[] pid(int pid, int count) throws IOException {
        return Elm.bytes(ask(String.format("01%02X", pid), 1500), pid, count);
    }

    /** One round of questions. Returns how long to wait before the next. {@code clock} gives the time after each answer. */
    public long step(java.util.function.LongSupplier clock) throws IOException {
        if (!ready) {
            adapter = ask("ATZ", 4000).replaceAll("[\\r\\n>]+", " ").trim();
            for (String c : new String[] {"ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0"}) ask(c, 2000);
            ready = true;
        }
        return car ? drive(clock) : wait(clock);
    }

    private long wait(java.util.function.LongSupplier clock) throws IOException {
        volts = Elm.volts(ask("ATRV", 2000));
        long now = clock.getAsLong();
        trips.quiet(now);
        boolean eager = !eagerDone && now - connectedAt < EAGER_MS;
        if (eager || (volts != null && volts >= CHARGING)) {
            int[] b = Elm.bytes(ask("0100", 8000), 0, 4);
            if (b != null) {
                java.util.Arrays.fill(has, false);
                supported(0, b);
                for (int base = 0x20; base <= 0x40 && has[base]; base += 0x20) {
                    int[] more = pid(base, 4);
                    if (more == null) break;
                    supported(base, more);
                }
                car = true;
                eagerDone = true;
                misses = 0;
                round = 0;
                int[] air = has[0x33] ? pid(0x33, 1) : null;
                baro = air != null ? (double) air[0] : 101.0;
                return 0;
            }
            return 5000;
        }
        // Someone may be about to drive off, so look often at first and rarely once the car is parked up.
        return now - carLostAt < 10 * 60_000L ? 5000 : 30_000;
    }

    private void supported(int base, int[] b) {
        for (int i = 0; i < 32; i++) if ((b[i / 8] >> (7 - i % 8) & 1) == 1) has[base + 1 + i] = true;
    }

    private long drive(java.util.function.LongSupplier clock) throws IOException {
        int[] r = pid(0x0C, 2), s = pid(0x0D, 1);
        long now = clock.getAsLong();
        rpm = r == null ? null : (r[0] * 256 + r[1]) / 4.0;
        speed = s == null ? null : (double) s[0];
        if (r == null && s == null) {
            trips.quiet(now);
            if (++misses >= 3) {
                car = false;
                carLostAt = now;
                speed = rpm = coolant = boost = null;
            }
            return 500;
        }
        misses = 0;
        Double grams = null;
        if (has[0x10]) {
            int[] m = pid(0x10, 2);
            // The injectors are shut when the engine isn't turning.
            if (m != null) grams = rpm != null && rpm < 300 ? 0.0 : (m[0] * 256 + m[1]) / 100.0 / 13.5;
        }
        trips.reading(now, speed, rpm, grams);
        if (round % 4 == 0 && has[0x0B]) {
            int[] m = pid(0x0B, 1);
            boost = m == null ? null : (m[0] - baro) / 100.0;
        }
        if (round % 20 == 0) {
            if (has[0x05]) {
                int[] c = pid(0x05, 1);
                if (c != null) { coolant = (double) (c[0] - 40); trips.coolant(c[0] - 40); }
            }
            if (has[0x31]) {
                int[] d = pid(0x31, 2);
                if (d != null) trips.carKm(d[0] * 256 + d[1]);
            }
            volts = Elm.volts(ask("ATRV", 2000));
        }
        round++;
        boolean still = rpm != null && rpm < 300 && (speed == null || speed < 1);
        return still ? 1500 : 400;
    }
}
