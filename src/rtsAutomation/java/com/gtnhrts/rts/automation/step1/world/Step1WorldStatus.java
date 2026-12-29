package com.gtnhrts.rts.automation.step1.world;

/**
 * Bounded, stable user-facing status vocabulary for the W2 world observation. Codes describe the
 * world/scan state only; per-target details live in {@code StorageCatalogEntry.reasonKey} and the
 * existing {@code RTS-INT-*}/{@code RTS-RES-*} diagnostic codes.
 *
 * <ul>
 *   <li>{@link #NOT_SCANNED}: no successful refresh yet, or the service was disposed. Never report
 *       this as "nothing nearby".</li>
 *   <li>{@link #UNLOADED}: the last scan was partial (unloaded chunks / unreadable blocks /
 *       truncated discovery candidate budget); the snapshot holds only loaded facts and is not
 *       complete.</li>
 *   <li>{@link #NOT_REACHABLE}: at least one discovered target (storage or block station) has no
 *       locally reachable clickable target (blocked, too far, replaced, or unloaded).</li>
 *   <li>{@link #UNKNOWN}: refresh failed or the world is unavailable; the snapshot is empty.</li>
 *   <li>{@link #LIMIT}: a bounded scan/verification limit was hit; facts beyond it were not
 *       verified.</li>
 * </ul>
 *
 * <p>Unclassified/unsupported storage entries are not a world-level status; they stay in the
 * catalog with {@code reachable=false} and a {@code RTS-RES-003} reason key so an unknown drawer
 * never invalidates an otherwise complete observation.
 */
public final class Step1WorldStatus {

    /** No successful scan yet (or disposed): not scanned. */
    public static final String NOT_SCANNED = "RTS-WORLD-001";
    /** Partial scan due to unloaded chunks / unreadable blocks / candidate budget: unloaded. */
    public static final String UNLOADED = "RTS-WORLD-002";
    /** A discovered target cannot currently be reached/clicked locally. */
    public static final String NOT_REACHABLE = "RTS-WORLD-003";
    /** Refresh failed or the world/player is unavailable: unknown, never "empty". */
    public static final String UNKNOWN = "RTS-WORLD-004";
    /** A bounded station/standing verification limit was reached. */
    public static final String LIMIT = "RTS-WORLD-005";

    private Step1WorldStatus() {
    }
}
