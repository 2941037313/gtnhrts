package com.gtnhrts.rts.test.core.ledger.testkit;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.core.ledger.LedgerLog;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Deterministic ledger log double with optional append failure and raw-line injection. */
public final class InMemoryLedgerLog implements LedgerLog {

    private final Map<ScopeId, List<String>> byScope = new LinkedHashMap<>();
    public boolean failNextAppend;
    public int appendAttempts;
    public int successfulAppends;

    @Override
    public void append(ScopeId scope, String line) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(line, "line");
        appendAttempts++;
        if (failNextAppend) {
            failNextAppend = false;
            throw new IllegalStateException("injected ledger append failure");
        }
        byScope.computeIfAbsent(scope, ignored -> new ArrayList<>()).add(line);
        successfulAppends++;
    }

    @Override
    public List<String> replay(ScopeId scope) {
        Objects.requireNonNull(scope, "scope");
        return new ArrayList<>(byScope.getOrDefault(scope, List.of()));
    }

    public List<String> lines() {
        List<String> all = new ArrayList<>();
        for (List<String> lines : byScope.values()) {
            all.addAll(lines);
        }
        return all;
    }

    public int lineCount(ScopeId scope) {
        return byScope.getOrDefault(scope, List.of()).size();
    }
}
