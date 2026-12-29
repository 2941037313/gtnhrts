package com.gtnhrts.rts.automation.step1.contract;

import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.world.Observation;
import java.util.Map;

/**
 * W3 contract: exact confirmed-stock view consumed by planning and crafting. A false {@link #known()}
 * must never be treated as zero stock; counts use exact ResourceKey (item id + meta + normalized NBT).
 */
public interface Step1StockSource {

    /** True only after the inventory has been observed and every included container read succeeded. */
    boolean known();

    /** Exact confirmed stock (player + storage); empty when unknown. Never null. */
    Map<ResourceKey, Integer> confirmedStock();

    /** Exact confirmed stock currently in the player inventory (never null; empty when unknown). */
    Map<ResourceKey, Integer> playerStock();

    /** Exact confirmed stock currently in discovered external storage (never null; empty when unknown). */
    Map<ResourceKey, Integer> storageStock();

    /** Monotonic revision bumped after any completed check/fetch/deposit; used for freshness checks. */
    long stockRevision();

    /** Observation backing the current stock view; unknown confidence when {@link #known()} is false. */
    Observation observation();

    /** Compact reason key when stock is not known; empty otherwise. */
    String unknownReasonKey();
}
