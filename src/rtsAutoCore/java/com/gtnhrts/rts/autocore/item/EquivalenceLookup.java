package com.gtnhrts.rts.autocore.item;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Set;

/** Read-only, caller-supplied explicit equivalence evidence; no implicit wildcard/fuzzy matching. */
public interface EquivalenceLookup {

    Set<String> oreNames(ItemKey key);

    Set<String> recipeGroups(ItemKey key);
}
