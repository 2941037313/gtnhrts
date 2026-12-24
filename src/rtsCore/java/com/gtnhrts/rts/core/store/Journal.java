package com.gtnhrts.rts.core.store;

import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.ScopeId;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public interface Journal {

    void begin(ScopeId scope, String changeSetId, List<DataKey> keys, Map<DataKey, String> expected);

    void put(ScopeId scope, String changeSetId, DataKey key, String newChecksum, Path stagedFile);

    void commit(ScopeId scope, String changeSetId, int count, String digest);

    boolean applied(ScopeId scope, String changeSetId);

    List<String> unapplied(ScopeId scope);

    void prune(ScopeId scope, int keep);

    void appendIntent(ScopeId scope, String jsonLine);

    List<String> replayIntents(ScopeId scope);

    void truncateIntents(ScopeId scope, long keepFromIndex);
}
