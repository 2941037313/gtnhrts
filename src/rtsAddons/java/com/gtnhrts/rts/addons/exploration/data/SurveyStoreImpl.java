package com.gtnhrts.rts.addons.exploration.data;

import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.OreEvidence;
import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import com.gtnhrts.rts.api.exploration.SurveyStore;
import com.gtnhrts.rts.core.store.CanonicalJson;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.EnvelopeCodec;
import com.gtnhrts.rts.core.store.FailurePolicy;
import com.gtnhrts.rts.core.store.KindRegistry;
import com.gtnhrts.rts.core.store.KindSpec;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * P009-backed survey repository. Every successful mutation is one compare-and-swap save of a
 * single dimension snapshot, so a failed save leaves both the file and this object unchanged.
 * The class holds no static mutable state and never writes files or logs directly.
 */
public final class SurveyStoreImpl implements SurveyStore {

    /** Module-scoped DataStore kind; registration is the composition owner's job. */
    public static final String KIND = SurveyCodec.KIND;
    /** One survey snapshot per scope and dimension. */
    public static final String NAME = "survey";
    public static final int DATA_VERSION = SurveyCodec.DATA_VERSION;

    private final DataStore store;
    private final SurveyCodec codec = new SurveyCodec();

    public SurveyStoreImpl(DataStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    /**
     * Kind metadata for the optional exploration module. A composition owner registers this
     * once with P009's KindRegistry; this class does not mutate a shared registry itself.
     */
    public static KindSpec kindSpec() {
        return new KindSpec(KIND, Set.of(ScopeKind.SOLO, ScopeKind.MULTIPLAYER), true,
                FailurePolicy.QUARANTINE, "exploration", true, 16L * 1024L * 1024L, 2);
    }

    /** Convenience for explicit composition setup. */
    public static void registerKind(KindRegistry registry) {
        Objects.requireNonNull(registry, "registry").register(kindSpec());
    }

    /** Stable DataStore key for a dimension's survey snapshot. */
    public static DataKey key(ScopeId scope, int dimension) {
        requireWorldScope(scope);
        return new DataKey(scope, dimension, KIND, NAME);
    }

    @Override
    public synchronized SurveySnapshot snapshot(ScopeId scope, int dimension, ScanScope box) {
        requireWorldScope(scope);
        try (Loaded loaded = open(scope, dimension)) {
            SurveySnapshot snapshot = loaded.snapshot();
            if (box == null) {
                return snapshot;
            }
            return new SurveySnapshot(snapshot.scope(), snapshot.dimension(), snapshot.revision(),
                    snapshot.depositsIn(box), snapshot.evidenceIn(box), snapshot.scansIn(box));
        }
    }

    @Override
    public synchronized SurveySnapshot recordMeasured(ScopeId scope, Deposit deposit,
            List<OreEvidence> evidence) {
        return recordObserved(scope, deposit, evidence, EvidenceGrade.MEASURED);
    }

    @Override
    public synchronized SurveySnapshot recordInferred(ScopeId scope, Deposit deposit,
            List<OreEvidence> evidence) {
        return recordObserved(scope, deposit, evidence, EvidenceGrade.INFERRED);
    }

    private SurveySnapshot recordObserved(ScopeId scope, Deposit deposit, List<OreEvidence> evidence,
            EvidenceGrade expected) {
        requireWorldScope(scope);
        Objects.requireNonNull(deposit, "deposit");
        Objects.requireNonNull(evidence, "evidence");
        if (deposit.grade() != expected) {
            throw new IllegalArgumentException("record" + (expected == EvidenceGrade.MEASURED
                    ? "Measured" : "Inferred") + " requires a " + expected + " deposit");
        }
        List<OreEvidence> incoming;
        try {
            incoming = List.copyOf(evidence);
        } catch (NullPointerException invalid) {
            throw new IllegalArgumentException("evidence contains null");
        }
        validateIncomingEvidence(deposit, incoming, expected);

        try (Loaded loaded = open(scope, deposit.dimension())) {
            SurveySnapshot current = loaded.snapshot();
            Optional<Deposit> found = current.deposit(deposit.id());
            Deposit nextDeposit;
            if (found.isPresent()) {
                Deposit previous = found.get();
                requireSameIdentity(previous, deposit);
                if (previous.grade() == expected) {
                    if (deposit.lastSeenTick() < previous.lastSeenTick()) {
                        throw new IllegalArgumentException("observation is older than the stored lastSeenTick");
                    }
                    Double pressure = deposit.pressureKpa() != null ? deposit.pressureKpa() : previous.pressureKpa();
                    Double yield = deposit.yieldMbPerTick() != null ? deposit.yieldMbPerTick()
                            : previous.yieldMbPerTick();
                    nextDeposit = new Deposit(deposit.id(), deposit.kind(), deposit.dimension(),
                            deposit.bounds(), deposit.oreKey(), deposit.fluidKey(), expected,
                            Math.max(previous.samples(), deposit.samples()),
                            Math.min(previous.firstSeenTick(), deposit.firstSeenTick()), deposit.lastSeenTick(),
                            deposit.source(), pressure, yield, null, null, null, null);
                } else if (expected == EvidenceGrade.MEASURED && previous.grade() == EvidenceGrade.DEPLETED) {
                    if (deposit.lastSeenTick() <= previous.lastSeenTick()) {
                        throw new IllegalArgumentException("re-observation must be newer than the depletion");
                    }
                    Double pressure = deposit.pressureKpa() != null ? deposit.pressureKpa() : previous.pressureKpa();
                    Double yield = deposit.yieldMbPerTick() != null ? deposit.yieldMbPerTick()
                            : previous.yieldMbPerTick();
                    nextDeposit = new Deposit(deposit.id(), deposit.kind(), deposit.dimension(),
                            deposit.bounds(), deposit.oreKey(), deposit.fluidKey(), expected,
                            Math.max(previous.samples(), deposit.samples()),
                            Math.min(previous.firstSeenTick(), deposit.firstSeenTick()), deposit.lastSeenTick(),
                            deposit.source(), pressure, yield, null, null, null, null);
                } else {
                    throw new IllegalArgumentException("cannot replace grade " + previous.grade()
                            + " with " + expected + " for deposit " + deposit.id());
                }
            } else {
                nextDeposit = deposit;
            }

            List<OreEvidence> newEvidence = mergeEvidence(current, incoming);
            boolean depositChanged = !found.isPresent() || !found.get().equals(nextDeposit);
            if (!depositChanged && newEvidence.isEmpty()) {
                return current;
            }
            List<Deposit> deposits = new ArrayList<>(current.deposits());
            if (found.isPresent()) {
                for (int index = 0; index < deposits.size(); index++) {
                    if (deposits.get(index).id().equals(deposit.id())) {
                        deposits.set(index, nextDeposit);
                        break;
                    }
                }
            } else {
                deposits.add(nextDeposit);
            }
            List<OreEvidence> allEvidence = new ArrayList<>(current.evidence());
            allEvidence.addAll(newEvidence);
            SurveySnapshot next = new SurveySnapshot(current.scope(), current.dimension(),
                    current.revision() + 1L, deposits, allEvidence, current.scans());
            loaded.handle().save(next, loaded.checksum());
            return next;
        }
    }

    private static void validateIncomingEvidence(Deposit deposit, List<OreEvidence> incoming,
            EvidenceGrade expected) {
        if (incoming.size() > deposit.samples()) {
            throw new IllegalArgumentException("evidence count exceeds the deposit sample count");
        }
        for (OreEvidence item : incoming) {
            if (item.grade() != expected) {
                throw new IllegalArgumentException("all evidence must carry grade " + expected);
            }
            if (item.dimension() != deposit.dimension()) {
                throw new IllegalArgumentException("evidence belongs to another dimension");
            }
            if (!deposit.id().equals(item.depositId())) {
                throw new IllegalArgumentException("evidence must belong to the recorded deposit");
            }
            if (!deposit.primaryKey().equals(item.oreKey())) {
                throw new IllegalArgumentException("evidence resource key differs from the deposit key");
            }
            if (!deposit.bounds().contains(item.pos())) {
                throw new IllegalArgumentException("evidence position lies outside deposit bounds");
            }
            if (item.observedAtTick() < deposit.firstSeenTick()
                    || item.observedAtTick() > deposit.lastSeenTick()) {
                throw new IllegalArgumentException("evidence tick lies outside the deposit seen interval");
            }
        }
    }

    private static void requireSameIdentity(Deposit previous, Deposit incoming) {
        if (previous.kind() != incoming.kind() || previous.dimension() != incoming.dimension()
                || !previous.bounds().equals(incoming.bounds())
                || !Objects.equals(previous.oreKey(), incoming.oreKey())
                || !Objects.equals(previous.fluidKey(), incoming.fluidKey())) {
            throw new IllegalArgumentException("deposit id already belongs to a different identity");
        }
    }

    private static List<OreEvidence> mergeEvidence(SurveySnapshot current, List<OreEvidence> incoming) {
        if (incoming.isEmpty()) {
            return List.of();
        }
        List<OreEvidence> added = new ArrayList<>();
        Set<String> incomingIds = new HashSet<>();
        for (OreEvidence item : incoming) {
            if (!incomingIds.add(item.id())) {
                throw new IllegalArgumentException("duplicate evidence id in request: " + item.id());
            }
            OreEvidence previous = findEvidence(current.evidence(), item.id());
            if (previous != null) {
                if (!previous.equals(item)) {
                    throw new IllegalArgumentException("evidence id conflict: " + item.id());
                }
                continue;
            }
            added.add(item);
        }
        return added;
    }

    @Override
    public synchronized SurveySnapshot recordPredictedBatch(ScopeId scope, List<Deposit> predictions) {
        requireWorldScope(scope);
        Objects.requireNonNull(predictions, "predictions");
        if (predictions.isEmpty()) {
            throw new IllegalArgumentException("prediction batch must not be empty");
        }
        List<Deposit> incoming;
        try {
            incoming = List.copyOf(predictions);
        } catch (NullPointerException invalid) {
            throw new IllegalArgumentException("prediction batch contains null");
        }
        int dimension = incoming.get(0).dimension();
        Set<String> incomingIds = new HashSet<>();
        for (Deposit prediction : incoming) {
            if (prediction.grade() != EvidenceGrade.PREDICTED) {
                throw new IllegalArgumentException("prediction batch accepts only PREDICTED deposits");
            }
            if (prediction.dimension() != dimension) {
                throw new IllegalArgumentException("one prediction batch must share a dimension");
            }
            if (!incomingIds.add(prediction.id())) {
                throw new IllegalArgumentException("duplicate prediction id: " + prediction.id());
            }
        }

        try (Loaded loaded = open(scope, dimension)) {
            SurveySnapshot current = loaded.snapshot();
            List<Deposit> deposits = new ArrayList<>(current.deposits());
            boolean changed = false;
            for (Deposit prediction : incoming) {
                int existingIndex = indexOfDeposit(deposits, prediction.id());
                if (existingIndex >= 0) {
                    Deposit existing = deposits.get(existingIndex);
                    if (existing.grade() != EvidenceGrade.PREDICTED) {
                        throw new IllegalArgumentException("prediction cannot overwrite "
                                + existing.grade() + " deposit " + prediction.id());
                    }
                    if (!existing.equals(prediction)) {
                        deposits.set(existingIndex, prediction);
                        changed = true;
                    }
                } else {
                    deposits.add(prediction);
                    changed = true;
                }
            }
            if (!changed) {
                return current;
            }
            SurveySnapshot next = new SurveySnapshot(current.scope(), current.dimension(),
                    current.revision() + 1L, deposits, current.evidence(), current.scans());
            loaded.handle().save(next, loaded.checksum());
            return next;
        }
    }

    @Override
    public synchronized SurveySnapshot recordScan(ScopeId scope, ScanResult result) {
        requireWorldScope(scope);
        Objects.requireNonNull(result, "result");
        String expectedScope = ScopeKey.of(scope).value();
        if (!expectedScope.equals(result.scope())) {
            throw new IllegalArgumentException("scan result belongs to another scope");
        }
        try (Loaded loaded = open(scope, result.dimension())) {
            SurveySnapshot current = loaded.snapshot();
            if (current.scans().contains(result)) {
                return current;
            }
            List<OreEvidence> newEvidence = mergeEvidence(current, result.hits());
            List<ScanResult> scans = new ArrayList<>(current.scans());
            scans.add(result);
            List<OreEvidence> evidence = new ArrayList<>(current.evidence());
            evidence.addAll(newEvidence);
            SurveySnapshot next = new SurveySnapshot(current.scope(), current.dimension(),
                    current.revision() + 1L, current.deposits(), evidence, scans);
            loaded.handle().save(next, loaded.checksum());
            return next;
        }
    }

    @Override
    public synchronized SurveySnapshot markDepleted(ScopeId scope, int dimension, String depositId,
            String reason, long tick, OreEvidence recheck) {
        requireWorldScope(scope);
        Objects.requireNonNull(depositId, "depositId");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(recheck, "recheck");
        if (tick < 0) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        if (reason.trim().isEmpty() || reason.length() > 512) {
            throw new IllegalArgumentException("reason must be non-blank and at most 512 chars");
        }
        try (Loaded loaded = open(scope, dimension)) {
            SurveySnapshot current = loaded.snapshot();
            Deposit previous = current.deposit(depositId)
                    .orElseThrow(() -> new IllegalArgumentException("unknown deposit: " + depositId));
            if (previous.grade() != EvidenceGrade.MEASURED && previous.grade() != EvidenceGrade.INFERRED
                    && previous.grade() != EvidenceGrade.DEPLETED) {
                throw new IllegalArgumentException("only observed/inferred deposits may become DEPLETED");
            }
            if (recheck.grade() != EvidenceGrade.DEPLETED || recheck.dimension() != dimension
                    || !depositId.equals(recheck.depositId())
                    || !previous.primaryKey().equals(recheck.oreKey())
                    || !previous.bounds().contains(recheck.pos())
                    || recheck.observedAtTick() != tick || recheck.samples() != 0) {
                throw new IllegalArgumentException("markDepleted requires fresh confirmed depletion recheck");
            }
            OreEvidence already = findEvidence(current.evidence(), recheck.id());
            boolean idempotent = previous.grade() == EvidenceGrade.DEPLETED
                    && previous.lastSeenTick() == tick && previous.depletionReason().equals(reason)
                    && recheck.equals(already);
            if (idempotent) {
                return current;
            }
            if (tick <= previous.lastSeenTick()) {
                throw new IllegalArgumentException("depletion recheck tick must be newer than lastSeenTick");
            }
            if (already != null && !already.equals(recheck)) {
                throw new IllegalArgumentException("evidence id conflict: " + recheck.id());
            }
            Deposit depleted = previous.withDepleted(tick, reason);
            List<Deposit> deposits = new ArrayList<>(current.deposits());
            for (int index = 0; index < deposits.size(); index++) {
                if (deposits.get(index).id().equals(depositId)) {
                    deposits.set(index, depleted);
                    break;
                }
            }
            List<OreEvidence> evidence = new ArrayList<>(current.evidence());
            if (already == null) {
                evidence.add(recheck);
            }
            SurveySnapshot next = new SurveySnapshot(current.scope(), current.dimension(),
                    current.revision() + 1L, deposits, evidence, current.scans());
            loaded.handle().save(next, loaded.checksum());
            return next;
        }
    }

    @Override
    public synchronized List<String> needsRecheck(ScopeId scope, int dimension, long nowTick,
            long intervalTicks) {
        requireWorldScope(scope);
        try (Loaded loaded = open(scope, dimension)) {
            return loaded.snapshot().needsRecheck(nowTick, intervalTicks);
        }
    }

    // ── loading and checksums ────────────────────────────────────────────────

    private Loaded open(ScopeId scope, int dimension) {
        StoreHandle<SurveySnapshot> handle = store.handle(key(scope, dimension), codec);
        try {
            Optional<SurveySnapshot> stored = handle.load();
            SurveySnapshot snapshot = stored.orElseGet(() -> SurveySnapshot.empty(scope, dimension));
            String scopeText = ScopeKey.of(scope).value();
            if (!snapshot.scope().equals(scopeText) || snapshot.dimension() != dimension) {
                throw new IllegalStateException("survey payload belongs to another scope or dimension");
            }
            String checksum = stored.isPresent() ? checksum(scopeText, snapshot) : null;
            return new Loaded(handle, snapshot, checksum);
        } catch (RuntimeException failure) {
            handle.close();
            throw failure;
        }
    }

    /** Reproduces P009's canonical payload checksum for compare-and-swap saves. */
    private String checksum(String scopeText, SurveySnapshot snapshot) {
        Json payload = codec.encode(new EncodeContext(KIND, scopeText), snapshot);
        return "sha256:" + EnvelopeCodec.sha256(CanonicalJson.bytes(payload));
    }

    private static int indexOfDeposit(List<Deposit> deposits, String id) {
        for (int index = 0; index < deposits.size(); index++) {
            if (deposits.get(index).id().equals(id)) {
                return index;
            }
        }
        return -1;
    }

    private static OreEvidence findEvidence(List<OreEvidence> evidence, String id) {
        for (OreEvidence item : evidence) {
            if (item.id().equals(id)) {
                return item;
            }
        }
        return null;
    }

    private static void requireWorldScope(ScopeId scope) {
        Objects.requireNonNull(scope, "scope");
        if (scope.kind() != ScopeKind.SOLO && scope.kind() != ScopeKind.MULTIPLAYER) {
            throw new IllegalArgumentException("survey data requires a SOLO or MULTIPLAYER scope");
        }
    }

    private record Loaded(StoreHandle<SurveySnapshot> handle, SurveySnapshot snapshot, String checksum)
            implements AutoCloseable {
        @Override
        public void close() {
            handle.close();
        }
    }
}
