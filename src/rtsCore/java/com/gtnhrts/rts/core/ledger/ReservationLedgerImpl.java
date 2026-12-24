package com.gtnhrts.rts.core.ledger;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ledger.ClaimState;
import com.gtnhrts.rts.api.ledger.Reservation;
import com.gtnhrts.rts.api.ledger.ReservationDeniedException;
import com.gtnhrts.rts.api.ledger.ReservationId;
import com.gtnhrts.rts.api.ledger.ReservationKind;
import com.gtnhrts.rts.api.ledger.ReservationLedger;
import com.gtnhrts.rts.api.ledger.ReservationRequest;
import com.gtnhrts.rts.api.ledger.ReservationState;
import com.gtnhrts.rts.api.ledger.SupplyClaim;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.core.ledger.ReservationStore.InFlight;
import com.gtnhrts.rts.core.ledger.ReservationStore.Notice;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Single-writer implementation of the C02 reservation ledger. */
public final class ReservationLedgerImpl implements ReservationLedger {

    private static final long FLUID_UNIT_MB = 1000L;

    private final ScopeId scope;
    private final LedgerLog log;
    private final LedgerTaskLookup tasks;
    private final LedgerMatchResolver resolver;
    private final LedgerAudit audit;

    private ReservationStore store;
    private long nextReservationSeq;
    private long nextClaimSeq;

    public ReservationLedgerImpl(
            ScopeId scope,
            LedgerLog log,
            LedgerTaskLookup tasks,
            LedgerMatchResolver resolver,
            DiagnosticSink sink,
            Clock clock) {
        this.scope = Objects.requireNonNull(scope, "scope");
        this.log = Objects.requireNonNull(log, "log");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.resolver = resolver;
        this.audit = new LedgerAudit(Objects.requireNonNull(sink, "sink"),
                Objects.requireNonNull(clock, "clock"));
        this.store = new ReservationStore(scope);
        int lineNumber = 0;
        try {
            List<String> lines = log.replay(scope);
            if (lines == null) {
                throw new IllegalStateException("journal replay returned null");
            }
            for (String line : lines) {
                lineNumber++;
                for (LedgerRecords.Parsed parsed : LedgerRecords.parseAll(line)) {
                    store.applyReplay(parsed);
                }
            }
        } catch (RuntimeException failure) {
            audit.emit(LedgerCodes.INCONSISTENT, LedgerCodes.KEY_RECORD_UNREADABLE,
                    Severity.ERROR, Map.of("recordIndex", Integer.toString(lineNumber)));
            throw new ReservationDeniedException(LedgerCodes.INCONSISTENT,
                    LedgerCodes.KEY_RECORD_UNREADABLE);
        }
    }

    @Override
    public Reservation reserve(ReservationRequest request, long tick) {
        Objects.requireNonNull(request, "request");
        if (request.match() != MatchMode.EXACT) {
            throw denied(LedgerCodes.MATCH_UNSUPPORTED, "rts.core.ledger.match-unsupported");
        }
        return write(tick, (working, logs, notices) -> {
            long amount = request.amount().amount();
            ResourceKey key = request.amount().key();
            ReservationKind kind = request.kind();
            SlotRef slot = request.sourceSlot();
            if (amount <= 0L) {
                throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-quantity");
            }
            if (kind == ReservationKind.STOCK || kind == ReservationKind.TOOL) {
                if (slot == null || slot.index() < 0) {
                    throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-quantity");
                }
            } else if (kind == ReservationKind.SUPPLY) {
                if (slot != null) {
                    throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-quantity");
                }
            } else if (kind == ReservationKind.OUTPUT) {
                if (slot != null && slot.index() < 0) {
                    throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-quantity");
                }
            }
            if (request.wholeUnitOnly() && key instanceof FluidKey) {
                checkWholeUnitAmount(amount);
            }
            requireTaskKnown(request.taskId());
            long expiresAtTick;
            if (request.ttlTicks() > 0L) {
                expiresAtTick = addTick(tick, request.ttlTicks());
            } else {
                expiresAtTick = 0L;
            }
            if (slot != null && slot.index() >= 0) {
                for (Reservation existing : working.reservations.values()) {
                    if (existing.remaining() > 0L && slot.equals(existing.sourceSlot())) {
                        boolean compatible = existing.taskId().equals(request.taskId())
                                && existing.key().equals(key) && existing.kind() == kind;
                        if (!compatible) {
                            throw denied(LedgerCodes.SLOT_CONFLICT, "rts.core.ledger.slot-conflict");
                        }
                    }
                }
            }
            if (kind != ReservationKind.SUPPLY) {
                if (slot != null && slot.index() >= 0) {
                    Long observedSlot = working.slotObserved(slot, key);
                    if (observedSlot == null) {
                        throw denied(LedgerCodes.NO_OBSERVATION,
                                "rts.core.ledger.observation-missing");
                    }
                    long alreadyReserved = working.slotLockedRemaining(slot);
                    if (alreadyReserved > observedSlot) {
                        working.inconsistent = true;
                        throw denied(LedgerCodes.INCONSISTENT, LedgerCodes.KEY_INCONSISTENT);
                    }
                    if (amount > observedSlot - alreadyReserved) {
                        throw denied(LedgerCodes.INSUFFICIENT, "rts.core.ledger.insufficient");
                    }
                }
                long available = working.available(key, MatchMode.EXACT, resolver);
                if (available < amount) {
                    throw denied(LedgerCodes.INSUFFICIENT, "rts.core.ledger.insufficient");
                }
            }
            ReservationId id = nextReservationId(working);
            if (request.wholeUnitOnly()) {
                working.wholeUnitOnly.add(id);
            }
            Reservation reservation = new Reservation(id, request.taskId(), kind, key, amount,
                    0L, 0L, 0L, 0L, ReservationState.RESERVED, slot, tick, expiresAtTick);
            working.putReservation(reservation);
            logs.add(reservationLog(working, LedgerRecords.RESERVE, reservation));
            return reservation;
        });
    }

    @Override
    public Reservation markLoaded(ReservationId id, long amount, long tick) {
        Objects.requireNonNull(id, "id");
        requirePositiveAmount(amount);
        return write(tick, (working, logs, notices) -> {
            Reservation current = requireReservation(working, id);
            requireActive(current);
            requireMonotonic(tick, current);
            requireWholeUnit(working, current, amount);
            long remaining = current.remaining();
            if (amount > remaining - current.loadedAmount()) {
                throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-quantity");
            }
            long loaded = addExact(current.loadedAmount(), amount);
            Reservation updated = new Reservation(current.id(), current.taskId(), current.kind(),
                    current.key(), current.reservedAmount(), loaded, current.confirmedAmount(),
                    current.releasedAmount(), current.lostAmount(),
                    ReservationStore.stateFor(remaining, loaded, current.confirmedAmount(),
                            current.lostAmount()),
                    current.sourceSlot(), tick, current.expiresAtTick());
            working.putReservation(updated);
            logs.add(reservationLog(working, LedgerRecords.MARK_LOADED, updated));
            return updated;
        });
    }

    @Override
    public Reservation confirm(ReservationId id, long amount, long tick) {
        Objects.requireNonNull(id, "id");
        requirePositiveAmount(amount);
        return write(tick, (working, logs, notices) -> {
            Reservation current = requireReservation(working, id);
            requireActive(current);
            requireMonotonic(tick, current);
            requireWholeUnit(working, current, amount);
            long remaining = current.remaining();
            if (amount > remaining) {
                throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-quantity");
            }
            long confirmed = addExact(current.confirmedAmount(), amount);
            long loaded = Math.max(0L, current.loadedAmount() - amount);
            long newRemaining = remaining - amount;
            Reservation updated = new Reservation(current.id(), current.taskId(), current.kind(),
                    current.key(), current.reservedAmount(), loaded, confirmed,
                    current.releasedAmount(), current.lostAmount(),
                    ReservationStore.stateFor(newRemaining, loaded, confirmed,
                            current.lostAmount()),
                    current.sourceSlot(), tick, current.expiresAtTick());
            working.putReservation(updated);
            logs.add(reservationLog(working, LedgerRecords.CONFIRM, updated));
            return updated;
        });
    }

    @Override
    public Reservation release(ReservationId id, long amount, String reasonKey, long tick) {
        Objects.requireNonNull(id, "id");
        requireReason(reasonKey);
        requirePositiveAmount(amount);
        return write(tick, (working, logs, notices) -> {
            Reservation current = requireReservation(working, id);
            requireActive(current);
            requireMonotonic(tick, current);
            requireWholeUnit(working, current, amount);
            long remaining = current.remaining();
            if (amount > remaining - current.loadedAmount()) {
                throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-quantity");
            }
            long released = addExact(current.releasedAmount(), amount);
            long newRemaining = remaining - amount;
            Reservation updated = new Reservation(current.id(), current.taskId(), current.kind(),
                    current.key(), current.reservedAmount(), current.loadedAmount(),
                    current.confirmedAmount(), released, current.lostAmount(),
                    ReservationStore.stateFor(newRemaining, current.loadedAmount(),
                            current.confirmedAmount(), current.lostAmount()),
                    current.sourceSlot(), tick, current.expiresAtTick());
            working.putReservation(updated);
            logs.add(reservationLog(working, LedgerRecords.RELEASE, updated));
            return updated;
        });
    }

    @Override
    public Reservation markLost(ReservationId id, long amount, String reasonKey, long tick) {
        Objects.requireNonNull(id, "id");
        requireReason(reasonKey);
        requirePositiveAmount(amount);
        return write(tick, (working, logs, notices) -> {
            Reservation current = requireReservation(working, id);
            requireActive(current);
            requireMonotonic(tick, current);
            requireWholeUnit(working, current, amount);
            long remaining = current.remaining();
            if (amount > remaining) {
                throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-quantity");
            }
            long lost = addExact(current.lostAmount(), amount);
            long loaded = Math.max(0L, current.loadedAmount() - amount);
            long newRemaining = remaining - amount;
            Reservation updated = new Reservation(current.id(), current.taskId(), current.kind(),
                    current.key(), current.reservedAmount(), loaded, current.confirmedAmount(),
                    current.releasedAmount(), lost,
                    ReservationStore.stateFor(newRemaining, loaded, current.confirmedAmount(), lost),
                    current.sourceSlot(), tick, current.expiresAtTick());
            working.putReservation(updated);
            logs.add(reservationLog(working, LedgerRecords.MARK_LOST, updated));
            Map<String, String> details = new LinkedHashMap<>();
            details.put("reservationId", id.canonical());
            details.put("key", ReservationStore.keyText(current.key()));
            details.put("amount", Long.toString(amount));
            notices.add(new Notice(LedgerCodes.LOST, LedgerCodes.KEY_LOST, Severity.WARN, details));
            return updated;
        });
    }

    @Override
    public long available(ResourceKey key, MatchMode match, long tick) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(match, "match");
        if (match != MatchMode.EXACT && resolver == null) {
            throw denied(LedgerCodes.MATCH_UNSUPPORTED, "rts.core.ledger.match-unsupported");
        }
        return write(tick, (working, logs, notices) ->
                working.available(key, match, resolver));
    }

    @Override
    public Optional<Reservation> findReservation(ReservationId id) {
        Objects.requireNonNull(id, "id");
        return store.findReservation(id);
    }

    @Override
    public List<Reservation> reservations(TaskId taskId) {
        Objects.requireNonNull(taskId, "taskId");
        return store.reservations(taskId);
    }

    @Override
    public void noteInFlight(
            InstructionId instructionId, ResourceKey key, long amount, long tick) {
        Objects.requireNonNull(instructionId, "instructionId");
        Objects.requireNonNull(key, "key");
        requirePositiveAmount(amount);
        write(tick, (working, logs, notices) -> {
            InFlight existing = working.inFlight.get(instructionId);
            if (existing != null) {
                if (existing.key().equals(key) && existing.amount() == amount) {
                    return null;
                }
                throw denied(LedgerCodes.SLOT_CONFLICT, "rts.core.ledger.inflight-conflict");
            }
            long available = working.available(key, MatchMode.EXACT, resolver);
            if (available < amount) {
                throw denied(LedgerCodes.PRESENT_MISMATCH, "rts.core.ledger.inconsistent-present");
            }
            working.inFlight.put(instructionId,
                    new InFlight(instructionId, key, amount, tick));
            logs.add(LedgerRecords.encodeInFlightNote(instructionId, key, amount, tick));
            return null;
        });
    }

    @Override
    public void clearInFlight(InstructionId instructionId, long tick) {
        Objects.requireNonNull(instructionId, "instructionId");
        write(tick, (working, logs, notices) -> {
            if (working.inFlight.remove(instructionId) != null) {
                logs.add(LedgerRecords.encodeInFlightClear(instructionId, tick));
            }
            return null;
        });
    }

    @Override
    public SupplyClaim createClaim(
            TaskId parentTaskId, TaskId childTaskId, ResourceKey key, long amount, long tick) {
        Objects.requireNonNull(parentTaskId, "parentTaskId");
        Objects.requireNonNull(childTaskId, "childTaskId");
        Objects.requireNonNull(key, "key");
        requirePositiveAmount(amount);
        return write(tick, (working, logs, notices) -> {
            requireClaimTasks(parentTaskId, childTaskId);
            ReservationId claimId = nextClaimId(working);
            SupplyClaim claim = new SupplyClaim(claimId, parentTaskId, childTaskId, key, amount,
                    0L, 0L, ClaimState.PENDING, null, tick);
            working.putClaim(claim);
            logs.add(LedgerRecords.encodeClaim(LedgerRecords.CLAIM_CREATE, claim));
            return claim;
        });
    }

    @Override
    public SupplyClaim deliverClaim(
            ReservationId claimId, long amount, StorageId storageId, long tick) {
        Objects.requireNonNull(claimId, "claimId");
        requirePositiveAmount(amount);
        return write(tick, (working, logs, notices) -> {
            SupplyClaim current = requireClaim(working, claimId);
            if (current.state() != ClaimState.PENDING && current.state() != ClaimState.AVAILABLE) {
                throw denied(LedgerCodes.CLAIM_INVALID, "rts.core.ledger.claim-invalid");
            }
            requireMonotonic(tick, current.updatedAtTick());
            if (amount > current.amount() - current.deliveredAmount()
                    - current.consumedAmount()) {
                throw denied(LedgerCodes.CLAIM_INVALID, "rts.core.ledger.claim-invalid");
            }
            long delivered = addExact(current.deliveredAmount(), amount);
            SupplyClaim updated = new SupplyClaim(current.claimId(), current.parentTaskId(),
                    current.childTaskId(), current.key(), current.amount(), delivered,
                    current.consumedAmount(), ClaimState.AVAILABLE, storageId, tick);
            working.putClaim(updated);
            logs.add(LedgerRecords.encodeClaim(LedgerRecords.CLAIM_DELIVER, updated));
            return updated;
        });
    }

    @Override
    public SupplyClaim consumeClaim(ReservationId claimId, long amount, long tick) {
        Objects.requireNonNull(claimId, "claimId");
        requirePositiveAmount(amount);
        return write(tick, (working, logs, notices) -> {
            SupplyClaim current = requireClaim(working, claimId);
            if (current.state() != ClaimState.AVAILABLE || amount > current.deliveredAmount()) {
                throw denied(LedgerCodes.CLAIM_INVALID, "rts.core.ledger.claim-invalid");
            }
            requireMonotonic(tick, current.updatedAtTick());
            long delivered = current.deliveredAmount() - amount;
            long consumed = addExact(current.consumedAmount(), amount);
            ClaimState state = consumed == current.amount() ? ClaimState.CONSUMED
                    : ClaimState.AVAILABLE;
            SupplyClaim updated = new SupplyClaim(current.claimId(), current.parentTaskId(),
                    current.childTaskId(), current.key(), current.amount(), delivered, consumed,
                    state, current.deliveryStorage(), tick);
            working.putClaim(updated);
            logs.add(LedgerRecords.encodeClaim(LedgerRecords.CLAIM_CONSUME, updated));
            return updated;
        });
    }

    @Override
    public SupplyClaim releaseClaim(
            ReservationId claimId, long amount, String reasonKey, long tick) {
        return closeClaim(claimId, amount, reasonKey, tick, false);
    }

    @Override
    public SupplyClaim loseClaim(
            ReservationId claimId, long amount, String reasonKey, long tick) {
        return closeClaim(claimId, amount, reasonKey, tick, true);
    }

    private SupplyClaim closeClaim(ReservationId claimId, long amount, String reasonKey,
            long tick, boolean lose) {
        Objects.requireNonNull(claimId, "claimId");
        requireReason(reasonKey);
        requirePositiveAmount(amount);
        return write(tick, (working, logs, notices) -> {
            SupplyClaim current = requireClaim(working, claimId);
            if (current.state() != ClaimState.PENDING
                    && current.state() != ClaimState.AVAILABLE) {
                throw denied(LedgerCodes.CLAIM_INVALID, "rts.core.ledger.claim-invalid");
            }
            requireMonotonic(tick, current.updatedAtTick());
            if (amount != current.amount() - current.consumedAmount()) {
                throw denied(LedgerCodes.CLAIM_INVALID, "rts.core.ledger.claim-invalid");
            }
            ClaimState state = lose ? ClaimState.LOST : ClaimState.RELEASED;
            SupplyClaim updated = new SupplyClaim(current.claimId(), current.parentTaskId(),
                    current.childTaskId(), current.key(), current.amount(),
                    current.deliveredAmount(), current.consumedAmount(), state,
                    current.deliveryStorage(), tick);
            working.putClaim(updated);
            logs.add(LedgerRecords.encodeClaim(lose ? LedgerRecords.CLAIM_LOSE
                    : LedgerRecords.CLAIM_RELEASE, updated));
            Map<String, String> details = new LinkedHashMap<>();
            details.put("claimId", claimId.canonical());
            details.put("key", ReservationStore.keyText(current.key()));
            details.put("state", state.name());
            notices.add(lose
                    ? new Notice(LedgerCodes.LOST, LedgerCodes.KEY_CLAIM_LOST, Severity.WARN, details)
                    : new Notice(LedgerCodes.CLAIM_INVALID, LedgerCodes.KEY_CLAIM_RELEASED,
                            Severity.INFO, details));
            return updated;
        });
    }

    @Override
    public Optional<SupplyClaim> findClaim(ReservationId claimId) {
        Objects.requireNonNull(claimId, "claimId");
        return store.findClaim(claimId);
    }

    @Override
    public List<SupplyClaim> claimsOfParent(TaskId parentTaskId) {
        Objects.requireNonNull(parentTaskId, "parentTaskId");
        return store.claimsOfParent(parentTaskId);
    }

    @Override
    public void observe(StorageSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        StorageSnapshot previous = store.attempts.get(snapshot.id());
        if (previous != null && snapshot.revision() <= previous.revision()) {
            return;
        }
        ReservationStore working = store.copy();
        working.attempts.put(snapshot.id(), snapshot);
        int duplicates = 0;
        LinkedHashMap<SlotRef, StorageEntry> normalized = new LinkedHashMap<>();
        for (StorageEntry entry : snapshot.entries()) {
            if (entry.confidence() != Confidence.CONFIRMED
                    && entry.confidence() != Confidence.OBSERVED) {
                continue;
            }
            if (normalized.put(entry.slot(), entry) != null) {
                duplicates++;
            }
        }
        boolean overwriteUsable = false;
        if (snapshot.confidence() == Confidence.CONFIRMED && snapshot.entries().isEmpty()) {
            overwriteUsable = true;
        } else if (!normalized.isEmpty()
                && (snapshot.confidence() == Confidence.CONFIRMED
                        || snapshot.confidence() == Confidence.OBSERVED)) {
            overwriteUsable = true;
        }
        if (overwriteUsable) {
            StorageSnapshot usableSnapshot = new StorageSnapshot(snapshot.id(),
                    snapshot.observedAt(), snapshot.revision(), snapshot.source(),
                    snapshot.confidence(), List.copyOf(normalized.values()),
                    snapshot.diagnosticCodes());
            working.usable.put(snapshot.id(), usableSnapshot);
        }
        store = working;
        if (duplicates > 0 && overwriteUsable) {
            audit.emit(LedgerCodes.INCONSISTENT, LedgerCodes.KEY_INCONSISTENT, Severity.WARN,
                    Map.of("storageId", snapshot.id().value(),
                            "duplicates", Integer.toString(duplicates)));
        }
    }

    @Override
    public void rebuild(long tick) {
        requireTick(tick);
        ReservationStore working = store.copy();
        List<String> logs = new ArrayList<>();
        List<Notice> notices = new ArrayList<>();
        try {
            List<Reservation> expired = new ArrayList<>();
            working.expire(tick, expired, notices);
            List<SupplyClaim> released = new ArrayList<>();
            try {
                working.sweepClaims(tasks, tick, released, notices);
            } catch (RuntimeException failure) {
                audit.emit(LedgerCodes.CLAIM_INVALID, LedgerCodes.KEY_INCONSISTENT,
                        Severity.ERROR, Map.of("lookup", "claim-sweep"));
                if (failure instanceof ReservationDeniedException deniedFailure) {
                    throw deniedFailure;
                }
                throw denied(LedgerCodes.CLAIM_INVALID, LedgerCodes.KEY_INCONSISTENT);
            }
            working.downgradeLoaded(tick, notices);
            working.recomputeConsistency(resolver, notices);
            commit(working, tick, logs, notices);
        } catch (ReservationDeniedException failure) {
            if (working.inconsistent) {
                store.inconsistent = true;
            }
            throw failure;
        }
    }

    @FunctionalInterface
    private interface Body<R> {
        R run(ReservationStore working, List<String> logs, List<Notice> notices);
    }

    private <R> R write(long tick, Body<R> body) {
        requireTick(tick);
        if (store.inconsistent) {
            throw denied(LedgerCodes.INCONSISTENT, LedgerCodes.KEY_INCONSISTENT);
        }
        ReservationStore working = store.copy();
        List<String> logs = new ArrayList<>();
        List<Notice> notices = new ArrayList<>();
        try {
            prepare(working, tick, logs, notices);
            R result = body.run(working, logs, notices);
            commit(working, tick, logs, notices);
            return result;
        } catch (ReservationDeniedException failure) {
            if (working.inconsistent) {
                store.inconsistent = true;
            }
            throw failure;
        }
    }

    private void prepare(ReservationStore working, long tick, List<String> logs,
            List<Notice> notices) {
        List<Reservation> expiredChanges = new ArrayList<>();
        working.expire(tick, expiredChanges, notices);
        for (Reservation reservation : expiredChanges) {
            logs.add(reservationLog(working, LedgerRecords.EXPIRE, reservation));
        }
        List<SupplyClaim> releasedClaims = new ArrayList<>();
        try {
            working.sweepClaims(tasks, tick, releasedClaims, notices);
        } catch (ReservationDeniedException failure) {
            audit.emit(LedgerCodes.CLAIM_INVALID, LedgerCodes.KEY_INCONSISTENT,
                    Severity.ERROR, Map.of("lookup", "claim-sweep"));
            throw failure;
        } catch (RuntimeException failure) {
            audit.emit(LedgerCodes.CLAIM_INVALID, LedgerCodes.KEY_INCONSISTENT,
                    Severity.ERROR, Map.of("lookup", "claim-sweep"));
            throw denied(LedgerCodes.CLAIM_INVALID, LedgerCodes.KEY_INCONSISTENT);
        }
        for (SupplyClaim claim : releasedClaims) {
            logs.add(LedgerRecords.encodeClaim(LedgerRecords.CLAIM_RELEASE, claim));
        }
    }

    private void commit(ReservationStore working, long tick, List<String> logs,
            List<Notice> notices) {
        try {
            if (!logs.isEmpty()) {
                String line = logs.size() == 1 ? logs.get(0)
                        : LedgerRecords.encodeBatch(tick, logs);
                log.append(scope, line);
            }
        } catch (RuntimeException failure) {
            audit.emit(LedgerCodes.INCONSISTENT, LedgerCodes.KEY_PERSIST_FAILED, Severity.ERROR,
                    Map.of());
            throw denied(LedgerCodes.INCONSISTENT, LedgerCodes.KEY_PERSIST_FAILED);
        }
        store = working;
        for (Notice notice : notices) {
            audit.emit(notice.code, notice.messageKey, notice.severity, notice.details);
        }
    }

    private String reservationLog(
            ReservationStore working, String op, Reservation reservation) {
        return LedgerRecords.encodeReservation(op, reservation,
                working.wholeUnitOnly.contains(reservation.id()));
    }

    private void requireTaskKnown(TaskId taskId) {
        final boolean exists;
        final Optional<ScopeId> taskScope;
        try {
            exists = tasks.exists(taskId);
            taskScope = tasks.scopeOf(taskId);
        } catch (RuntimeException failure) {
            audit.emit(LedgerCodes.NOT_FOUND, LedgerCodes.KEY_INCONSISTENT, Severity.ERROR,
                    Map.of("lookup", "task"));
            throw denied(LedgerCodes.NOT_FOUND, "rts.core.ledger.task-missing");
        }
        if (!exists || taskScope == null || taskScope.isEmpty()
                || !scope.equals(taskScope.get())) {
            audit.emit(LedgerCodes.NOT_FOUND, LedgerCodes.KEY_INCONSISTENT, Severity.ERROR,
                    Map.of("lookup", "task"));
            throw denied(LedgerCodes.NOT_FOUND, "rts.core.ledger.task-missing");
        }
    }

    private void requireClaimTasks(TaskId parentTaskId, TaskId childTaskId) {
        final boolean parentExists;
        final boolean childExists;
        final Optional<ScopeId> parentScope;
        final Optional<ScopeId> childScope;
        final boolean direct;
        final TaskState parentState;
        final TaskState childState;
        try {
            parentExists = tasks.exists(parentTaskId);
            childExists = tasks.exists(childTaskId);
            parentScope = tasks.scopeOf(parentTaskId);
            childScope = tasks.scopeOf(childTaskId);
            direct = tasks.isDirectParentChild(parentTaskId, childTaskId);
            parentState = tasks.state(parentTaskId);
            childState = tasks.state(childTaskId);
        } catch (RuntimeException failure) {
            audit.emit(LedgerCodes.CLAIM_INVALID, LedgerCodes.KEY_INCONSISTENT, Severity.ERROR,
                    Map.of("lookup", "claim-task"));
            throw denied(LedgerCodes.CLAIM_INVALID, "rts.core.ledger.claim-invalid");
        }
        if (!parentExists || !childExists) {
            audit.emit(LedgerCodes.NOT_FOUND, LedgerCodes.KEY_INCONSISTENT, Severity.ERROR,
                    Map.of("lookup", "claim-task"));
            throw denied(LedgerCodes.NOT_FOUND, "rts.core.ledger.task-missing");
        }
        if (parentScope == null || childScope == null || parentScope.isEmpty()
                || childScope.isEmpty() || !scope.equals(parentScope.get())
                || !scope.equals(childScope.get())) {
            audit.emit(LedgerCodes.CLAIM_INVALID, LedgerCodes.KEY_INCONSISTENT, Severity.ERROR,
                    Map.of("lookup", "claim-scope"));
            throw denied(LedgerCodes.CLAIM_INVALID, "rts.core.ledger.claim-invalid");
        }
        if (!direct) {
            throw denied(LedgerCodes.CLAIM_INVALID, "rts.core.ledger.claim-invalid");
        }
        boolean parentTerminal = parentState == null || parentState == TaskState.COMPLETED
                || parentState == TaskState.FAILED || parentState == TaskState.CANCELLED;
        boolean childStopped = childState == null || childState == TaskState.FAILED
                || childState == TaskState.CANCELLED;
        if (parentTerminal || childStopped) {
            throw denied(LedgerCodes.CLAIM_INVALID, "rts.core.ledger.claim-invalid");
        }
    }

    private static Reservation requireReservation(ReservationStore working, ReservationId id) {
        return working.findReservation(id).orElseThrow(
                () -> denied(LedgerCodes.NOT_FOUND, "rts.core.ledger.not-found"));
    }

    private static SupplyClaim requireClaim(ReservationStore working, ReservationId id) {
        return working.findClaim(id).orElseThrow(
                () -> denied(LedgerCodes.NOT_FOUND, "rts.core.ledger.not-found"));
    }

    private static void requireActive(Reservation reservation) {
        ReservationState state = reservation.state();
        if (state != ReservationState.RESERVED && state != ReservationState.LOADED) {
            throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-transition");
        }
    }

    private static void requireMonotonic(long tick, Reservation reservation) {
        if (tick < reservation.updatedAtTick()) {
            throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-tick");
        }
    }

    private static void requireMonotonic(long tick, long previousTick) {
        if (tick < previousTick) {
            throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-tick");
        }
    }

    private static void requireWholeUnit(
            ReservationStore working, Reservation reservation, long amount) {
        if (working.wholeUnitOnly.contains(reservation.id())
                && reservation.key() instanceof FluidKey) {
            checkWholeUnitAmount(amount);
        }
    }

    private static void checkWholeUnitAmount(long amount) {
        if (amount <= 0L || amount % FLUID_UNIT_MB != 0L) {
            throw denied(LedgerCodes.WHOLE_UNIT, "rts.core.ledger.whole-unit");
        }
    }

    private static void requirePositiveAmount(long amount) {
        if (amount <= 0L) {
            throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-quantity");
        }
    }

    private static void requireReason(String reasonKey) {
        Objects.requireNonNull(reasonKey, "reasonKey");
        if (reasonKey.isEmpty()) {
            throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-quantity");
        }
    }

    private static void requireTick(long tick) {
        if (tick < 0L) {
            throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-tick");
        }
    }

    private static long addTick(long tick, long ttl) {
        try {
            return Math.addExact(tick, ttl);
        } catch (ArithmeticException overflow) {
            throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-tick");
        }
    }

    private static long addExact(long left, long right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException overflow) {
            throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-quantity");
        }
    }

    private ReservationId nextReservationId(ReservationStore working) {
        while (true) {
            long sequence = ++nextReservationSeq;
            ReservationId id = new ReservationId(UUID.nameUUIDFromBytes(
                    ("gtnhrts-ledger:" + scope + ":reservation:" + sequence)
                            .getBytes(StandardCharsets.UTF_8)));
            if (!working.reservations.containsKey(id)) {
                return id;
            }
        }
    }

    private ReservationId nextClaimId(ReservationStore working) {
        while (true) {
            long sequence = ++nextClaimSeq;
            ReservationId id = new ReservationId(UUID.nameUUIDFromBytes(
                    ("gtnhrts-ledger:" + scope + ":claim:" + sequence)
                            .getBytes(StandardCharsets.UTF_8)));
            if (!working.claims.containsKey(id)) {
                return id;
            }
        }
    }

    private static ReservationDeniedException denied(String code, String messageKey) {
        return new ReservationDeniedException(code, messageKey);
    }
}
