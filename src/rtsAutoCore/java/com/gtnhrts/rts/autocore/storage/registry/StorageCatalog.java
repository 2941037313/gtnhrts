package com.gtnhrts.rts.autocore.storage.registry;

import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;

/** Immutable, deterministically ordered read model for one scope/dimension/revision. */
public record StorageCatalog(
        String scopeKey,
        int dimension,
        long worldRevision,
        long observedAtTick,
        long revision,
        List<StorageCatalogEntry> entries,
        List<String> diagnosticCodes,
        boolean truncated,
        boolean partialCoverage) {

    private static final Comparator<StorageCatalogEntry> ORDER = Comparator
            .comparingInt((StorageCatalogEntry entry) -> entry.anchor().x())
            .thenComparingInt(entry -> entry.anchor().y())
            .thenComparingInt(entry -> entry.anchor().z())
            .thenComparing(StorageCatalogEntry::providerId)
            .thenComparing(entry -> entry.id().value());

    public StorageCatalog {
        if (scopeKey == null || scopeKey.trim().isEmpty()) {
            throw new IllegalArgumentException("scopeKey must not be blank");
        }
        if (worldRevision < 0L || observedAtTick < 0L || revision < 0L) {
            throw new IllegalArgumentException("revision/ticks must be >= 0");
        }
        Objects.requireNonNull(entries, "entries");
        List<StorageCatalogEntry> copy = new ArrayList<>(entries.size());
        for (StorageCatalogEntry entry : entries) {
            if (entry == null) {
                throw new IllegalArgumentException("entries must not contain null");
            }
            if (entry.worldRevision() != worldRevision) {
                throw new IllegalArgumentException("entry worldRevision must match catalogue");
            }
            copy.add(entry);
        }
        copy.sort(ORDER);
        entries = List.copyOf(copy);
        Objects.requireNonNull(diagnosticCodes, "diagnosticCodes");
        TreeSet<String> codes = new TreeSet<>();
        for (String code : diagnosticCodes) {
            if (code == null || code.trim().isEmpty()) {
                throw new IllegalArgumentException("diagnosticCodes must not contain blank");
            }
            codes.add(code);
        }
        diagnosticCodes = List.copyOf(codes);
    }

    public Optional<StorageCatalogEntry> find(StorageId id) {
        if (id == null) {
            return Optional.empty();
        }
        for (StorageCatalogEntry entry : entries) {
            if (entry.id().equals(id)) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    public Optional<StorageCatalogEntry> at(BlockPos pos) {
        if (pos == null) {
            return Optional.empty();
        }
        for (StorageCatalogEntry entry : entries) {
            if (entry.blocks().contains(pos)) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    public Optional<StorageCatalogEntry> at(WorldPos pos) {
        return pos == null || pos.dimension() != dimension ? Optional.empty() : at(pos.pos());
    }

    public StorageCatalog withEntries(List<StorageCatalogEntry> newEntries, List<String> newDiagnostics,
            boolean newTruncated, boolean newPartial, long newRevision, long newObservedAtTick) {
        return new StorageCatalog(scopeKey, dimension, worldRevision, newObservedAtTick, newRevision,
                newEntries, newDiagnostics, newTruncated, newPartial);
    }

    public StorageCatalog withDiagnosticCode(String code) {
        LinkedHashSet<String> codes = new LinkedHashSet<>(diagnosticCodes);
        codes.add(code);
        return new StorageCatalog(scopeKey, dimension, worldRevision, observedAtTick, revision, entries,
                new ArrayList<>(codes), truncated, partialCoverage);
    }
}
