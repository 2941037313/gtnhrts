package com.gtnhrts.rts.architect.blueprint.capture;

import com.gtnhrts.rts.autocore.machine.MachineCatalog;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Read-only P054 catalog lookup by raw block identity and tile type id. A single exact catalog
 * match yields the machine entry; zero or multiple matches never guess a machine model.
 */
public final class MachineCatalogLookup {

    public enum Status {
        MATCHED,
        UNMATCHED,
        AMBIGUOUS
    }

    public record Result(Status status, Optional<MachineCatalogEntry> entry, List<String> candidateIds) {

        public Result {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(entry, "entry");
            Objects.requireNonNull(candidateIds, "candidateIds");
            candidateIds = List.copyOf(candidateIds);
            if (status == Status.MATCHED && entry.isEmpty()) {
                throw new IllegalArgumentException("MATCHED requires an entry");
            }
            if (status != Status.MATCHED && entry.isPresent()) {
                throw new IllegalArgumentException("only MATCHED carries an entry");
            }
        }

        public boolean matched() {
            return status == Status.MATCHED;
        }
    }

    private final MachineCatalog catalog;

    public MachineCatalogLookup(MachineCatalog catalog) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
    }

    public MachineCatalog catalog() {
        return catalog;
    }

    /**
     * @param blockId raw block registry id from the snapshot
     * @param stateKey raw block state key from the snapshot
     * @param typeId stable tile/type id, empty when there is no tile
     */
    public Result lookup(String blockId, String stateKey, String typeId) {
        Objects.requireNonNull(blockId, "blockId");
        Objects.requireNonNull(stateKey, "stateKey");
        Objects.requireNonNull(typeId, "typeId");
        if (blockId.isEmpty()) {
            throw new IllegalArgumentException("blockId must not be empty");
        }
        String observedType = typeId.isEmpty() ? null : typeId;
        List<MachineCatalogEntry> candidates = catalog.matching(blockId, stateKey, observedType);
        if (candidates.isEmpty()) {
            return new Result(Status.UNMATCHED, Optional.empty(), List.of());
        }
        List<String> ids = new ArrayList<>();
        for (MachineCatalogEntry entry : candidates) {
            ids.add(entry.machineId());
        }
        ids.sort(String::compareTo);
        if (candidates.size() == 1) {
            return new Result(Status.MATCHED, Optional.of(candidates.get(0)), ids);
        }
        return new Result(Status.AMBIGUOUS, Optional.empty(), ids);
    }
}
