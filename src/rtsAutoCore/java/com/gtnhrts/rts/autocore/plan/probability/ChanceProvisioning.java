package com.gtnhrts.rts.autocore.plan.probability;

import com.gtnhrts.rts.api.recipe.*;
import java.util.*;

/** Pure basis-point classification and worst-case provision formula; no RNG/expectation. */
public final class ChanceProvisioning {
    private ChanceProvisioning() { }
    public static boolean guaranteed(int chanceBp) {
        validateChance(chanceBp);
        return chanceBp == 10_000;
    }
    /**
     * Worst-case count of successful batches for a probabilistic consumption:
     * batches &lt;= 0 → 0; otherwise 1 + ceil((batches - 1) * chanceBp / 10000).
     */
    public static int provision(int batches, int chanceBp) {
        validateChance(chanceBp);
        if (batches <= 0) return 0;
        long numerator = (long) (batches - 1) * chanceBp;
        long extra = (numerator + 9_999L) / 10_000L;
        long value = 1L + extra;
        if (value > Integer.MAX_VALUE) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": provision overflow");
        return (int) value;
    }
    public static List<OutputSpec> guaranteed(Recipe recipe) {
        List<OutputSpec> result = new ArrayList<>();
        for (OutputSpec output : objects(recipe).outputs()) if (output.guaranteed()) result.add(output);
        return List.copyOf(result);
    }
    public static List<OutputSpec> chanced(Recipe recipe) {
        List<OutputSpec> result = new ArrayList<>();
        for (OutputSpec output : objects(recipe).outputs()) if (!output.guaranteed()) result.add(output);
        return List.copyOf(result);
    }
    static Recipe objects(Recipe recipe) {
        if (recipe == null) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": recipe required");
        return recipe;
    }
    static void validateChance(int chanceBp) {
        if (chanceBp < 0 || chanceBp > 10_000)
            throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": chanceBp must be in [0,10000]");
    }
}
