package com.gtnhrts.rts.api.exploration;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable, versioned survey contents for one scope and dimension. Every successful store
 * mutation increments {@code revision}; observations keep their own ticks and world revision.
 */
public record SurveySnapshot(
        String scope,
        int dimension,
        long revision,
        List<Deposit> deposits,
        List<OreEvidence> evidence,
        List<ScanResult> scans) {

    public SurveySnapshot {
        requireText(scope, "scope", 256);
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        Objects.requireNonNull(deposits, "deposits");
        Objects.requireNonNull(evidence, "evidence");
        Objects.requireNonNull(scans, "scans");
        List<Deposit> depositCopy = new ArrayList<>(deposits.size());
        Set<String> depositIds = new HashSet<>();
        for (Deposit deposit : deposits) {
            Objects.requireNonNull(deposit, "deposit");
            if (deposit.dimension() != dimension) {
                throw new IllegalArgumentException("deposit belongs to another dimension");
            }
            if (!depositIds.add(deposit.id())) {
                throw new IllegalArgumentException("duplicate deposit id: " + deposit.id());
            }
            depositCopy.add(deposit);
        }
        depositCopy.sort(Comparator.comparing(Deposit::id));
        List<OreEvidence> evidenceCopy = new ArrayList<>(evidence.size());
        Set<String> evidenceIds = new HashSet<>();
        for (OreEvidence item : evidence) {
            Objects.requireNonNull(item, "evidence");
            if (item.dimension() != dimension) {
                throw new IllegalArgumentException("evidence belongs to another dimension");
            }
            if (!evidenceIds.add(item.id())) {
                throw new IllegalArgumentException("duplicate evidence id: " + item.id());
            }
            if (item.depositId() != null) {
                Deposit owner = findDeposit(depositCopy, item.depositId());
                if (owner == null) {
                    throw new IllegalArgumentException("evidence references an unknown deposit");
                }
                if (!owner.bounds().contains(item.pos())) {
                    throw new IllegalArgumentException("evidence position lies outside its deposit bounds");
                }
            }
            evidenceCopy.add(item);
        }
        evidenceCopy.sort(Comparator.comparing(OreEvidence::id));
        List<ScanResult> scanCopy = new ArrayList<>(scans.size());
        for (ScanResult scan : scans) {
            Objects.requireNonNull(scan, "scan");
            if (scan.dimension() != dimension || !scan.scope().equals(scope)) {
                throw new IllegalArgumentException("scan belongs to another survey scope or dimension");
            }
            scanCopy.add(scan);
        }
        scanCopy.sort(Comparator.comparingInt((ScanResult s) -> s.box().minX())
                .thenComparingInt(s -> s.box().minY()).thenComparingInt(s -> s.box().minZ())
                .thenComparingInt(s -> s.box().maxX()).thenComparingInt(s -> s.box().maxY())
                .thenComparingInt(s -> s.box().maxZ()).thenComparingLong(ScanResult::observedAtTick)
                .thenComparingLong(ScanResult::worldRevision).thenComparing(ScanResult::complete));
        deposits = List.copyOf(depositCopy);
        evidence = List.copyOf(evidenceCopy);
        scans = List.copyOf(scanCopy);
    }

    /** Empty revision zero snapshot for a SOLO or multiplayer scope. */
    public static SurveySnapshot empty(ScopeId scope, int dimension) {
        Objects.requireNonNull(scope, "scope");
        return new SurveySnapshot(ScopeKey.of(scope).value(), dimension, 0L, List.of(), List.of(), List.of());
    }

    /** Evidence of the deposit with this id, or empty. */
    public Optional<Deposit> deposit(String id) {
        Objects.requireNonNull(id, "id");
        for (Deposit deposit : deposits) {
            if (deposit.id().equals(id)) {
                return Optional.of(deposit);
            }
        }
        return Optional.empty();
    }

    /** Evidence records linked to one deposit, ordered by id. */
    public List<OreEvidence> evidenceFor(String depositId) {
        Objects.requireNonNull(depositId, "depositId");
        List<OreEvidence> result = new ArrayList<>();
        for (OreEvidence item : evidence) {
            if (depositId.equals(item.depositId())) {
                result.add(item);
            }
        }
        return List.copyOf(result);
    }

    /** Deposits whose bounds intersect {@code box}; null means the whole dimension. */
    public List<Deposit> depositsIn(ScanScope box) {
        if (box == null) {
            return deposits;
        }
        List<Deposit> result = new ArrayList<>();
        for (Deposit deposit : deposits) {
            if (deposit.bounds().intersects(box)) {
                result.add(deposit);
            }
        }
        return List.copyOf(result);
    }

    /** Evidence whose point lies in {@code box}; null means the whole dimension. */
    public List<OreEvidence> evidenceIn(ScanScope box) {
        if (box == null) {
            return evidence;
        }
        List<OreEvidence> result = new ArrayList<>();
        for (OreEvidence item : evidence) {
            if (box.contains(item.pos())) {
                result.add(item);
            }
        }
        return List.copyOf(result);
    }

    /** Scans intersecting {@code box}; null means all stored scans. */
    public List<ScanResult> scansIn(ScanScope box) {
        if (box == null) {
            return scans;
        }
        List<ScanResult> result = new ArrayList<>();
        for (ScanResult scan : scans) {
            if (scan.box().intersects(box)) {
                result.add(scan);
            }
        }
        return List.copyOf(result);
    }

    /** True when some stored complete scan contains the requested box. */
    public boolean isFullyScanned(ScanScope box) {
        Objects.requireNonNull(box, "box");
        for (ScanResult scan : scans) {
            if (scan.coversFully(box)) {
                return true;
            }
        }
        return false;
    }

    /** Complete scan boxes, the only areas a validator may treat as fully known. */
    public List<ScanScope> completeScanAreas() {
        List<ScanScope> result = new ArrayList<>();
        for (ScanResult scan : scans) {
            if (scan.complete()) {
                result.add(scan.box());
            }
        }
        return List.copyOf(result);
    }

    /** Deposit ids for which a fresh recheck is due at {@code nowTick}. */
    public List<String> needsRecheck(long nowTick, long intervalTicks) {
        if (nowTick < 0) {
            throw new IllegalArgumentException("nowTick must be >= 0");
        }
        if (intervalTicks <= 0) {
            throw new IllegalArgumentException("intervalTicks must be > 0");
        }
        List<String> result = new ArrayList<>();
        for (Deposit deposit : deposits) {
            if (deposit.grade() == EvidenceGrade.DEPLETED && nowTick >= deposit.lastSeenTick()
                    && nowTick - deposit.lastSeenTick() >= intervalTicks) {
                result.add(deposit.id());
            }
        }
        return List.copyOf(result);
    }

    /** Highest observation tick across deposits, evidence and scans (zero when empty). */
    public long latestObservedAtTick() {
        long maximum = 0L;
        for (Deposit deposit : deposits) {
            maximum = Math.max(maximum, deposit.lastSeenTick());
        }
        for (OreEvidence item : evidence) {
            maximum = Math.max(maximum, item.observedAtTick());
        }
        for (ScanResult scan : scans) {
            maximum = Math.max(maximum, scan.observedAtTick());
        }
        return maximum;
    }

    /** Highest world revision cited by any stored record (zero when empty). */
    public long latestWorldRevision() {
        long maximum = 0L;
        for (OreEvidence item : evidence) {
            maximum = Math.max(maximum, item.worldRevision());
        }
        for (ScanResult scan : scans) {
            maximum = Math.max(maximum, scan.worldRevision());
        }
        return maximum;
    }

    private static Deposit findDeposit(List<Deposit> deposits, String id) {
        for (Deposit deposit : deposits) {
            if (deposit.id().equals(id)) {
                return deposit;
            }
        }
        return null;
    }

    private static void requireText(String value, String field, int maxLength) {
        Objects.requireNonNull(value, field);
        if (value.trim().isEmpty() || value.length() > maxLength || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(field + " must be non-blank and at most " + maxLength + " chars");
        }
    }
}
