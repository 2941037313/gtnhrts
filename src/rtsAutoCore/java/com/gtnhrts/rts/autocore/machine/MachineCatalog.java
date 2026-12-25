package com.gtnhrts.rts.autocore.machine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/** Immutable, deterministically ordered machine catalog. */
public record MachineCatalog(String catalogId, long revision, List<MachineCatalogEntry> entries) {

    private static final Comparator<MachineCatalogEntry> BY_ID =
            Comparator.comparing(MachineCatalogEntry::machineId);

    public MachineCatalog {
        Objects.requireNonNull(catalogId, "catalogId");
        if (catalogId.isEmpty()) {
            throw new IllegalArgumentException("catalogId must not be empty");
        }
        if (revision < 0L) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        Objects.requireNonNull(entries, "entries");
        List<MachineCatalogEntry> copy = new ArrayList<>(entries.size());
        for (MachineCatalogEntry entry : entries) {
            copy.add(Objects.requireNonNull(entry, "entry"));
        }
        copy.sort(BY_ID);
        for (int i = 1; i < copy.size(); i++) {
            if (copy.get(i - 1).machineId().equals(copy.get(i).machineId())) {
                throw new IllegalArgumentException("duplicate machineId in catalog");
            }
        }
        entries = List.copyOf(copy);
    }

    public Optional<MachineCatalogEntry> byId(String machineId) {
        if (machineId == null) {
            return Optional.empty();
        }
        int lo = 0;
        int hi = entries.size() - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int cmp = entries.get(mid).machineId().compareTo(machineId);
            if (cmp == 0) {
                return Optional.of(entries.get(mid));
            }
            if (cmp < 0) {
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return Optional.empty();
    }

    public List<MachineCatalogEntry> byGroup(String machineGroup) {
        if (machineGroup == null) {
            return List.of();
        }
        List<MachineCatalogEntry> result = new ArrayList<>();
        for (MachineCatalogEntry entry : entries) {
            if (entry.spec().machineGroup().equals(machineGroup)) {
                result.add(entry);
            }
        }
        return Collections.unmodifiableList(result);
    }

    /** All entries containing this exact signature, ordered by machineId. */
    public List<MachineCatalogEntry> bySignature(MachineSignature signature) {
        if (signature == null) {
            return List.of();
        }
        List<MachineCatalogEntry> result = new ArrayList<>();
        for (MachineCatalogEntry entry : entries) {
            if (entry.signatures().contains(signature)) {
                result.add(entry);
            }
        }
        return Collections.unmodifiableList(result);
    }

    /** Entries with at least one signature matching the raw identity, ordered by machineId. */
    public List<MachineCatalogEntry> matching(String blockId, String stateKey, String typeId) {
        List<MachineCatalogEntry> result = new ArrayList<>();
        for (MachineCatalogEntry entry : entries) {
            if (entry.matches(blockId, stateKey, typeId)) {
                result.add(entry);
            }
        }
        return Collections.unmodifiableList(result);
    }

    public Set<String> groups() {
        TreeSet<String> groups = new TreeSet<>();
        for (MachineCatalogEntry entry : entries) {
            groups.add(entry.spec().machineGroup());
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(groups));
    }
}
