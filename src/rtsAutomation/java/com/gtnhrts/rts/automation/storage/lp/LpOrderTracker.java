package com.gtnhrts.rts.automation.storage.lp;

import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.storage.Confidence;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Durable LP order state machine. Every transition that changes a record is persisted through
 * LpOrderStore (P009 DataStore CAS) before it is reported. No cancel/delete/resend methods exist.
 * Ticks are supplied by the caller; no wall clock, threads, waiting or LP packets are used.
 */
public final class LpOrderTracker {

    public record Draft(String worldKey, UUID playerId, String itemKey, int count, int baselineObserved,
            String tableRef) {

        public Draft {
            Objects.requireNonNull(worldKey, "worldKey");
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(itemKey, "itemKey");
            Objects.requireNonNull(tableRef, "tableRef");
            if (worldKey.isEmpty() || worldKey.length() > 128 || control(worldKey)
                    || itemKey.isEmpty() || itemKey.length() > 2048 || control(itemKey)
                    || tableRef.isEmpty() || tableRef.length() > 256 || control(tableRef)) {
                throw new IllegalArgumentException("invalid draft field");
            }
            if (count <= 0 || baselineObserved < 0) {
                throw new IllegalArgumentException("invalid draft counts");
            }
        }
    }

    public record Outcome(boolean ok, Optional<LpOrderRecord> record, String code) {

        public Outcome {
            Objects.requireNonNull(record, "record");
            Objects.requireNonNull(code, "code");
            if (ok && record.isEmpty()) {
                throw new IllegalArgumentException("successful outcome needs a record");
            }
            if (!ok && code.isEmpty()) {
                throw new IllegalArgumentException("failure needs a code");
            }
            if (!code.isEmpty() && !LpCodes.isDiagnosticCode(code)) {
                throw new IllegalArgumentException("unsupported outcome code");
            }
        }

        static Outcome success(LpOrderRecord record, String code) {
            return new Outcome(true, Optional.of(record), code);
        }

        static Outcome failure(String code) {
            return new Outcome(false, Optional.empty(), code);
        }
    }

    private final LpOrderStore store;

    public LpOrderTracker(LpOrderStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    /** Generates a stable order id and atomically records RECORDED before any send is allowed. */
    public Outcome begin(Draft draft, long tick) {
        Objects.requireNonNull(draft, "draft");
        if (tick < 0) {
            return Outcome.failure(LpCodes.EXEC_030);
        }
        String orderId = orderId(draft);
        try {
            Optional<LpOrderRecord> existing = store.load(orderId);
            if (existing.isPresent()) {
                return Outcome.failure(LpCodes.DATA_005);
            }
            LpOrderRecord record = new LpOrderRecord(orderId, draft.worldKey(), draft.playerId(),
                    draft.itemKey(), draft.count(), draft.count(), draft.baselineObserved(), draft.tableRef(),
                    LpOrderPhase.RECORDED, tick, -1L, tick, "");
            store.save(record, null);
            return Outcome.success(record, "");
        } catch (DataStoreException failure) {
            return Outcome.failure(LpCodes.dataCode(failure.code(), LpCodes.DATA_004));
        } catch (RuntimeException failure) {
            return Outcome.failure(LpCodes.DATA_004);
        }
    }

    /** RECORDED -> SUBMITTED only; the actual LP send belongs to P072/P041, not this tracker. */
    public Outcome markSubmitted(String orderId, long tick) {
        Loaded loaded = load(orderId);
        if (loaded.failure != null) {
            return loaded.failure;
        }
        LpOrderRecord old = loaded.record;
        if (old == null) {
            return Outcome.failure(LpCodes.EXEC_030);
        }
        if (old.phase() != LpOrderPhase.RECORDED || old.submitted() || tick < old.createdAtTick()) {
            return Outcome.failure(LpCodes.EXEC_030);
        }
        LpOrderRecord next = new LpOrderRecord(old.orderId(), old.worldKey(), old.playerId(), old.itemKey(),
                old.originalCount(), old.remaining(), old.baselineObserved(), old.tableRef(), LpOrderPhase.SUBMITTED,
                old.createdAtTick(), tick, old.lastConfirmedTick(), old.evidenceRef());
        return persist(old, next, "");
    }

    /** Advances SUBMITTED quiet->AWAITING and AWAITING/PARTIAL timeout->TIMEOUT using tick only. */
    public Outcome onTick(String orderId, long tick) {
        Loaded loaded = load(orderId);
        if (loaded.failure != null) {
            return loaded.failure;
        }
        LpOrderRecord old = loaded.record;
        if (old == null || tick < 0) {
            return Outcome.failure(LpCodes.EXEC_030);
        }
        if (old.phase() == LpOrderPhase.TIMEOUT) {
            return Outcome.success(old, LpCodes.EXEC_022);
        }
        if (old.phase().confirmedTerminal()) {
            return Outcome.success(old, old.phase() == LpOrderPhase.STALE ? LpCodes.EXEC_023 : "");
        }
        if (old.phase() == LpOrderPhase.RECORDED) {
            return Outcome.success(old, LpCodes.EXEC_023);
        }
        long elapsed = tick - old.submittedAtTick();
        if (elapsed < 0) {
            return Outcome.failure(LpCodes.EXEC_030);
        }
        LpOrderPhase nextPhase = old.phase();
        if (old.phase() == LpOrderPhase.SUBMITTED && elapsed >= LpCodes.QUIET_TICKS
                && old.remaining() == old.originalCount()) {
            nextPhase = LpOrderPhase.AWAITING;
        }
        if (elapsed >= LpCodes.TIMEOUT_TICKS && old.remaining() > 0) {
            nextPhase = LpOrderPhase.TIMEOUT;
        }
        if (nextPhase != old.phase()) {
            LpOrderRecord next = copyWith(old, old.remaining(), nextPhase, old.lastConfirmedTick(), old.evidenceRef());
            return persist(old, next, nextPhase == LpOrderPhase.TIMEOUT ? LpCodes.EXEC_022 : LpCodes.EXEC_023);
        }
        if (old.phase() == LpOrderPhase.SUBMITTED) {
            return Outcome.success(old, LpCodes.EXEC_023);
        }
        return Outcome.success(old, old.phase() == LpOrderPhase.WINDOW_INTERRUPTED
                ? LpCodes.EXEC_020 : LpCodes.EXEC_023);
    }

    /** Applies confirmed arrival evidence with dedup/monotonic/baseline checks; persists before report. */
    public Outcome onArrival(String orderId, LpArrivalEvidence evidence) {
        Objects.requireNonNull(evidence, "evidence");
        Loaded loaded = load(orderId);
        if (loaded.failure != null) {
            return loaded.failure;
        }
        LpOrderRecord old = loaded.record;
        if (old == null) {
            return Outcome.failure(LpCodes.EXEC_030);
        }
        if (evidence.confidence() != Confidence.CONFIRMED && evidence.confidence() != Confidence.OBSERVED) {
            return Outcome.failure(LpCodes.RES_011);
        }
        if (old.phase() == LpOrderPhase.FULFILLED || old.phase() == LpOrderPhase.TIMEOUT
                || old.phase() == LpOrderPhase.STALE || old.phase() == LpOrderPhase.RECORDED) {
            return Outcome.failure(LpCodes.RES_010);
        }
        if (evidence.tick() < old.lastConfirmedTick()) {
            return Outcome.failure(LpCodes.RES_010);
        }
        if (!old.evidenceRef().isEmpty() && old.evidenceRef().equals(evidence.dedupId())) {
            return Outcome.failure(LpCodes.RES_010);
        }
        if (evidence.currentObserved() < old.baselineObserved()) {
            return Outcome.failure(LpCodes.RES_017);
        }
        if (evidence.confirmedDelta() > old.remaining()) {
            return Outcome.failure(LpCodes.RES_017);
        }
        long observedDelta = evidence.currentObserved() - old.baselineObserved();
        if (observedDelta > old.originalCount()) {
            return Outcome.failure(LpCodes.RES_017);
        }
        int confirmedSoFar = old.originalCount() - old.remaining();
        long arrivedTotalLong = Math.max(confirmedSoFar, observedDelta);
        int arrivedTotal = (int) Math.min(old.originalCount(), arrivedTotalLong);
        if (arrivedTotal <= confirmedSoFar) {
            return Outcome.success(old, LpCodes.EXEC_023);
        }
        int newRemaining = old.originalCount() - arrivedTotal;
        LpOrderPhase nextPhase = newRemaining == 0 ? LpOrderPhase.FULFILLED : LpOrderPhase.PARTIAL;
        LpOrderRecord next = copyWith(old, newRemaining, nextPhase, evidence.tick(), evidence.dedupId());
        String code = nextPhase == LpOrderPhase.FULFILLED ? ""
                : evidence.inventoryFull() ? LpCodes.RES_016 : LpCodes.EXEC_023;
        return persist(old, next, code);
    }

    /** Window loss preserves the order/remaining; never deletes, cancels or resends. */
    public Outcome onTableLost(String orderId, long tick) {
        Loaded loaded = load(orderId);
        if (loaded.failure != null) {
            return loaded.failure;
        }
        LpOrderRecord old = loaded.record;
        if (old == null || tick < 0) {
            return Outcome.failure(LpCodes.EXEC_030);
        }
        if (old.phase().confirmedTerminal()) {
            return Outcome.success(old, old.phase() == LpOrderPhase.TIMEOUT ? LpCodes.EXEC_022 : "");
        }
        if (old.phase() == LpOrderPhase.RECORDED) {
            return Outcome.success(old, LpCodes.EXEC_021);
        }
        if (old.phase() == LpOrderPhase.WINDOW_INTERRUPTED) {
            return Outcome.success(old, LpCodes.EXEC_020);
        }
        LpOrderRecord next = copyWith(old, old.remaining(), LpOrderPhase.WINDOW_INTERRUPTED,
                old.lastConfirmedTick(), old.evidenceRef());
        return persist(old, next, LpCodes.EXEC_020);
    }

    /** Recovery only; never creates/submits/cancels/deletes. Unsent RECORDED becomes STALE. */
    public Outcome recover(String orderId, LpRecoveryCheck check) {
        Objects.requireNonNull(check, "check");
        Loaded loaded = load(orderId);
        if (loaded.failure != null) {
            return loaded.failure;
        }
        if (loaded.record == null) {
            return Outcome.failure(LpCodes.EXEC_030);
        }
        return recover(loaded.record, check);
    }

    /** Recovery over an already loaded immutable record, with the same no-resend rules. */
    public Outcome recover(LpOrderRecord old, LpRecoveryCheck check) {
        Objects.requireNonNull(old, "old");
        Objects.requireNonNull(check, "check");
        if (check.tick() < old.createdAtTick()) {
            return Outcome.failure(LpCodes.EXEC_030);
        }
        if (old.phase() == LpOrderPhase.FULFILLED) {
            return Outcome.success(old, "");
        }
        if (old.phase() == LpOrderPhase.TIMEOUT) {
            return Outcome.success(old, LpCodes.EXEC_022);
        }
        if (old.phase() == LpOrderPhase.STALE) {
            return Outcome.success(old, LpCodes.EXEC_023);
        }
        if (old.phase() == LpOrderPhase.RECORDED) {
            LpOrderRecord stale = copyWith(old, old.remaining(), LpOrderPhase.STALE,
                    old.lastConfirmedTick(), old.evidenceRef());
            return persist(old, stale, LpCodes.EXEC_023);
        }
        boolean evidenceOk = check.sameWorld() && check.sameTable() && check.tableConfirmed()
                && check.orderEvidencePresent();
        if (evidenceOk) {
            if (old.phase() == LpOrderPhase.AWAITING) {
                return Outcome.success(old, LpCodes.EXEC_023);
            }
            LpOrderRecord next = copyWith(old, old.remaining(), LpOrderPhase.AWAITING,
                    old.lastConfirmedTick(), old.evidenceRef());
            return persist(old, next, LpCodes.EXEC_023);
        }
        LpOrderPhase nextPhase = check.sameWorld() && check.sameTable() && !check.tableConfirmed()
                ? LpOrderPhase.WINDOW_INTERRUPTED : LpOrderPhase.STALE;
        LpOrderRecord next = copyWith(old, old.remaining(), nextPhase, old.lastConfirmedTick(), old.evidenceRef());
        return persist(old, next, nextPhase == LpOrderPhase.WINDOW_INTERRUPTED
                ? LpCodes.EXEC_020 : LpCodes.EXEC_023);
    }

    private static final class Loaded {
        final LpOrderRecord record;
        final Outcome failure;

        Loaded(LpOrderRecord record, Outcome failure) {
            this.record = record;
            this.failure = failure;
        }
    }

    private Loaded load(String orderId) {
        if (orderId == null) {
            return new Loaded(null, Outcome.failure(LpCodes.EXEC_030));
        }
        try {
            return new Loaded(store.load(orderId).orElse(null), null);
        } catch (DataStoreException failure) {
            return new Loaded(null, Outcome.failure(LpCodes.dataCode(failure.code(), LpCodes.DATA_001)));
        } catch (RuntimeException failure) {
            return new Loaded(null, Outcome.failure(LpCodes.DATA_001));
        }
    }

    private Outcome persist(LpOrderRecord old, LpOrderRecord next, String code) {
        try {
            store.save(next, store.checksumFor(old));
            return Outcome.success(next, code);
        } catch (DataStoreException failure) {
            return Outcome.failure(LpCodes.dataCode(failure.code(), LpCodes.DATA_004));
        } catch (RuntimeException failure) {
            return Outcome.failure(LpCodes.DATA_004);
        }
    }

    private static LpOrderRecord copyWith(LpOrderRecord old, int remaining, LpOrderPhase phase,
            long lastConfirmedTick, String evidenceRef) {
        return new LpOrderRecord(old.orderId(), old.worldKey(), old.playerId(), old.itemKey(),
                old.originalCount(), remaining, old.baselineObserved(), old.tableRef(), phase,
                old.createdAtTick(), old.submittedAtTick(), lastConfirmedTick, evidenceRef);
    }

    private static String orderId(Draft draft) {
        String canonical = draft.worldKey() + "\0" + draft.playerId() + "\0" + draft.itemKey() + "\0"
                + draft.count() + "\0" + draft.baselineObserved() + "\0" + draft.tableRef();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return "lp_" + HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static boolean control(String text) {
        return text.chars().anyMatch(c -> c < 0x20 || c == 0x7f);
    }
}
