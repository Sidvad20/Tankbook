package com.tankbook.car.obd;

import java.util.Locale;

/** One drive, while it's being recorded and after. Saved as one line of text so a restart doesn't lose it. */
public final class Trip {
    public long start, lastRun;
    public double km, fuelGrams, top;
    public long movingMs;
    /** The car's own whole-kilometre counter at the start and now, or -1. */
    public int carStart = -1, carNow = -1;
    public int coolantMax = -100;
    /** Milliseconds of driving with no fuel reading; a fuel figure with holes in it isn't shown. */
    public long fuelGapMs;

    /** Distance: the speed reading added up, or the car's own counter when the link dropped for part of the drive. */
    public double distance() {
        int car = carStart >= 0 && carNow >= carStart ? carNow - carStart : -1;
        // The counter only moves in whole km, so it can be 1 km out.
        return car - km > 1.5 && car < 3000 ? car : km;
    }

    public int minutes() { return (int) Math.max(1, Math.round((lastRun - start) / 60000.0)); }

    /**
     * Litres, estimated from the air the engine drew in. E20 petrol: 13.5 parts air to one of fuel by weight,
     * about 755 g a litre. Null when the car doesn't report air flow or too much of the drive is missing.
     */
    public Double litres() {
        if (fuelGrams <= 0 || fuelGapMs > (lastRun - start) / 20 || Math.abs(distance() - km) > 0.01) return null;
        return fuelGrams / 755.0;
    }

    public String line() {
        return String.format(Locale.US, "1;%d;%d;%.4f;%.2f;%.1f;%d;%d;%d;%d;%d", start, lastRun, km, fuelGrams, top,
            movingMs, carStart, carNow, coolantMax, fuelGapMs);
    }

    public static Trip parse(String line) {
        try {
            String[] p = line.split(";");
            if (p.length != 11 || !p[0].equals("1")) return null;
            Trip t = new Trip();
            t.start = Long.parseLong(p[1]); t.lastRun = Long.parseLong(p[2]);
            t.km = Double.parseDouble(p[3]); t.fuelGrams = Double.parseDouble(p[4]); t.top = Double.parseDouble(p[5]);
            t.movingMs = Long.parseLong(p[6]); t.carStart = Integer.parseInt(p[7]); t.carNow = Integer.parseInt(p[8]);
            t.coolantMax = Integer.parseInt(p[9]); t.fuelGapMs = Long.parseLong(p[10]);
            return t;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
