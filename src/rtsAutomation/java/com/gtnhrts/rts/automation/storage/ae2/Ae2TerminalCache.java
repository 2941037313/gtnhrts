package com.gtnhrts.rts.automation.storage.ae2;

import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Read-only confirmation cache keyed by server-confirmed grid identity (world-scoped). Only a
 * CONFIRMED AE2_TERMINAL snapshot can replace an entry; UNKNOWN/permission/range/interrupted/
 * timeout never clears or overwrites. A confirmed empty snapshot clears only that grid's cached
 * entries. A per-grid revision high-water mark prevents an older snapshot from resurrecting after
 * a confirmed empty. This cache is for UI/probe only, never execution/receipt evidence.
 */
public final class Ae2TerminalCache {

    private final Map<Ae2GridKey, StorageSnapshot> snapshots = new HashMap<>();
    private final Map<Ae2GridKey, Long> highWaterRevisions = new HashMap<>();

    /** Main-thread/single-writer. Returns true only when the snapshot was accepted. */
    public boolean commit(Ae2TerminalIdentity identity, StorageSnapshot snapshot) {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(snapshot, "snapshot");
        if (snapshot.source() != Source.AE2_TERMINAL || snapshot.confidence() != Confidence.CONFIRMED
                || !snapshot.id().equals(identity.storageId())) {
            return false;
        }
        Ae2GridKey grid = identity.grid();
        Long high = highWaterRevisions.get(grid);
        if (high != null && snapshot.revision() < high) {
            return false;
        }
        if (snapshot.entries().isEmpty()) {
            snapshots.remove(grid);
            highWaterRevisions.put(grid, snapshot.revision());
            return true;
        }
        snapshots.put(grid, snapshot);
        highWaterRevisions.put(grid, snapshot.revision());
        return true;
    }

    public Optional<StorageSnapshot> get(Ae2GridKey grid) {
        if (grid == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(snapshots.get(grid));
    }

    public boolean contains(Ae2GridKey grid) {
        return grid != null && snapshots.containsKey(grid);
    }

    public int size() {
        return snapshots.size();
    }

    public List<Ae2GridKey> grids() {
        List<Ae2GridKey> keys = new ArrayList<>(snapshots.keySet());
        keys.sort((left, right) -> {
            int byWorld = left.worldKey().compareTo(right.worldKey());
            return byWorld != 0 ? byWorld : left.gridIdentity().compareTo(right.gridIdentity());
        });
        return Collections.unmodifiableList(keys);
    }

    public void clear() {
        snapshots.clear();
        highWaterRevisions.clear();
    }

    /** Snapshot only if its id matches the supplied bound identity (read-only convenience). */
    public Optional<StorageSnapshot> get(Ae2TerminalIdentity identity) {
        if (identity == null) {
            return Optional.empty();
        }
        StorageId expected = identity.storageId();
        return get(identity.grid()).filter(snapshot -> snapshot.id().equals(expected));
    }
}
