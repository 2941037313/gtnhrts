package com.gtnhrts.rts.automation.storage.ae2;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Immutable read-only observation. Only STABLE (non-empty, stable=true) and EMPTY_CONFIRMED
 * (empty, stable=true, emptyConfirmed=true) are confirmed; every other state is UNKNOWN and must
 * never be treated as zero/empty. {@code identity} may be null for unbound/fault states.
 * Entries are aggregated by ItemKey (zero entries dropped), deterministically sorted.
 */
public record Ae2TerminalObservation(Ae2TerminalIdentity identity, Ae2SyncState state, long observedAtTick,
        long revision, List<Ae2Entry> entries, boolean stable, boolean emptyConfirmed,
        String diagnosticCode) {

    public Ae2TerminalObservation {
        Objects.requireNonNull(state, "state");
        if (observedAtTick < 0 || revision < 0) {
            throw new IllegalArgumentException("observedAtTick/revision must be >= 0");
        }
        Objects.requireNonNull(entries, "entries");
        Objects.requireNonNull(diagnosticCode, "diagnosticCode");
        if (!diagnosticCode.isEmpty() && !Ae2Codes.isAllowedDiagnostic(diagnosticCode)) {
            throw new IllegalArgumentException("unsupported diagnostic code");
        }
        TreeMap<String, Ae2Entry> aggregated = new TreeMap<>();
        for (Ae2Entry entry : entries) {
            Ae2Entry present = Objects.requireNonNull(entry, "entry");
            if (present.observedAtTick() > observedAtTick) {
                throw new IllegalArgumentException("entry observed after the observation");
            }
            if (present.count() == 0) {
                continue;
            }
            Ae2Entry prior = aggregated.get(present.key().canonical());
            if (prior == null) {
                aggregated.put(present.key().canonical(), present);
            } else {
                long sum;
                try {
                    sum = Math.addExact(prior.count(), present.count());
                } catch (ArithmeticException overflow) {
                    throw new IllegalArgumentException("aggregated item count overflow");
                }
                aggregated.put(present.key().canonical(),
                        new Ae2Entry(prior.key(), sum, Math.max(prior.observedAtTick(), present.observedAtTick())));
            }
        }
        List<Ae2Entry> merged = new ArrayList<>();
        for (Ae2Entry entry : aggregated.values()) {
            merged.add(new Ae2Entry(entry.key(), entry.count(), observedAtTick));
        }
        merged.sort(Comparator.comparing(e -> e.key().canonical()));
        entries = List.copyOf(merged);
        if (state == Ae2SyncState.STABLE) {
            if (identity == null || !stable || emptyConfirmed || entries.isEmpty() || !diagnosticCode.isEmpty()) {
                throw new IllegalArgumentException("STABLE requires identity, stable=true, non-empty entries, no diagnostic");
            }
        } else if (state == Ae2SyncState.EMPTY_CONFIRMED) {
            if (identity == null || !stable || !emptyConfirmed || !entries.isEmpty() || !diagnosticCode.isEmpty()) {
                throw new IllegalArgumentException(
                        "EMPTY_CONFIRMED requires identity, stable=true, emptyConfirmed=true, empty entries, no diagnostic");
            }
        } else if (stable || emptyConfirmed) {
            throw new IllegalArgumentException("only STABLE/EMPTY_CONFIRMED may set stable/emptyConfirmed");
        }
    }

    public boolean confirmed() {
        return state == Ae2SyncState.STABLE || state == Ae2SyncState.EMPTY_CONFIRMED;
    }

    public static Ae2TerminalObservation unknown(Ae2SyncState state, long observedAtTick, long revision,
            String diagnosticCode) {
        if (state == Ae2SyncState.STABLE || state == Ae2SyncState.EMPTY_CONFIRMED) {
            throw new IllegalArgumentException("unknown observation cannot be confirmed");
        }
        return new Ae2TerminalObservation(null, state, observedAtTick, revision, List.of(), false, false,
                diagnosticCode == null ? "" : diagnosticCode);
    }

    public static Ae2TerminalObservation confirmed(Ae2TerminalIdentity identity, long observedAtTick, long revision,
            List<Ae2Entry> entries) {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(entries, "entries");
        if (entries.stream().allMatch(e -> e == null || e.count() == 0)) {
            return emptyConfirmed(identity, observedAtTick, revision);
        }
        return new Ae2TerminalObservation(identity, Ae2SyncState.STABLE, observedAtTick, revision, entries, true,
                false, "");
    }

    public static Ae2TerminalObservation emptyConfirmed(Ae2TerminalIdentity identity, long observedAtTick,
            long revision) {
        return new Ae2TerminalObservation(Objects.requireNonNull(identity, "identity"),
                Ae2SyncState.EMPTY_CONFIRMED, observedAtTick, revision, List.of(), true, true, "");
    }
}
