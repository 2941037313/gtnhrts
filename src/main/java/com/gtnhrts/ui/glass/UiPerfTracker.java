package com.gtnhrts.ui.glass;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight, zero-spam first-open performance telemetry logger for UI screens, modals, and routes.
 *
 * <p>Emits strictly ONE {@code INFO} line per target per client session in the standardized format:
 * {@code [GTNH-RTS][Perf] firstOpen target=<name> initMs=<x> frameMs=<y>}.</p>
 */
public final class UiPerfTracker {

    private static final Logger LOG = LogManager.getLogger("gtnhrts");
    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();

    private UiPerfTracker() {}

    /** Fast O(1) check so hot render loops skip nanoTime sampling after a target's first open is recorded. */
    public static boolean hasLogged(String target) {
        return target != null && LOGGED.contains(target);
    }

    /**
     * Records and logs the first open/render latency of {@code target} exactly once.
     *
     * @return {@code true} if this call emitted the first-open log line; {@code false} if already logged
     */
    public static boolean recordFirstOpen(String target, long initNanos, long frameNanos) {
        if (target == null || target.isEmpty() || !LOGGED.add(target)) {
            return false;
        }
        double initMs = Math.max(0L, initNanos) / 1_000_000.0;
        double frameMs = Math.max(0L, frameNanos) / 1_000_000.0;
        LOG.info(String.format(Locale.ROOT,
                "[GTNH-RTS][Perf] firstOpen target=%s initMs=%.2f frameMs=%.2f",
                target, initMs, frameMs));
        return true;
    }

    /** Clears recorded targets (strictly for headless unit tests). */
    public static void resetForTest() {
        LOGGED.clear();
    }
}
