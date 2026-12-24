package com.gtnhrts.rts.api.migrate;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import java.nio.file.Path;
import java.util.Optional;

/** Capability view handed to one importer. Actual writes only occur in APPLY and always go through P009. */
public interface ImportContext {
    String importId();
    ImportKind kind();
    ImportMode mode();
    long atMs();
    Path sourceRoot();
    String targetScope();
    ScopeId targetScopeId();
    ConflictPolicy onConflict();
    <T> Optional<T> read(DataKey key, Codec<T> codec);
    <T> WriteResult put(DataKey key, Codec<T> codec, T value);
    void reportCounts(int records, int accepted, int skipped, int conflicts, int rejected);
    DiagnosticSink diagnostics();

    record WriteResult(DataKey targetKey, String checksum, boolean written, boolean conflict) {}
}
