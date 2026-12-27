package com.tankbook.car.obd;

import java.io.IOException;

/** A line to an ELM327-compatible adapter. */
public interface Link {
    /** Sends one command and returns everything up to the adapter's prompt. Throws when the adapter is gone. */
    String ask(String command, int timeoutMs) throws IOException;
}
