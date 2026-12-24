package com.gtnhrts.rts.core.ledger;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ledger.ClaimState;
import com.gtnhrts.rts.api.ledger.Reservation;
import com.gtnhrts.rts.api.ledger.ReservationDeniedException;
import com.gtnhrts.rts.api.ledger.ReservationId;
import com.gtnhrts.rts.api.ledger.ReservationKind;
import com.gtnhrts.rts.api.ledger.ReservationState;
import com.gtnhrts.rts.api.ledger.SupplyClaim;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Pure in-memory ledger state, conservation arithmetic and replay transition checks. */
public final class ReservationStore {

    public static final class Notice {
        public final String code;
        public final String messageKey;
        public final Severity severity;
        public final Map<String, String> details;

        public Notice(String code, String messageKey, Severity severity,
                Map<String, String> details) {
            this.code = code;
            this.messageKey = messageKey;
            this.severity = severity;
            this.details = details;
        }
    }

    public record InFlight(InstructionId instructionId, ResourceKey key, long amount,
            long updatedAtTick) {
    }

    final ScopeId scope;
    final Map<ReservationId, Reservation> reservations = new LinkedHashMap<>();
    final Map<ReservationId, SupplyClaim> claims = new LinkedHashMap<>();
    final Map<ReservationId, ClaimHold> holds = new LinkedHashMap<>();
    final Map<InstructionId, InFlight> inFlight = new LinkedHashMap<>();
    final Set<ReservationId> expired = new LinkedHashSet<>();
    final Set<ReservationId> wholeUnitOnly = new LinkedHashSet<>();
    final Map<StorageId, StorageSnapshot> attempts = new LinkedHashMap<>();
    final Map<StorageId, StorageSnapshot> usable = new LinkedHashMap<>();
    boolean inconsistent;

    public ReservationStore(ScopeId scope) {
        this.scope = Objects.requireNonNull(scope, "scope");
    }

    ReservationStore copy() {
        ReservationStore copy = new ReservationStore(scope);
        copy.reservations.putAll(reservations);
        copy.claims.putAll(claims);
        copy.holds.putAll(holds);
        copy.inFlight.putAll(inFlight);
        copy.expired.addAll(expired);
        copy.wholeUnitOnly.addAll(wholeUnitOnly);
        copy.attempts.putAll(attempts);
        copy.usable.putAll(usable);
        copy.inconsistent = inconsistent;
        return copy;
    }

    void putReservation(Reservation reservation) {
        reservations.put(reservation.id(), reservation);
    }

    void putClaim(SupplyClaim claim) {
        claims.put(claim.claimId(), claim);
        holds.remove(claim.claimId());
        if (claim.state() == ClaimState.AVAILABLE && claim.deliveredAmount() > 0L) {
            holds.put(claim.claimId(), new ClaimHold(claim.claimId(), claim.parentTaskId(),
                    claim.key(), claim.deliveredAmount(), claim.consumedAmount(),
                    claim.updatedAtTick()));
        }
    }

    Optional<Reservation> findReservation(ReservationId id) {
        return Optional.ofNullable(reservations.get(id));
    }

    List<Reservation> reservations(TaskId taskId) {
        List<Reservation> result = new ArrayList<>();
        for (Reservation reservation : reservations.values()) {
            if (reservation.taskId().equals(taskId)) {
                result.add(reservation);
            }
        }
        return List.copyOf(result);
    }

    Optional<SupplyClaim> findClaim(ReservationId id) {
        return Optional.ofNullable(claims.get(id));
    }

    List<SupplyClaim> claimsOfParent(TaskId parentTaskId) {
        List<SupplyClaim> result = new ArrayList<>();
        for (SupplyClaim claim : claims.values()) {
            if (claim.parentTaskId().equals(parentTaskId)) {
                result.add(claim);
            }
        }
        return List.copyOf(result);
    }

    static ReservationState stateFor(long remaining, long loaded, long confirmed, long lost) {
        if (remaining < 0L) {
            throw new IllegalStateException("negative remaining");
        }
        if (remaining == 0L) {
            if (lost > 0L) {
                return ReservationState.LOST;
            }
            if (confirmed > 0L) {
                return ReservationState.CONFIRMED;
            }
            return ReservationState.RELEASED;
        }
        return loaded > 0L ? ReservationState.LOADED : ReservationState.RESERVED;
    }

    static Reservation withReleased(Reservation r, long add) {
        long released = addExact(r.releasedAmount(), add);
        long remaining = r.reservedAmount() - r.confirmedAmount() - released - r.lostAmount();
        ReservationState state = stateFor(remaining, r.loadedAmount(), r.confirmedAmount(),
                r.lostAmount());
        return new Reservation(r.id(), r.taskId(), r.kind(), r.key(), r.reservedAmount(),
                r.loadedAmount(), r.confirmedAmount(), released, r.lostAmount(), state,
                r.sourceSlot(), r.updatedAtTick(), r.expiresAtTick());
    }

    static long addExact(long left, long right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException failure) {
            throw denied(LedgerCodes.INVALID, "rts.core.ledger.invalid-quantity");
        }
    }

    static ReservationDeniedException denied(String code, String messageKey) {
        return new ReservationDeniedException(code, messageKey);
    }

    boolean matches(ResourceKey held, ResourceKey requested, MatchMode mode,
            LedgerMatchResolver resolver) {
        if (mode == MatchMode.EXACT) {
            return held.equals(requested);
        }
        if (resolver == null) {
            throw denied(LedgerCodes.MATCH_UNSUPPORTED, "rts.core.ledger.match-unsupported");
        }
        if (held.kind() != requested.kind() || held.unit() != requested.unit()) {
            return false;
        }
        return resolver.matches(held, requested, mode);
    }

    private void markInconsistent() {
        inconsistent = true;
        throw denied(LedgerCodes.INCONSISTENT, LedgerCodes.KEY_INCONSISTENT);
    }

    long observed(ResourceKey requested, MatchMode mode, LedgerMatchResolver resolver) {
        long total = 0L;
        for (StorageSnapshot snapshot : usable.values()) {
            for (StorageEntry entry : snapshot.entries()) {
                if (matches(entry.key(), requested, mode, resolver)) {
                    try {
                        total = Math.addExact(total, entry.amount());
                    } catch (ArithmeticException overflow) {
                        markInconsistent();
                    }
                }
            }
        }
        return total;
    }

    long onHand(ResourceKey requested, MatchMode mode, LedgerMatchResolver resolver) {
        long total = 0L;
        for (Reservation reservation : reservations.values()) {
            long remaining = reservation.remaining();
            if (remaining <= 0L) {
                continue;
            }
            ReservationKind kind = reservation.kind();
            boolean counted = kind == ReservationKind.STOCK || kind == ReservationKind.TOOL
                    || kind == ReservationKind.OUTPUT
                    || (kind == ReservationKind.SUPPLY
                            && reservation.state() == ReservationState.LOADED);
            if (counted && matches(reservation.key(), requested, mode, resolver)) {
                try {
                    total = Math.addExact(total, remaining);
                } catch (ArithmeticException overflow) {
                    markInconsistent();
                }
            }
        }
        for (ClaimHold hold : holds.values()) {
            if (hold.remaining() > 0L && matches(hold.key(), requested, mode, resolver)) {
                try {
                    total = Math.addExact(total, hold.remaining());
                } catch (ArithmeticException overflow) {
                    markInconsistent();
                }
            }
        }
        return total;
    }

    long inFlightAmount(ResourceKey requested, MatchMode mode, LedgerMatchResolver resolver) {
        long total = 0L;
        for (InFlight note : inFlight.values()) {
            if (matches(note.key(), requested, mode, resolver)) {
                try {
                    total = Math.addExact(total, note.amount());
                } catch (ArithmeticException overflow) {
                    markInconsistent();
                }
            }
        }
        return total;
    }

    long available(ResourceKey key, MatchMode mode, LedgerMatchResolver resolver) {
        if (usable.isEmpty()) {
            throw denied(LedgerCodes.NO_OBSERVATION, "rts.core.ledger.observation-missing");
        }
        try {
            long observed = observed(key, mode, resolver);
            long hand = onHand(key, mode, resolver);
            long flight = inFlightAmount(key, mode, resolver);
            long result = Math.subtractExact(Math.subtractExact(observed, hand), flight);
            if (result < 0L) {
                markInconsistent();
            }
            return result;
        } catch (ArithmeticException overflow) {
            markInconsistent();
            return 0L;
        }
    }

    Long slotObserved(SlotRef slot, ResourceKey key) {
        StorageSnapshot snapshot = usable.get(slot.storageId());
        if (snapshot == null) {
            return null;
        }
        Long found = null;
        for (StorageEntry entry : snapshot.entries()) {
            if (entry.slot().equals(slot) && entry.key().equals(key)) {
                if (found == null) {
                    found = entry.amount();
                } else {
                    try {
                        found = Math.addExact(found, entry.amount());
                    } catch (ArithmeticException overflow) {
                        markInconsistent();
                    }
                }
            }
        }
        return found;
    }

    long slotLockedRemaining(SlotRef slot) {
        long total = 0L;
        for (Reservation reservation : reservations.values()) {
            if (reservation.remaining() > 0L && slot.equals(reservation.sourceSlot())) {
                try {
                    total = Math.addExact(total, reservation.remaining());
                } catch (ArithmeticException overflow) {
                    markInconsistent();
                }
            }
        }
        return total;
    }

    void expire(long tick, List<Reservation> changed, List<Notice> notices) {
        for (Reservation reservation : new ArrayList<>(reservations.values())) {
            if (reservation.expiresAtTick() <= 0L || tick < reservation.expiresAtTick()
                    || tick < reservation.updatedAtTick() || expired.contains(reservation.id())
                    || reservation.remaining() <= 0L) {
                continue;
            }
            long remaining = reservation.remaining();
            long unoccupied = Math.max(0L, remaining - reservation.loadedAmount());
            long released = addExact(reservation.releasedAmount(), unoccupied);
            long newRemaining = remaining - unoccupied;
            ReservationState state = stateFor(newRemaining, reservation.loadedAmount(),
                    reservation.confirmedAmount(), reservation.lostAmount());
            Reservation updated = new Reservation(reservation.id(), reservation.taskId(),
                    reservation.kind(), reservation.key(), reservation.reservedAmount(),
                    reservation.loadedAmount(), reservation.confirmedAmount(), released,
                    reservation.lostAmount(), state, reservation.sourceSlot(), tick,
                    reservation.expiresAtTick());
            expired.add(reservation.id());
            putReservation(updated);
            changed.add(updated);
            Map<String, String> details = new LinkedHashMap<>();
            details.put("reservationId", reservation.id().canonical());
            details.put("key", keyText(reservation.key()));
            details.put("released", Long.toString(unoccupied));
            notices.add(new Notice(LedgerCodes.EXPIRED, LedgerCodes.KEY_EXPIRED,
                    Severity.WARN, details));
        }
    }

    void sweepClaims(LedgerTaskLookup lookup, long tick, List<SupplyClaim> changed,
            List<Notice> notices) {
        for (SupplyClaim claim : new ArrayList<>(claims.values())) {
            if (claim.state() != ClaimState.PENDING && claim.state() != ClaimState.AVAILABLE) {
                continue;
            }
            final TaskState parentState;
            final TaskState childState;
            try {
                parentState = lookup.state(claim.parentTaskId());
                childState = lookup.state(claim.childTaskId());
            } catch (RuntimeException failure) {
                throw denied(LedgerCodes.CLAIM_INVALID, LedgerCodes.KEY_INCONSISTENT);
            }
            if (parentState == null || childState == null) {
                throw denied(LedgerCodes.CLAIM_INVALID, LedgerCodes.KEY_INCONSISTENT);
            }
            boolean parentTerminal = parentState == TaskState.COMPLETED
                    || parentState == TaskState.FAILED || parentState == TaskState.CANCELLED;
            boolean childStopped = childState == TaskState.FAILED
                    || childState == TaskState.CANCELLED;
            if (!parentTerminal && !childStopped) {
                continue;
            }
            long newTick = Math.max(tick, claim.updatedAtTick());
            SupplyClaim released = new SupplyClaim(claim.claimId(), claim.parentTaskId(),
                    claim.childTaskId(), claim.key(), claim.amount(), claim.deliveredAmount(),
                    claim.consumedAmount(), ClaimState.RELEASED, claim.deliveryStorage(), newTick);
            putClaim(released);
            changed.add(released);
            Map<String, String> details = new LinkedHashMap<>();
            details.put("claimId", claim.claimId().canonical());
            details.put("parentTaskId", claim.parentTaskId().canonical());
            details.put("childTaskId", claim.childTaskId().canonical());
            details.put("key", keyText(claim.key()));
            details.put("state", released.state().name());
            notices.add(new Notice(LedgerCodes.CLAIM_INVALID, LedgerCodes.KEY_CLAIM_RELEASED,
                    Severity.WARN, details));
        }
    }

    void downgradeLoaded(long tick, List<Notice> notices) {
        for (Reservation reservation : new ArrayList<>(reservations.values())) {
            if (reservation.state() != ReservationState.LOADED
                    || reservation.loadedAmount() <= 0L) {
                continue;
            }
            long oldLoaded = reservation.loadedAmount();
            long remaining = reservation.remaining();
            ReservationState state = stateFor(remaining, 0L, reservation.confirmedAmount(),
                    reservation.lostAmount());
            long newTick = Math.max(tick, reservation.updatedAtTick());
            Reservation downgraded = new Reservation(reservation.id(), reservation.taskId(),
                    reservation.kind(), reservation.key(), reservation.reservedAmount(), 0L,
                    reservation.confirmedAmount(), reservation.releasedAmount(),
                    reservation.lostAmount(), state, reservation.sourceSlot(), newTick,
                    reservation.expiresAtTick());
            putReservation(downgraded);
            Map<String, String> details = new LinkedHashMap<>();
            details.put("reservationId", reservation.id().canonical());
            details.put("key", keyText(reservation.key()));
            details.put("downgradedLoaded", Long.toString(oldLoaded));
            notices.add(new Notice(LedgerCodes.PRESENT_MISMATCH,
                    LedgerCodes.KEY_LOADED_DOWNGRADED, Severity.WARN, details));
        }
    }

    void recomputeConsistency(LedgerMatchResolver resolver, List<Notice> notices) {
        inconsistent = false;
        if (usable.isEmpty()) {
            return;
        }
        Set<ResourceKey> keys = new LinkedHashSet<>();
        for (StorageSnapshot snapshot : usable.values()) {
            for (StorageEntry entry : snapshot.entries()) {
                keys.add(entry.key());
            }
        }
        for (Reservation reservation : reservations.values()) {
            keys.add(reservation.key());
        }
        for (ClaimHold hold : holds.values()) {
            keys.add(hold.key());
        }
        for (InFlight note : inFlight.values()) {
            keys.add(note.key());
        }
        for (ResourceKey key : keys) {
            boolean bad = false;
            try {
                long observed = observed(key, MatchMode.EXACT, resolver);
                long hand = onHand(key, MatchMode.EXACT, resolver);
                long flight = inFlightAmount(key, MatchMode.EXACT, resolver);
                long result;
                try {
                    result = Math.subtractExact(Math.subtractExact(observed, hand), flight);
                } catch (ArithmeticException overflow) {
                    inconsistent = true;
                    bad = true;
                    result = 0L;
                }
                if (result < 0L) {
                    bad = true;
                }
            } catch (ReservationDeniedException failure) {
                if (!LedgerCodes.INCONSISTENT.equals(failure.errorCode())) {
                    throw failure;
                }
                bad = true;
            }
            if (bad) {
                inconsistent = true;
                notices.add(new Notice(LedgerCodes.INCONSISTENT, LedgerCodes.KEY_INCONSISTENT,
                        Severity.ERROR, Map.of("key", keyText(key))));
            }
        }
    }

    void applyReplay(LedgerRecords.Parsed record) {
        String op = record.op();
        if (LedgerRecords.RESERVE.equals(op)) {
            Reservation r = requireReservation(record);
            if (reservations.containsKey(r.id())
                    || !validInitialReservation(r, record.wholeUnitOnly())) {
                throw new IllegalArgumentException("invalid initial reservation");
            }
            putReservation(r);
            if (record.wholeUnitOnly()) {
                wholeUnitOnly.add(r.id());
            }
            return;
        }
        if (LedgerRecords.INFLIGHT_NOTE.equals(op)) {
            if (record.instructionId() == null || record.key() == null || record.amount() == null
                    || record.amount() <= 0L) {
                throw new IllegalArgumentException("invalid in-flight note");
            }
            InFlight existing = inFlight.get(record.instructionId());
            if (existing != null) {
                if (!existing.key().equals(record.key())
                        || existing.amount() != record.amount()) {
                    throw new IllegalArgumentException("conflicting in-flight note");
                }
                return;
            }
            inFlight.put(record.instructionId(), new InFlight(record.instructionId(),
                    record.key(), record.amount(), record.atTick()));
            return;
        }
        if (LedgerRecords.INFLIGHT_CLEAR.equals(op)) {
            if (record.instructionId() == null || inFlight.remove(record.instructionId()) == null) {
                throw new IllegalArgumentException("in-flight clear without matching note");
            }
            return;
        }
        if (LedgerRecords.CLAIM_CREATE.equals(op)
                || LedgerRecords.CLAIM_DELIVER.equals(op)
                || LedgerRecords.CLAIM_CONSUME.equals(op)
                || LedgerRecords.CLAIM_RELEASE.equals(op)
                || LedgerRecords.CLAIM_LOSE.equals(op)) {
            applyClaimReplay(op, requireClaim(record));
            return;
        }
        Reservation next = requireReservation(record);
        Reservation old = reservations.get(next.id());
        if (old == null || !validReservationReplay(op, old, next, record.wholeUnitOnly(),
                expired.contains(old.id()))) {
            throw new IllegalArgumentException("illegal reservation transition");
        }
        putReservation(next);
        if (LedgerRecords.EXPIRE.equals(op)) {
            expired.add(next.id());
        }
    }

    private static Reservation requireReservation(LedgerRecords.Parsed record) {
        if (record.reservation() == null) {
            throw new IllegalArgumentException("missing reservation snapshot");
        }
        return record.reservation();
    }

    private static SupplyClaim requireClaim(LedgerRecords.Parsed record) {
        if (record.claim() == null) {
            throw new IllegalArgumentException("missing claim snapshot");
        }
        return record.claim();
    }

    private void applyClaimReplay(String op, SupplyClaim next) {
        SupplyClaim old = claims.get(next.claimId());
        if (LedgerRecords.CLAIM_CREATE.equals(op)) {
            if (old != null || next.state() != ClaimState.PENDING
                    || next.deliveredAmount() != 0L || next.consumedAmount() != 0L
                    || next.deliveryStorage() != null) {
                throw new IllegalArgumentException("invalid initial claim");
            }
            putClaim(next);
            return;
        }
        if (old == null || !sameClaimIdentity(old, next)
                || next.updatedAtTick() < old.updatedAtTick()) {
            throw new IllegalArgumentException("illegal claim transition identity");
        }
        if (LedgerRecords.CLAIM_DELIVER.equals(op)) {
            if ((old.state() != ClaimState.PENDING && old.state() != ClaimState.AVAILABLE)
                    || next.state() != ClaimState.AVAILABLE
                    || next.deliveredAmount() <= old.deliveredAmount()
                    || next.consumedAmount() != old.consumedAmount()) {
                throw new IllegalArgumentException("illegal deliver transition");
            }
        } else if (LedgerRecords.CLAIM_CONSUME.equals(op)) {
            long deltaConsumed;
            try {
                deltaConsumed = Math.subtractExact(next.consumedAmount(), old.consumedAmount());
            } catch (ArithmeticException failure) {
                throw new IllegalArgumentException("invalid claim consumption", failure);
            }
            long expectedDelivered;
            try {
                expectedDelivered = Math.subtractExact(old.deliveredAmount(), deltaConsumed);
            } catch (ArithmeticException failure) {
                throw new IllegalArgumentException("invalid claim consumption", failure);
            }
            ClaimState expectedState = next.consumedAmount() == next.amount()
                    ? ClaimState.CONSUMED : ClaimState.AVAILABLE;
            if (old.state() != ClaimState.AVAILABLE || deltaConsumed <= 0L
                    || next.deliveredAmount() != expectedDelivered
                    || next.state() != expectedState
                    || !Objects.equals(next.deliveryStorage(), old.deliveryStorage())) {
                throw new IllegalArgumentException("illegal consume transition");
            }
        } else {
            ClaimState expected = LedgerRecords.CLAIM_RELEASE.equals(op)
                    ? ClaimState.RELEASED : ClaimState.LOST;
            if ((old.state() != ClaimState.PENDING && old.state() != ClaimState.AVAILABLE)
                    || next.state() != expected
                    || next.deliveredAmount() != old.deliveredAmount()
                    || next.consumedAmount() != old.consumedAmount()
                    || !Objects.equals(next.deliveryStorage(), old.deliveryStorage())) {
                throw new IllegalArgumentException("illegal claim close transition");
            }
        }
        putClaim(next);
    }

    private static boolean sameClaimIdentity(SupplyClaim old, SupplyClaim next) {
        return old.parentTaskId().equals(next.parentTaskId())
                && old.childTaskId().equals(next.childTaskId())
                && old.key().equals(next.key()) && old.amount() == next.amount();
    }

    private static boolean validInitialReservation(Reservation r, boolean wholeUnitOnly) {
        if (r.reservedAmount() <= 0L || r.loadedAmount() != 0L || r.confirmedAmount() != 0L
                || r.releasedAmount() != 0L || r.lostAmount() != 0L
                || r.state() != ReservationState.RESERVED) {
            return false;
        }
        if (r.expiresAtTick() != 0L && r.expiresAtTick() <= r.updatedAtTick()) {
            return false;
        }
        SlotRef slot = r.sourceSlot();
        if (r.kind() == ReservationKind.STOCK || r.kind() == ReservationKind.TOOL) {
            if (slot == null || slot.index() < 0) {
                return false;
            }
        } else if (r.kind() == ReservationKind.SUPPLY) {
            if (slot != null) {
                return false;
            }
        } else if (r.kind() == ReservationKind.OUTPUT) {
            if (slot != null && slot.index() < 0) {
                return false;
            }
        }
        if (wholeUnitOnly && r.key() instanceof FluidKey
                && (r.reservedAmount() <= 0L || r.reservedAmount() % 1000L != 0L)) {
            return false;
        }
        return true;
    }

    private boolean validReservationReplay(String op, Reservation old, Reservation next,
            boolean wholeFlag, boolean alreadyExpired) {
        if (!old.id().equals(next.id()) || !old.taskId().equals(next.taskId())
                || old.kind() != next.kind() || !old.key().equals(next.key())
                || old.reservedAmount() != next.reservedAmount()
                || !Objects.equals(old.sourceSlot(), next.sourceSlot())
                || old.expiresAtTick() != next.expiresAtTick()
                || (old.state() != ReservationState.RESERVED
                        && old.state() != ReservationState.LOADED)
                || next.updatedAtTick() < old.updatedAtTick()
                || next.confirmedAmount() < old.confirmedAmount()
                || next.releasedAmount() < old.releasedAmount()
                || next.lostAmount() < old.lostAmount()
                || wholeFlag != wholeUnitOnly.contains(old.id())) {
            return false;
        }
        long remaining = next.remaining();
        if (next.loadedAmount() > remaining || next.state() != stateFor(remaining,
                next.loadedAmount(), next.confirmedAmount(), next.lostAmount())) {
            return false;
        }
        long deltaConfirmed = next.confirmedAmount() - old.confirmedAmount();
        long deltaReleased = next.releasedAmount() - old.releasedAmount();
        long deltaLost = next.lostAmount() - old.lostAmount();
        boolean wholeFluid = wholeFlag && old.key() instanceof FluidKey;
        if (LedgerRecords.MARK_LOADED.equals(op)) {
            long deltaLoaded = next.loadedAmount() - old.loadedAmount();
            return deltaLoaded > 0L && (next.loadedAmount() == addExact(old.loadedAmount(),
                    deltaLoaded)) && deltaConfirmed == 0L && deltaReleased == 0L
                    && deltaLost == 0L && (!wholeFluid || deltaLoaded % 1000L == 0L);
        }
        if (LedgerRecords.CONFIRM.equals(op)) {
            long expectedLoaded = Math.max(0L, old.loadedAmount() - deltaConfirmed);
            return deltaConfirmed > 0L && deltaReleased == 0L && deltaLost == 0L
                    && next.loadedAmount() == expectedLoaded
                    && (!wholeFluid || deltaConfirmed % 1000L == 0L);
        }
        if (LedgerRecords.RELEASE.equals(op)) {
            return deltaReleased > 0L && deltaConfirmed == 0L && deltaLost == 0L
                    && next.loadedAmount() == old.loadedAmount()
                    && (!wholeFluid || deltaReleased % 1000L == 0L);
        }
        if (LedgerRecords.MARK_LOST.equals(op)) {
            long expectedLoaded = Math.max(0L, old.loadedAmount() - deltaLost);
            return deltaLost > 0L && deltaConfirmed == 0L && deltaReleased == 0L
                    && next.loadedAmount() == expectedLoaded
                    && (!wholeFluid || deltaLost % 1000L == 0L);
        }
        if (LedgerRecords.EXPIRE.equals(op)) {
            if (alreadyExpired || old.expiresAtTick() <= 0L
                    || next.updatedAtTick() < old.expiresAtTick()
                    || deltaConfirmed != 0L || deltaLost != 0L
                    || next.loadedAmount() != old.loadedAmount()) {
                return false;
            }
            long expectedRelease = Math.max(0L, old.remaining() - old.loadedAmount());
            return deltaReleased == expectedRelease
                    && (!wholeFluid || expectedRelease % 1000L == 0L);
        }
        return false;
    }

    static String keyText(ResourceKey key) {
        String text = key.canonical();
        return text.length() <= 160 ? text : text.substring(0, 160);
    }
}
