package com.gtnhrts.rts.automation.recipe.gt;

import com.gtnhrts.rts.api.recipe.RecipeFlag;
import java.util.*;

public final class GtMapPolicy {
    public enum Action { READ, SKIP, EXCLUDED_TO_OTHER, FAKE_ALLOWED, RECYCLE, DISASSEMBLY }
    public static final Set<String> SKIP = Set.of("scanner", "replicator", "massfab", "uuamplifier",
            "researchstation", "fakeassemblylineprocess", "fakecuttingsaw");
    public static final Set<String> FAKE_ALLOWED = Set.of("rockbreaker", "multiblockrockbreaker", "treefarm");
    public static final Set<String> EXCLUDED_TO_OTHER = Set.of("cokeoven", "industrialcokeoven",
            "cauldron", "industrialchisel");
    public static final String RECYCLE = "recycler";
    public static final Set<String> DISASSEMBLY = Set.of("disassembler");
    private GtMapPolicy() { }

    public static Action action(String mapKey) {
        if (mapKey == null) return Action.SKIP;
        if (SKIP.contains(mapKey)) return Action.SKIP;
        if (EXCLUDED_TO_OTHER.contains(mapKey)) return Action.EXCLUDED_TO_OTHER;
        if (RECYCLE.equals(mapKey)) return Action.RECYCLE;
        if (DISASSEMBLY.contains(mapKey)) return Action.DISASSEMBLY;
        if (FAKE_ALLOWED.contains(mapKey)) return Action.FAKE_ALLOWED;
        return Action.READ;
    }
    public static Set<RecipeFlag> flagsFor(String mapKey) {
        Action action = action(mapKey);
        if (action == Action.RECYCLE) return Set.of(RecipeFlag.RECYCLE);
        if (action == Action.DISASSEMBLY) return Set.of(RecipeFlag.DISASSEMBLY);
        return Set.of();
    }
}
