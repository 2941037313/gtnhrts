package com.gtnhrts.world;

import com.gtnhrts.production.execution.HotItemSafetyHelper.ProtectionPolicy;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HazardPolicyTest {
    @Test void wornAbilitiesRespectThePackSwitch() {
        for (String type : new String[]{"PIGMAN", "DRAGON"}) {
            assertTrue(HazardPolicy.backpack(type, true));
            assertFalse(HazardPolicy.backpack(type, false));
        }
        assertFalse(HazardPolicy.backpack("PIG", true));
        assertFalse(HazardPolicy.backpack(null, true));
    }

    @Test void handProtectionDoesNotGrantInventoryImmunity() {
        for (String glove : new String[]{"com.dreammaster.item.baubles.OvenGlove",
                "tconstruct.armor.items.Glove", "other.HeatGlove"}) {
            boolean full = HazardPolicy.bauble("dreamcraft:heatGlove", glove);
            assertFalse(ProtectionPolicy.isProtectedAgainstHazard(false, false, false, false, false, full, 0));
        }
        assertTrue(ProtectionPolicy.isProtectedAgainstHazard(false, false, false, true, false, 0));
        assertTrue(ProtectionPolicy.isProtectedAgainstHazard(false, false, false, false, true, 0));
    }

    @Test void eachFireSourceLeavesColdAndElectricityDangerous() {
        for (boolean fire : new boolean[]{
                HazardPolicy.backpack("PIGMAN", true), HazardPolicy.backpack("DRAGON", true),
                HazardPolicy.bauble("miscutils:GTPP.bauble.fireprotection.0.name", ""),
                HazardPolicy.bauble("Botania:superLavaPendant", ""),
                HazardPolicy.bauble(null, "gtPlusPlus.core.item.bauble.FireProtectionBauble"),
                HazardPolicy.bauble(null, "vazkii.botania.common.item.equipment.bauble.ItemSuperLavaPendant")}) {
            var profile = HazardPolicy.equipped(fire, false, false, 3);
            assertFalse(profile.dangerousHeat(true));
            assertFalse(profile.dangerousPipe(HazardPolicy.Pipe.NORMAL.include(1300, "lava")));
            assertFalse(profile.dangerousPipe(HazardPolicy.Pipe.NORMAL.include(300, "superheatedsteam")));
            assertTrue(profile.dangerousPipe(HazardPolicy.Pipe.NORMAL.include(220, "steam")));
            assertTrue(profile.dangerousPipe(HazardPolicy.Pipe.NORMAL.include(77, "liquid_nitrogen")));
            assertTrue(profile.dangerousCable(false));
            assertFalse(profile.dangerousCable(true));
            assertFalse(ProtectionPolicy.isProtectedAgainstHazard(false, true, profile.heat(), true, false, true, 4));
        }
        assertFalse(HazardPolicy.bauble("Botania:lavaPendant", ""));
        assertFalse(HazardPolicy.bauble("other:GTPP.bauble.fireprotection.0.name", ""));
    }

    @Test void fourPiecesOrGtElectricalApiProtectAgainstBareWires() {
        var suit = HazardPolicy.equipped(false, false, false, 4);
        assertFalse(suit.dangerousCable(false));
        assertFalse(suit.dangerousHeat(true));
        assertTrue(suit.dangerousPipe(HazardPolicy.Pipe.NORMAL.include(220, "liquid_oxygen")));
        var electric = HazardPolicy.equipped(false, false, true, 0);
        assertTrue(electric.dangerousHeat(true));
        assertFalse(electric.dangerousCable(false));
        assertTrue(HazardPolicy.equipped(false, true, false, 3).dangerousCable(false));
        assertEquals(suit, HazardPolicy.equipped(true, true, true, 4));
    }

    @Test void unprotectedWorldAndPipeThresholds() {
        var bare = HazardPolicy.UNPROTECTED;
        assertTrue(bare.dangerousHeat(true));
        assertFalse(bare.dangerousHeat(false));
        assertTrue(bare.dangerousCable(false));
        assertFalse(bare.dangerousCable(true));
        assertTrue(bare.dangerousPipe(HazardPolicy.Pipe.NORMAL.include(350, "water")));
        assertFalse(bare.dangerousPipe(HazardPolicy.Pipe.NORMAL.include(349, "water")));
        assertFalse(bare.dangerousPipe(HazardPolicy.Pipe.NORMAL.include(221, null)));
        assertTrue(bare.dangerousPipe(HazardPolicy.Pipe.NORMAL.include(220, null)));
        assertTrue(bare.dangerousPipe(HazardPolicy.Pipe.NORMAL.include(290, "molten.tin")));
    }

    @Test void mixedPipesKeepColdPriorityAndOrdinaryPipesKeepFlightClearance() {
        var fire = HazardPolicy.equipped(true, false, false, 0);
        var normal = HazardPolicy.Pipe.NORMAL;
        var hot = normal.include(380, "steam");
        var cold = normal.include(220, "cryogen");
        assertTrue(fire.avoidPipeInFlight(normal));
        assertFalse(fire.avoidPipeInFlight(hot));
        assertTrue(HazardPolicy.UNPROTECTED.avoidPipeInFlight(hot));
        assertEquals(cold, hot.include(220, "cryogen"));
        assertEquals(cold, cold.include(1500, "lava"));
        assertTrue(fire.avoidPipeInFlight(cold));
        assertTrue(fire.dangerousPipe(cold));
    }

    @Test void bucketExemptionsCannotHideColdContents() {
        assertTrue(ProtectionPolicy.isLiveStackScaldOrFrostHazard(0f, "forge:bucketFilled", 0,
                "liquid_helium", 4, false, null, null));
        assertTrue(ProtectionPolicy.isLiveStackScaldOrFrostHazard(0f, "IguanaTweaksTConstruct:clayBucketLava",
                0, "lava", 1300, false, null, null));
        assertTrue(ProtectionPolicy.isProtectedAgainstHazard(false, false, true, false, false, 0));
    }
}
