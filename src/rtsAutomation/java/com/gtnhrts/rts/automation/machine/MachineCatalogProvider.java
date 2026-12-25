package com.gtnhrts.rts.automation.machine;

import com.gtnhrts.rts.autocore.machine.MachineCatalog;
import com.gtnhrts.rts.autocore.machine.MachineCatalogCoverage;
import java.util.Objects;

/**
 * Main-thread owner of the frozen machine catalog. One immutable instance is reused for as
 * long as the requested catalogRevision is unchanged.
 */
public final class MachineCatalogProvider {

    private final long catalogRevision;
    private final MachineCatalog fixedCatalog;
    private MachineCatalog cached;

    public MachineCatalogProvider() {
        this(MachineCatalogTable.CATALOG_REVISION);
    }

    public MachineCatalogProvider(long catalogRevision) {
        if (catalogRevision < 0L) {
            throw new IllegalArgumentException("catalogRevision must be >= 0");
        }
        this.catalogRevision = catalogRevision;
        this.fixedCatalog = null;
    }

    /** Embedding overload for callers that already own an immutable catalog revision. */
    public MachineCatalogProvider(MachineCatalog fixedCatalog) {
        this.fixedCatalog = Objects.requireNonNull(fixedCatalog, "fixedCatalog");
        this.catalogRevision = fixedCatalog.revision();
        this.cached = fixedCatalog;
    }

    public long catalogRevision() {
        return catalogRevision;
    }

    public MachineCatalog current() {
        if (fixedCatalog != null) {
            return fixedCatalog;
        }
        if (cached == null) {
            cached = MachineCatalogTable.catalog(catalogRevision);
        }
        return cached;
    }

    public MachineCatalogCoverage coverage() {
        return MachineCatalogCoverage.compare(MachineCatalogTable.expectedGroups(), current());
    }
}
