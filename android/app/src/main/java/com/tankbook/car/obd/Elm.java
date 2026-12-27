package com.tankbook.car.obd;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What may be sent to the adapter, and how its replies are read. */
public final class Elm {
    private Elm() {}

    /** Adapter settings, and mode 01 (live data), which can only read. Nothing else ever reaches the car. */
    private static final Pattern ALLOWED =
        Pattern.compile("AT(Z|E0|L0|S0|H0|SP0|AT1|RV|I)|01[0-9A-F]{2}");

    public static boolean allowed(String command) {
        return ALLOWED.matcher(command).matches();
    }

    /** The data bytes of a mode 01 reply, or null when the car didn't answer with at least {@code count} bytes. */
    public static int[] bytes(String reply, int pid, int count) {
        if (reply == null) return null;
        String head = String.format("41%02X", pid);
        for (String raw : reply.toUpperCase().split("[\\r\\n>]+")) {
            String line = raw.replaceAll("[^0-9A-Z.]", "");
            int at = line.indexOf(head);
            // "SEARCHING..." can sit in front of the first answer.
            if (at < 0 || (at > 0 && !line.startsWith("SEARCHING"))) continue;
            String hex = line.substring(at + 4);
            if (hex.length() < count * 2) continue;
            int[] out = new int[count];
            try {
                for (int i = 0; i < count; i++) out[i] = Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            } catch (NumberFormatException e) {
                continue;
            }
            return out;
        }
        return null;
    }

    private static final Pattern VOLTS = Pattern.compile("(\\d{1,2}\\.\\d{1,2})\\s*V?");

    /** "12.4V" from ATRV, or null. */
    public static Double volts(String reply) {
        if (reply == null) return null;
        Matcher m = VOLTS.matcher(reply);
        if (!m.find()) return null;
        double v = Double.parseDouble(m.group(1));
        return v > 5 && v < 18 ? v : null;
    }
}
