package com.gtnhrts.rts.core.command;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.core.store.Journal;
import java.util.List;
import java.util.Objects;

/**
 * Adapter from the command log port to P009's append-only {@code journal/intent} stream. It passes
 * lines through without interpreting or truncating them; the bus filters records by
 * {@code record=command}. Shared-stream records belonging to other owners are never rewritten.
 */
public final class JournalCommandLog implements CommandLog {

    private final Journal journal;

    public JournalCommandLog(Journal journal) {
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
