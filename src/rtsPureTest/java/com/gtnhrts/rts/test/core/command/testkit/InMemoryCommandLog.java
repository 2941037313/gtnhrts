package com.gtnhrts.rts.test.core.command.testkit;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.core.command.CommandLog;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Deterministic in-memory command log with one-shot append failures for recovery tests. */
public final class InMemoryCommandLog implements CommandLog {

    private final Map<ScopeId, List<String>> lines = new LinkedHashMap<>();
    private final Set<Integer> failingAppendCalls = new HashSet<>();
    private int appendCalls;
    private int replayCalls;
    private boolean failAllAppends;
    private boolean failReplay;

    @Override
    public void append(ScopeId scope, String line) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(line, "line");
        appendCalls++;
        if (failAllAppends || failingAppendCalls.remove(appendCalls)) {
            throw new IllegalStateException("injected command-log append failure at " + appendCalls);
        }
        lines.computeIfAbsent(scope, ignored -> new ArrayList<>()).add(line);
    }

    @Override
    public List<String> replay(ScopeId scope) {
        Objects.requireNonNull(scope, "scope");
        replayCalls++;
        if (failReplay) {
            throw new IllegalStateException("injected command-log replay failure");
        }
        return List.copyOf(lines.getOrDefault(scope, List.of()));
    }

    /** Makes the next append call fail; the failing call does not write a line. */
    public void failNextAppend() {
        failingAppendCalls.add(appendCalls + 1);
    }

    /** Makes the append call at the given one-based sequence fail. */
    public void failAppendAt(int oneBasedCallNumber) {
        if (oneBasedCallNumber <= appendCalls) {
            throw new IllegalArgumentException("call already happened");
        }
        failingAppendCalls.add(oneBasedCallNumber);
    }

    public void failAllAppends(boolean fail) {
        this.failAllAppends = fail;
    }

    public void setFailReplay(boolean fail) {
        this.failReplay = fail;
    }

    public int appendCalls() {
        return appendCalls;
    }

    public int replayCalls() {
        return replayCalls;
    }

    public List<String> storedLines(ScopeId scope) {
        return List.copyOf(lines.getOrDefault(scope, List.of()));
    }
}
