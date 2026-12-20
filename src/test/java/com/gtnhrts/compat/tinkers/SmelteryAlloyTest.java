package com.gtnhrts.compat.tinkers;

import com.gtnhrts.compat.tinkers.TinkersRecipeBridge.AlloyReactionRule;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.compat.tinkers.TinkersRecipeBridge.*;
import static org.junit.jupiter.api.Assertions.*;

class SmelteryAlloyTest {
    private static AlloyReactionRule rule(String output, Map<String, Integer> amounts) {
        return new AlloyReactionRule(output, amounts.keySet(), amounts);
    }

    private static final List<AlloyReactionRule> RULES = List.of(
            rule("bronze", Map.of("copper", 432, "tin", 144)),
            rule("brass", Map.of("copper", 144, "zinc", 48)),
            rule("other", Map.of("bronze", 100, "iron", 16)));

    @Test
    void onlyReactWhenBothInputsReachTheirRecipeAmounts() {
        Map<String, Integer> tank = Map.of("zinc", 48, "copper", 128);
        assertTrue(applicableAlloys(RULES, tank, "copper", 15, null).isEmpty());
        assertTrue(applicableAlloys(RULES, Map.of("zinc", 47), "copper", 3000, null).isEmpty());
        var active = applicableAlloys(RULES, tank, "copper", 16, null);
        assertEquals("brass", findReactingAlloyOutput(active, tank.keySet(), "copper", null));
        assertEquals("zinc", findConflictingResidualFluid(active, tank.keySet(), "copper", null));
    }

    @Test
    void preserveUsefulFluidsAndCheckSecondaryReactions() {
        Map<String, Integer> tank = Map.of("zinc", 47, "tin", 144, "iron", 16);
        var active = applicableAlloys(RULES, tank, "copper", 432, "bronze");
        assertEquals("other", findReactingAlloyOutput(active, tank.keySet(), "copper", "bronze"));
        assertEquals("iron", findConflictingResidualFluid(active, tank.keySet(), "copper", "bronze"));
        tank = Map.of("zinc", 47, "tin", 144, "iron", 15);
        active = applicableAlloys(RULES, tank, "copper", 432, "bronze");
        assertNull(findReactingAlloyOutput(active, tank.keySet(), "copper", "bronze"));
    }

    @Test
    void neverDrainAnUnrelatedFluidWhenBothRecipesRequireTheSameInputs() {
        var rules = List.of(rule("wanted", Map.of("a", 1, "b", 1)), rule("unwanted", Map.of("a", 1, "b", 1)));
        var tank = List.of("unrelated", "b");
        assertEquals("unwanted", findReactingAlloyOutput(rules, tank, "a", "wanted"));
        assertNull(findConflictingResidualFluid(rules, tank, "a", "wanted"));
    }
}
