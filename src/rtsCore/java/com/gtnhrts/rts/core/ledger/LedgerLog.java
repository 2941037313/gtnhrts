package com.gtnhrts.rts.core.ledger;

import com.gtnhrts.rts.api.data.ScopeId;
import java.util.List;

/** Append-only ledger recording port. */
public interface LedgerLog {

    void append(ScopeId scope, String line);

    List<String> replay(ScopeId scope);
}
