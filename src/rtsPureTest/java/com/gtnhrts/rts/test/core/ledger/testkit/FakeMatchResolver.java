package com.gtnhrts.rts.test.core.ledger.testkit;

import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.core.ledger.LedgerMatchResolver;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Explicit synthetic equivalence groups for RECIPE_EQUIVALENT / ORE_EQUIVALENT tests. */
public final class FakeMatchResolver implements LedgerMatchResolver {

    private final List<Set<ResourceKey>> groups = new ArrayList<>();
    public int calls;

    public FakeMatchResolver group(ResourceKey... keys) {
        Set<ResourceKey> set = new LinkedHashSet<>();
        for (ResourceKey key : keys) {
            set.add(key);
        }
        groups.add(set);
        return this;
    }

    @Override
    public boolean matches(ResourceKey held, ResourceKey requested, MatchMode mode) {
        calls++;
        if (mode == MatchMode.EXACT) {
            return held.equals(requested);
        }
        for (Set<ResourceKey> group : groups) {
            if (group.contains(held) && group.contains(requested)) {
                return true;
            }
        }
        return false;
    }
}
