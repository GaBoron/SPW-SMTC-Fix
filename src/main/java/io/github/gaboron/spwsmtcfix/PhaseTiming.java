package io.github.gaboron.spwsmtcfix;

import java.util.StringJoiner;
import java.util.logging.Level;
import java.util.logging.Logger;

/** One optional FINE record per lifecycle operation, with consecutive phase durations. */
final class PhaseTiming {
    private static final Logger LOG = Logger.getLogger("SPW SMTC Fix");
    private final StringJoiner phases = LOG.isLoggable(Level.FINE) ? new StringJoiner(" ") : null;
    private long last = phases == null ? 0 : System.nanoTime();

    void mark(String name) {
        if (phases == null) return;
        long now = System.nanoTime();
        phases.add(name + "=" + (now - last));
        last = System.nanoTime();
    }

    void report(String operation) {
        if (phases != null) LOG.fine(operation + " ns " + phases);
    }
}
