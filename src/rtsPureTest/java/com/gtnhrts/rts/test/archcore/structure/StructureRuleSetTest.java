package com.gtnhrts.rts.test.archcore.structure;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.archcore.structure.*;
import org.junit.jupiter.api.Test;

final class StructureRuleSetTest {
    private static StructureRules.Observation obs(int width, int depth, int height, int wallHeight, int layers,
            boolean controller, boolean fuel, boolean drain, boolean readable) {
        return new StructureRules.Observation(width, depth, height, wallHeight, layers, controller, fuel, drain, readable);
    }

    @Test
    void tinkersRuleSetFrozenValuesAndValidVariableShapes() {
        StructureRuleSet rules = BuiltinTemplates.tinkersRuleSet();
        assertEquals("tconstruct.smeltery.variable", rules.ruleSetId());
        assertEquals(3, rules.minInnerSide());
        assertEquals(7, rules.maxInnerSide());
        assertEquals(2, rules.minWallLayers());
        assertEquals(3, rules.minTotalHeight());
        assertTrue(rules.controllerBlocks().contains(BuiltinTemplates.TINKERS_CONTROLLER));
        assertTrue(rules.fuelBlocks().contains(BuiltinTemplates.TINKERS_FUEL_TANK));
        assertTrue(rules.drainBlocks().contains(BuiltinTemplates.TINKERS_DRAIN));
        assertTrue(rules.casingBlocks().contains(BuiltinTemplates.TINKERS_CASING));
        assertTrue(rules.hatchBlocks().contains(BuiltinTemplates.TINKERS_HATCH));
        assertFalse(rules.mirrorAllowed());
        assertTrue(StructureRules.validate(rules, obs(3, 3, 3, 3, 2, true, true, true, true)).valid());
        assertTrue(StructureRules.validate(rules, obs(7, 7, 4, 6, 3, true, true, true, true)).valid());
        assertTrue(StructureRules.validate(rules, obs(5, 4, 2, 4, 2, true, true, true, true)).valid());
    }

    @Test
    void oversizedOrUnreadableLayoutsReturnUnknown014AndMissingRolesReturn012() {
        StructureRuleSet rules = BuiltinTemplates.tinkersRuleSet();
        for (StructureRules.Observation bad : new StructureRules.Observation[]{
                obs(8, 3, 3, 3, 2, true, true, true, true),
                obs(3, 8, 3, 3, 2, true, true, true, true),
                obs(2, 2, 3, 3, 2, true, true, true, true),
                obs(3, 3, 3, 2, 2, true, true, true, true),
                obs(3, 3, 3, 3, 1, true, true, true, true),
                obs(3, 3, 0, 3, 2, true, true, true, true),
                obs(3, 3, 3, 3, 2, true, true, true, false),
                null}) {
            StructureValidation v = StructureRules.validate(rules, bad);
            assertFalse(v.valid());
            assertTrue(v.codes().contains(StructureCodes.UNREADABLE), () -> "codes=" + v.codes());
        }
        StructureValidation noController = StructureRules.validate(rules, obs(3, 3, 3, 3, 2, false, true, true, true));
        assertFalse(noController.valid());
        assertTrue(noController.codes().contains(StructureCodes.MISSING));
        assertTrue(noController.details().contains("missing_controller"));
        StructureValidation noFuel = StructureRules.validate(rules, obs(3, 3, 3, 3, 2, true, false, true, true));
        assertTrue(noFuel.codes().contains(StructureCodes.MISSING));
        assertTrue(noFuel.details().contains("missing_fuel_tank"));
        StructureValidation noDrain = StructureRules.validate(rules, obs(3, 3, 3, 3, 2, true, true, false, true));
        assertTrue(noDrain.codes().contains(StructureCodes.MISSING));
        assertTrue(noDrain.details().contains("missing_drain"));
        StructureValidation allMissing = StructureRules.validate(rules, obs(3, 3, 3, 3, 2, false, false, false, true));
        assertEquals(3, allMissing.details().size());
        assertTrue(allMissing.codes().stream().allMatch(StructureCodes.MISSING::equals));
        StructureTemplate variable = BuiltinTemplates.variableSmeltery();
        assertTrue(variable.variable());
        assertTrue(variable.validate().valid());
        assertEquals(StructureFamily.TINKERS, variable.family());
        assertThrows(IllegalStateException.class, variable::toSpec);
    }
}
