package com.gtnhrts.rts.test.archcore.wire;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.wire.WiringFamily;
import com.gtnhrts.rts.archcore.wire.model.WireFamilyRule;
import com.gtnhrts.rts.archcore.wire.model.WireFamilyRules;
import com.gtnhrts.rts.archcore.wire.model.WirePiece;
import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;
import com.gtnhrts.rts.archcore.wire.model.WireTypeSpec;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class WireFamilyRuleTest {

    @Test
    void standardMatrixFreezesExactFiveFamilies() {
        Map<WiringFamily, WireFamilyRule> rules = WireFamilyRules.standard();
        assertEquals(5, rules.size());
        assertEquals(SetOf.five, rules.keySet());
        assertThrows(UnsupportedOperationException.class, () -> rules.remove(WiringFamily.GT_CABLE));
        WireFamilyRule cable = WireFamilyRules.rule(WiringFamily.GT_CABLE);
        assertTrue(cable.supportsJunction());
        assertFalse(cable.cornerRequiresMirror());
        assertFalse(cable.endpointPieceRequired());
        assertEquals(WireFamilyRule.ConnectionSource.EXPLICIT, cable.connectionSource());
        WireFamilyRule pipe = WireFamilyRules.rule(WiringFamily.GT_FLUID_PIPE);
        assertEquals(WireFamilyRule.ConnectionSource.EXPLICIT, pipe.connectionSource());
        assertTrue(pipe.supportsJunction());
        WireFamilyRule laser = WireFamilyRules.rule(WiringFamily.GT_LASER);
        assertEquals(WireFamilyRule.ConnectionSource.EXPLICIT, laser.connectionSource());
        assertFalse(laser.supportsJunction());
        assertTrue(laser.cornerRequiresMirror());
        assertTrue(laser.endpointPieceRequired());
        assertEquals(2, laser.defaultMaxConnections());
        assertEquals(WireFamilyRule.ConnectionSource.AUTO, WireFamilyRules.rule(WiringFamily.AE_CABLE).connectionSource());
        assertTrue(WireFamilyRules.rule(WiringFamily.AE_CABLE).colorSensitive());
        assertTrue(WireFamilyRules.rule(WiringFamily.AE_CABLE).voxelSensitive());
        assertEquals(WireFamilyRule.ConnectionSource.AUTO, WireFamilyRules.rule(WiringFamily.OC_CABLE).connectionSource());
        assertFalse(WireFamilyRules.rule(WiringFamily.OC_CABLE).supportsJunction());
        assertTrue(WireFamilyRules.rule(WiringFamily.OC_CABLE).voxelSensitive());
        assertTrue(WireFamilyRules.supportsJunction(WiringFamily.GT_CABLE));
        assertFalse(WireFamilyRules.supportsJunction(WiringFamily.AE_CABLE));
        assertThrows(NullPointerException.class, () -> WireFamilyRules.rule(null));
        assertThrows(IllegalArgumentException.class,
                () -> new WireFamilyRule(WiringFamily.GT_CABLE, WireFamilyRule.ConnectionSource.EXPLICIT,
                        true, false, false, false, false, 7));
    }

    @Test
    void catalogValidatesUniqueExactTypesPiecesAndEmptyCatalog() {
        WireTypeCatalog catalog = WireTestData.catalog();
        assertEquals(6, catalog.size());
        assertTrue(catalog.find(WiringFamily.GT_CABLE, "gt:tin").isPresent());
        assertEquals("gt:cable",
                catalog.find(WiringFamily.GT_CABLE, "gt:tin").orElseThrow().blockId());
        assertTrue(catalog.find(WiringFamily.GT_CABLE, "gt:tin-connect").isPresent());
        assertTrue(catalog.find(WiringFamily.GT_CABLE, "GT:TIN").isEmpty(), "ids are exact/case-sensitive");
        assertTrue(catalog.find(WiringFamily.GT_FLUID_PIPE, "gt:tin").isEmpty(), "family is part of key");
        assertTrue(catalog.find(WiringFamily.GT_LASER, "gt:laser").isPresent());
        assertTrue(WireTypeCatalog.EMPTY.find(WiringFamily.GT_CABLE, "gt:tin").isEmpty());
        assertEquals(0, WireTypeCatalog.EMPTY.size());
        assertTrue(catalog.all().stream().allMatch(spec -> spec.itemKey() != null));

        assertThrows(IllegalArgumentException.class,
                () -> WireTypeCatalog.of(List.of(WireTestData.gtCable(), WireTestData.gtCable())));
        WireTypeSpec laser = WireTestData.laser();
        assertThrows(IllegalArgumentException.class, () -> WireTypeCatalog.of(List.of(
                new WireTypeSpec(WiringFamily.GT_LASER, "gt:bad-laser", "gt:laser", 0,
                        WireTestData.LASER_ITEM, Optional.empty(), Optional.empty(), Optional.of(WireTestData.ENDPOINT),
                        false, 2))));
        assertThrows(IllegalArgumentException.class, () -> WireTypeCatalog.of(List.of(
                new WireTypeSpec(WiringFamily.AE_CABLE, "ae:bad", "ae:cable", 0, WireTestData.AE_ITEM,
                        Optional.empty(), Optional.of(WireTestData.JUNCTION), Optional.empty(), false, 6))));
        assertThrows(IllegalArgumentException.class, () -> WireTypeCatalog.of(List.of(
                new WireTypeSpec(WiringFamily.GT_CABLE, "gt:too-many", "gt:cable", 0, WireTestData.CABLE_ITEM,
                        Optional.empty(), Optional.of(WireTestData.JUNCTION), Optional.empty(), false, 7))));
        assertThrows(IllegalArgumentException.class, () -> WireTypeCatalog.of(List.of(
                new WireTypeSpec(WiringFamily.GT_LASER, "gt:laser-no-endpoint", "gt:laser", 0,
                        WireTestData.LASER_ITEM, Optional.of(WireTestData.CORNER), Optional.empty(),
                        Optional.empty(), false, 2))));
    }
}

/** Small local helpers to keep the test assertions readable without another shared file. */
final class SetOf {
    static final java.util.Set<WiringFamily> five = java.util.EnumSet.allOf(WiringFamily.class);

    private SetOf() {
    }
}
