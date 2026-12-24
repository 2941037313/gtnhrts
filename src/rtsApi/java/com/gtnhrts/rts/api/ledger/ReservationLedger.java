package com.gtnhrts.rts.api.ledger;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.List;
import java.util.Optional;

/**
 * The only public ledger write path. All failures are ReservationDeniedException(RTS-RES-NNN)
 * with no side effects. Receipts, not intents or caches, are the source of truth.
 */
public interface ReservationLedger {

    Reservation reserve(ReservationRequest request, long tick);

    Reservation markLoaded(ReservationId id, long amount, long tick);

    Reservation confirm(ReservationId id, long amount, long tick);

    Reservation release(ReservationId id, long amount, String reasonKey, long tick);

    Reservation markLost(ReservationId id, long amount, String reasonKey, long tick);

    long available(ResourceKey key, MatchMode match, long tick);

    Optional<Reservation> findReservation(ReservationId id);

    List<Reservation> reservations(TaskId taskId);

    void noteInFlight(InstructionId instructionId, ResourceKey key, long amount, long tick);

    void clearInFlight(InstructionId instructionId, long tick);

    SupplyClaim createClaim(
            TaskId parentTaskId, TaskId childTaskId, ResourceKey key, long amount, long tick);

    SupplyClaim deliverClaim(ReservationId claimId, long amount, StorageId storageId, long tick);

    SupplyClaim consumeClaim(ReservationId claimId, long amount, long tick);

    SupplyClaim releaseClaim(ReservationId claimId, long amount, String reasonKey, long tick);

    SupplyClaim loseClaim(ReservationId claimId, long amount, String reasonKey, long tick);

    Optional<SupplyClaim> findClaim(ReservationId claimId);

    List<SupplyClaim> claimsOfParent(TaskId parentTaskId);

    void observe(StorageSnapshot snapshot);

    void rebuild(long tick);
}
