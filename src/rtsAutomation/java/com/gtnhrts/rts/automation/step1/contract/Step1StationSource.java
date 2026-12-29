package com.gtnhrts.rts.automation.step1.contract;

import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * W2 contract: read-only, world-scoped station/storage discovery facts for the first-step loop.
 * Implementations must return only currently observed, loaded facts and never invent targets.
 */
public interface Step1StationSource {

    /** Immutable snapshot of the latest refresh; empty when the world is unavailable. */
    Optional<Snapshot> snapshot();

    /** Resolve an explicit storage reference to a clickable target, or empty when unknown/stale. */
    Optional<InteractionTarget> targetFor(StorageRef ref);

    /** Resolve a station to a clickable target, or empty when the station is not interactable. */
    Optional<InteractionTarget> targetFor(Station station);

    /** Standing candidates for a target, nearest-first; empty when unreachable/unknown. */
    List<StandingSpot> standingSpots(InteractionTarget target);

    /** Latest observed world snapshot used for planning/navigation; empty when unavailable. */
    Optional<WorldSnapshot> worldSnapshot();

    /** Latest observed player feet position; empty when unavailable. */
    Optional<WorldPos> playerFeet();

    /** True while the last refresh observed the player's world and every returned fact is loaded. */
    boolean available();

    /** Bounded, user-facing status codes for the UI (unknown/unloaded/not-reachable/not-scanned). */
    List<String> statusCodes();

    record Snapshot(long worldRevision, long tick, Observation observation, List<Station> stations,
            List<StorageCatalogEntry> storageEntries, boolean complete, List<String> statusCodes) {
        public Snapshot {
            if (worldRevision < 0L || tick < 0L) {
                throw new IllegalArgumentException("negative snapshot revision");
            }
            if (observation == null) {
                throw new IllegalArgumentException("observation");
            }
            stations = stations == null ? List.of() : List.copyOf(stations);
            storageEntries = storageEntries == null ? List.of() : List.copyOf(storageEntries);
            statusCodes = statusCodes == null ? List.of() : List.copyOf(statusCodes);
        }
    }

    /**
     * Minimal storage catalog entry exposed to other first-step components. Counts remain unknown
     * until W3 performs a real window read; {@code knownCount} is therefore usually empty here.
     */
    record StorageCatalogEntry(String storageId, String providerId, String kind, String dimKey,
            int x, int y, int z, boolean reachable, OptionalInt knownCount, String reasonKey) {
        public StorageCatalogEntry {
            if (storageId == null || storageId.isEmpty()) throw new IllegalArgumentException("storageId");
            if (providerId == null) providerId = "";
            if (kind == null) kind = "";
            if (dimKey == null) dimKey = "";
            if (reasonKey == null) reasonKey = "";
            if (knownCount == null) knownCount = OptionalInt.empty();
        }
    }

    /** Usable stations from the latest snapshot, in deterministic order; empty when unavailable. */
    default List<Station> stations() {
        Snapshot snapshot = snapshot().orElse(null);
        return snapshot == null ? List.of() : snapshot.stations();
    }

    /** Optional helper used by callers that need a specific station by ID. */
    default Optional<Station> station(StationId id) {
        if (id == null) return Optional.empty();
        Snapshot snapshot = snapshot().orElse(null);
        if (snapshot == null) return Optional.empty();
        for (Station station : snapshot.stations()) {
            if (id.equals(station.id())) return Optional.of(station);
        }
        return Optional.empty();
    }

    /** Optional helper used by callers that need the closest usable crafting table station. */
    default Optional<Station> craftingTable() {
        Snapshot snapshot = snapshot().orElse(null);
        if (snapshot == null) return Optional.empty();
        for (Station station : snapshot.stations()) {
            if (station.spec() != null && "crafting.table".equals(station.spec().machineGroup())) {
                return Optional.of(station);
            }
        }
        return Optional.empty();
    }
}
