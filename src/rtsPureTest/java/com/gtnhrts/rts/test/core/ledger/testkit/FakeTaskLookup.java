package com.gtnhrts.rts.test.core.ledger.testkit;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.core.ledger.LedgerTaskLookup;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Mutable deterministic task relationship double. */
public final class FakeTaskLookup implements LedgerTaskLookup {

    private final Map<TaskId, ScopeId> scopes = new LinkedHashMap<>();
    private final Map<TaskId, TaskState> states = new LinkedHashMap<>();
    private final Set<String> links = new HashSet<>();
    public boolean throwOnExists;
    public boolean throwOnState;
    public boolean throwOnScope;
    public boolean throwOnDirect;

    public FakeTaskLookup add(TaskId id, ScopeId scope, TaskState state) {
        scopes.put(id, scope);
        states.put(id, state);
        return this;
    }

    public FakeTaskLookup link(TaskId parent, TaskId child) {
        links.add(parent.canonical() + ">" + child.canonical());
        return this;
    }

    public void setState(TaskId id, TaskState state) {
        states.put(id, state);
    }

    @Override
    public boolean exists(TaskId taskId) {
        if (throwOnExists) {
            throw new IllegalStateException("lookup unavailable");
        }
        return scopes.containsKey(taskId) && states.containsKey(taskId);
    }

    @Override
    public Optional<ScopeId> scopeOf(TaskId taskId) {
        if (throwOnScope) {
            throw new IllegalStateException("scope lookup unavailable");
        }
        return Optional.ofNullable(scopes.get(taskId));
    }

    @Override
    public boolean isDirectParentChild(TaskId parent, TaskId child) {
        if (throwOnDirect) {
            throw new IllegalStateException("parent lookup unavailable");
        }
        return links.contains(parent.canonical() + ">" + child.canonical());
    }

    @Override
    public TaskState state(TaskId taskId) {
        if (throwOnState) {
            throw new IllegalStateException("state lookup unavailable");
        }
        return states.get(taskId);
    }
}
