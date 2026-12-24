package com.gtnhrts.rts.api.migrate;

import java.util.List;

/** Domain-specific migration extension point implemented by P144/P145, never by this framework package. */
public interface Importer {
    ImportKind kind();
    String id();
    List<ImportDiagnostic> dryRun(ImportContext ctx);
    ImportSummary apply(ImportContext ctx, ImportDecision decision);
}
