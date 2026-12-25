package com.gtnhrts.rts.addons.crops.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Rebuilds a catalog on demand from a mandatory base source plus optional sources (CropsNH).
 * Disabled registries load/probe nothing and return an explicit DISABLED catalog. Every call is
 * fresh: there is no static cache and no change to any P122/P124 data when disabling.
 */
public final class CropCatalogRegistry {

    private final CropDataSource baseSource;
    private final List<CropDataSource> optionalSources;
    private final boolean enabled;

    public CropCatalogRegistry(CropDataSource baseSource, Collection<CropDataSource> optionalSources,
            boolean enabled) {
        this.baseSource = Objects.requireNonNull(baseSource, "baseSource");
        Objects.requireNonNull(optionalSources, "optionalSources");
        List<CropDataSource> copy = new ArrayList<>();
        for (CropDataSource source : optionalSources) {
            copy.add(Objects.requireNonNull(source, "optional source"));
        }
        copy.sort(Comparator.comparing(CropCatalogRegistry::safeSourceId));
        this.optionalSources = List.copyOf(copy);
        this.enabled = enabled;
    }

    public CropCatalogRegistry(CropDataSource baseSource, Collection<CropDataSource> optionalSources) {
        this(baseSource, optionalSources, true);
    }

    public static CropCatalogRegistry disabled(CropDataSource baseSource) {
        return new CropCatalogRegistry(baseSource, List.of(), false);
    }

    public boolean enabled() {
        return enabled;
    }

    public CropCatalog catalog() {
        if (!enabled) {
            return CropCatalog.disabled();
        }
        CropDataSource.Snapshot base = loadSafely(baseSource);
        if (base.status() != CropDataSource.Status.READY) {
            return CropCatalog.build(List.of(base));
        }
        List<CropDataSource.Snapshot> snapshots = new ArrayList<>();
        snapshots.add(base);
        for (CropDataSource optional : optionalSources) {
            snapshots.add(loadSafely(optional));
        }
        return CropCatalog.build(snapshots);
    }

    private static CropDataSource.Snapshot loadSafely(CropDataSource source) {
        String id = safeSourceId(source);
        try {
            CropDataSource.Snapshot snapshot = source.load();
            if (snapshot == null) {
                return CropDataSource.Snapshot.unavailable(id, "unknown", "sourceLoadReturnedNull:" + id);
            }
            if (!id.equals(snapshot.sourceId())) {
                return CropDataSource.Snapshot.unavailable(id, "unknown",
                        "sourceIdMismatch:" + snapshot.sourceId());
            }
            return snapshot;
        } catch (RuntimeException | LinkageError failure) {
            return CropDataSource.Snapshot.unavailable(id, "unknown", "sourceLoadFailed:" + id);
        }
    }

    private static String safeSourceId(CropDataSource source) {
        try {
            String id = source.sourceId();
            CropSpecies.validateSourceId(id);
            return id;
        } catch (RuntimeException invalid) {
            return "unknown";
        }
    }
}
