package com.gtnhrts.rts.autocore.production.ae2;

import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.Locale;
import java.util.Objects;

/**
 * Pure empty-network/access gate. Only a fresh, fully-synchronized, stable CONFIRMED AE2 terminal
 * snapshot may confirm empty stock. Missing, stale, ambiguous, unconfirmed or other-source facts
 * are UNKNOWN (never zero). Permission/range fail with 018; power/access-point fail with 019.
 */
public final class Ae2NetworkGate {
    public static final long SYNC_STABLE_TICKS = 16L;
    public static final long SYNC_MIN_TICKS = 25L;
    public static final String NETWORK_UNKNOWN = "RTS-EXEC-017";
    public static final String PERMISSION_DENIED = "RTS-EXEC-018";
    public static final String STORAGE_UNAVAILABLE = "RTS-EXEC-019";
    public static final String WINDOW_INTERRUPTED = "RTS-EXEC-020";

    public enum Status { EMPTY_CONFIRMED, CONFIRMED_STOCK, UNKNOWN, PERMISSION_DENIED, STORAGE_UNAVAILABLE }

    public record TerminalView(
            boolean terminalPresent,
            boolean fullySynced,
            boolean observationCurrent,
            String gridIdentity,
            boolean gridIdentityAmbiguous,
            boolean permissionAllowed,
            boolean inRange,
            boolean powerAvailable,
            boolean accessPointReady,
            long stableSyncTicks,
            long sinceSyncTicks,
            StorageSnapshot snapshot) {
        public TerminalView {
            Objects.requireNonNull(gridIdentity, "gridIdentity");
            if (stableSyncTicks < 0L || sinceSyncTicks < 0L) {
                throw new IllegalArgumentException("sync ticks must be >= 0");
            }
        }
    }

    public record Result(Status status, String code, String detail, String gridIdentity) {
        public Result {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(code, "code");
            if (detail == null || detail.isBlank() || detail.length() > 96) {
                throw new IllegalArgumentException("detail must be a bounded stable token");
            }
            gridIdentity = gridIdentity == null ? "" : gridIdentity;
        }

        public boolean usable() {
            return status == Status.EMPTY_CONFIRMED || status == Status.CONFIRMED_STOCK;
        }

        public boolean emptyConfirmed() { return status == Status.EMPTY_CONFIRMED; }
    }

    private Ae2NetworkGate() { }

    /** Returns a normalized confirmed grid identity, or null for unknown/predicted sentinels. */
    public static String confirmedGrid(String raw) {
        if (raw == null) return null;
        String value = raw.trim();
        if (value.isEmpty() || value.length() > 256) return null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x21 || c > 0x7e) return null;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        if (lower.equals("unknown") || lower.equals("unconfirmed") || lower.equals("null")
                || lower.startsWith("unconfirmed:") || lower.startsWith("predicted:")) return null;
        return value;
    }

    public static Result evaluate(TerminalView view) {
        if (view == null) return result(Status.UNKNOWN, NETWORK_UNKNOWN, "terminalMissing", "");
        String grid = confirmedGrid(view.gridIdentity());
        if (!view.terminalPresent()) return result(Status.UNKNOWN, NETWORK_UNKNOWN, "terminalMissing", "");
        if (grid == null || view.gridIdentityAmbiguous())
            return result(Status.UNKNOWN, NETWORK_UNKNOWN, "gridIdentityUnknown", "");
        if (!view.permissionAllowed() || !view.inRange())
            return result(Status.PERMISSION_DENIED, PERMISSION_DENIED, "permissionOrRange", grid);
        if (!view.powerAvailable() || !view.accessPointReady())
            return result(Status.STORAGE_UNAVAILABLE, STORAGE_UNAVAILABLE, "powerOrAccessPoint", grid);
        if (!view.observationCurrent() || view.snapshot() == null)
            return result(Status.UNKNOWN, NETWORK_UNKNOWN, "observationUnavailable", grid);
        StorageSnapshot snapshot = view.snapshot();
        if (snapshot.source() != Source.AE2_TERMINAL || snapshot.confidence() != Confidence.CONFIRMED
                || !snapshot.diagnosticCodes().isEmpty())
            return result(Status.UNKNOWN, NETWORK_UNKNOWN, "snapshotNotConfirmed", grid);
        boolean anyPositive = false;
        for (StorageEntry entry : snapshot.entries()) {
            if (entry == null) return result(Status.UNKNOWN, NETWORK_UNKNOWN, "entryUnconfirmed", grid);
            if (entry.confidence() != Confidence.CONFIRMED && entry.confidence() != Confidence.OBSERVED)
                return result(Status.UNKNOWN, NETWORK_UNKNOWN, "entryUnconfirmed", grid);
            if (entry.amount() > 0L) anyPositive = true;
        }
        if (!view.fullySynced() || view.stableSyncTicks() < SYNC_STABLE_TICKS
                || view.sinceSyncTicks() < SYNC_MIN_TICKS)
            return result(Status.UNKNOWN, NETWORK_UNKNOWN, "networkNotStable", grid);
        if (!anyPositive) return result(Status.EMPTY_CONFIRMED, "", "emptyConfirmed", grid);
        return result(Status.CONFIRMED_STOCK, "", "confirmedStock", grid);
    }

    /**
     * Confirmed amount for one canonical key in an already-confirmed AE2 terminal snapshot.
     * Callers must also require {@link #evaluate(TerminalView)} to be usable.
     */
    public static long confirmedAmount(StorageSnapshot snapshot, String key) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(key, "key");
        if (snapshot.source() != Source.AE2_TERMINAL || snapshot.confidence() != Confidence.CONFIRMED
                || !snapshot.diagnosticCodes().isEmpty()) return 0L;
        long total = 0L;
        for (StorageEntry entry : snapshot.entries()) {
            if (entry.confidence() != Confidence.CONFIRMED && entry.confidence() != Confidence.OBSERVED) return 0L;
            if (!entry.key().canonical().equals(key) || entry.amount() <= 0L) continue;
            try { total = Math.addExact(total, entry.amount()); }
            catch (ArithmeticException overflow) { return 0L; }
        }
        return total;
    }

    private static Result result(Status status, String code, String detail, String grid) {
        return new Result(status, code, detail, grid);
    }
}
