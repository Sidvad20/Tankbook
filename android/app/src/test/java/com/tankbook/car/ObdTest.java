package com.tankbook.car;

import static org.junit.Assert.*;

import com.tankbook.car.obd.*;
import java.io.IOException;
import java.util.*;
import org.junit.Test;

public class ObdTest {
    /** A pretend car and adapter: time moves on 60 ms for every question. */
    static class Sim implements Link {
        long now = 1_000_000_000L;
        boolean ignition, engine, maf = true;
        double kmh, metres;
        int carKm = 5000;
        List<String> asked = new ArrayList<>();
        void pass(long ms) { now += ms; metres += kmh / 3.6 * ms / 1000; }
        public String ask(String c, int t) throws IOException {
            asked.add(c);
            pass(60);
            if (c.equals("ATZ")) return "\r\rELM327 v2.3\r\r>";
            if (c.equals("ATRV")) return (engine ? "14.1V" : "12.5V") + "\r\r>";
            if (c.startsWith("AT")) return "OK\r\r>";
            if (!ignition) { pass(1000); return c.equals("0100") ? "SEARCHING...\rUNABLE TO CONNECT\r\r>" : "NO DATA\r\r>"; }
            switch (c) {
                case "0100": return "SEARCHING...\r4100" + (maf ? "BE3FA813" : "BE3EA813") + "\r4100" + "80000001" + "\r\r>";
                case "0120": return "41208005A001\r\r>".replace("8005A001", "0000A001");
                case "0140": return "NO DATA\r\r>";
                case "010C": { int v = (engine ? 1800 : 0) * 4; return String.format("410C%04X\r\r>", v); }
                case "010D": return String.format("410D%02X\r\r>", (int) Math.round(kmh));
                case "0110": return String.format("4110%04X\r\r>", (int) (engine ? 1350 : 0)); // 13.5 g/s air = 1 g/s fuel
                case "0105": return "410582\r\r>";
                case "010B": return "410BA5\r\r>";
                case "0131": return String.format("4131%04X\r\r>", carKm + (int) (metres / 1000));
                case "0133": return "413364\r\r>";
            }
            return "NO DATA\r\r>";
        }
    }

    static void run(Sim s, CarSession c, long ms) throws IOException {
        long end = s.now + ms;
        while (s.now < end) s.pass(Math.max(1, c.step(() -> s.now)));
    }

    @Test public void recordsADrive() throws IOException {
        List<Trip> got = new ArrayList<>();
        Sim s = new Sim();
        CarSession c = new CarSession(s, new TripLogger(got::add), s.now);
        run(s, c, 20_000);
        assertFalse(c.car);
        s.ignition = s.engine = true;
        run(s, c, 30_000);
        assertTrue(c.car);
        s.kmh = 60; run(s, c, 20 * 60_000);
        s.kmh = 0; s.engine = false; run(s, c, 90_000);      // stop-start at a signal: still the same drive
        s.engine = true; s.kmh = 36; run(s, c, 10 * 60_000);
        assertEquals(90, c.coolant, 0); assertEquals(0.65, c.boost, 0.01);
        s.kmh = 0; s.engine = false; s.ignition = false; run(s, c, 6 * 60_000);
        assertEquals(1, got.size());
        Trip t = got.get(0);
        assertEquals(s.metres / 1000, t.distance(), 0.15);
        assertEquals(60, t.top, 0);
        assertEquals(32, t.minutes(), 1);
        assertNotNull(t.litres());
        assertEquals(30.5 * 60 / 755, t.litres(), 0.1);
        for (String q : s.asked) assertTrue(q, Elm.allowed(q));
    }

    @Test public void parkedCarIsLeftAlone() throws IOException {
        Sim s = new Sim();
        CarSession c = new CarSession(s, new TripLogger(t -> fail()), s.now);
        run(s, c, 4 * 60_000);
        s.asked.clear();
        run(s, c, 3600_000);
        assertEquals(Collections.singleton("ATRV"), new HashSet<>(s.asked));
        assertTrue(s.asked.size() < 200);
        s.ignition = s.engine = true;
        run(s, c, 40_000);
        assertTrue(c.car);
    }

    @Test public void droppedLinkUsesTheCarsCounter() throws IOException {
        List<Trip> got = new ArrayList<>();
        TripLogger log = new TripLogger(got::add);
        Sim s = new Sim();
        s.ignition = s.engine = true; s.kmh = 60;
        run(s, new CarSession(s, log, s.now), 10 * 60_000);
        s.pass(3 * 60_000);                                    // three minutes with no Bluetooth
        CarSession again = new CarSession(s, log, s.now);
        run(s, again, 10 * 60_000);
        s.ignition = s.engine = false; s.kmh = 0;
        run(s, again, 6 * 60_000);
        assertEquals(1, got.size());
        assertEquals(s.metres / 1000, got.get(0).distance(), 1.2);
        assertNull(got.get(0).litres());                       // no made-up fuel figure
    }

    @Test public void shortHopsAndTwoDrives() {
        List<Trip> got = new ArrayList<>();
        TripLogger l = new TripLogger(got::add);
        long t = 0;
        for (int d = 0; d < 2; d++) {
            for (int i = 0; i < 600; i++) l.reading(t += 1000, 50.0, 2000.0, null);
            l.quiet(t += 300_000);
        }
        for (int i = 0; i < 20; i++) l.reading(t += 1000, 10.0, 900.0, null); // moved in the car park
        l.quiet(t += 300_000);
        assertEquals(2, got.size());
        assertEquals(50 / 6.0, got.get(1).distance(), 0.05);
        assertNull(got.get(0).litres());
    }

    @Test public void survivesARestart() {
        Trip t = new Trip(); t.start = 5; t.lastRun = 65_000; t.km = 1.25; t.top = 80; t.carStart = 7; t.carNow = 8;
        Trip b = Trip.parse(t.line());
        assertEquals(t.line(), b.line());
        assertNull(Trip.parse("junk")); assertNull(Trip.parse(""));
    }

    @Test public void readsOnly() {
        for (String c : new String[] {"04", "03", "2E1234", "2F", "3101", "1003", "2701", "ATMA", "ATSH7E0", "0100\r04", "ATPP"}) assertFalse(c, Elm.allowed(c));
        assertArrayEquals(new int[] {0x1A, 0xF8}, Elm.bytes("41 0C 1A F8 \r\r>", 0x0C, 2));
        assertArrayEquals(new int[] {0x3C}, Elm.bytes("410D3C\r410D3C\r>", 0x0D, 1));
        assertNull(Elm.bytes("NO DATA\r>", 0x0D, 1)); assertNull(Elm.bytes("410D\r>", 0x0D, 1)); assertNull(Elm.bytes("7F0112\r>", 0x0C, 2));
        assertEquals(12.4, Elm.volts("12.4V\r\r>"), 0); assertNull(Elm.volts("?\r>"));
    }
}
