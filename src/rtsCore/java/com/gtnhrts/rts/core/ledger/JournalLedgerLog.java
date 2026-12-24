package com.gtnhrts.rts.core.ledger;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.core.store.Journal;
import java.util.List;
import java.util.Objects;

/** Adapts the P009 intent journal to the ledger recording port. */
public final class JournalLedgerLog implements LedgerLog {

    private final Journal journal;

    public JournalLedgerLog(Journal journal) {
        this.journal = Objects.requireNonNull(journal, "journal");
    }

    @Override
    public void append(ScopeId scope, String line) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(line, "line");
        journal.appendIntent(scope, line);
    }

    @Override
    public List<String> replay(ScopeId scope) {
        Objects.requireNonNull(scope, "scope");
        return journal.replayIntents(scope);
    }
}
