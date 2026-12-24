package com.gtnhrts.rts.core.ledger;

import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceKey;

/** Pure equivalent-resource matcher for RECIPE_EQUIVALENT and ORE_EQUIVALENT modes. */
public interface LedgerMatchResolver {

    boolean matches(ResourceKey held, ResourceKey requested, MatchMode mode);
}
