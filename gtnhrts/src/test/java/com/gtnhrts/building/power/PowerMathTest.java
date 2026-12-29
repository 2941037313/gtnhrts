package com.gtnhrts.building.power;

import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S4 供电数学：电压档、与 RecipeStep.euToTier 一致、超频 ×4、安培/安全系数、线损临界。 */
class PowerMathTest {
    @Test
    void tierVoltagesFollowEightShiftTwoTier() {
        assertEquals(8L, PowerMath.voltage(0));
        assertEquals(32L, PowerMath.voltage(1));
        assertEquals(128L, PowerMath.voltage(2));
        assertEquals(512L, PowerMath.voltage(3));
        assertEquals(2048L, PowerMath.voltage(4));
        assertEquals(8192L, PowerMath.voltage(5));
        assertEquals(32768L, PowerMath.voltage(6));
        assertEquals(131072L, PowerMath.voltage(7));
        assertEquals(524288L, PowerMath.voltage(8));
        assertEquals(8L, PowerMath.voltage(-3));
    }

    @Test
    void euToTierMatchesRecipeStepForEveryBoundary() {
        int[] samples = {0, 1, 7, 8, 9, 16, 31, 32, 33, 64, 127, 128, 129, 500, 512, 513,
                2047, 2048, 2049, 8191, 8192, 8193, 32767, 32768, 32769, 131071, 131072, 131073, 262144, 1_000_000};
        for (int eu : samples) {
            assertEquals(RecipeStep.euToTier(eu), PowerMath.euToTier(eu), "eu=" + eu);
        }
        for (int eu = 0; eu <= 5000; eu++) {
            assertEquals(RecipeStep.euToTier(eu), PowerMath.euToTier(eu), "eu=" + eu);
        }
    }

    @Test
    void tierOfVoltageIsCeilingTier() {
        assertEquals(0, PowerMath.tierOfVoltage(8));
        assertEquals(1, PowerMath.tierOfVoltage(9));
        assertEquals(1, PowerMath.tierOfVoltage(32));
        assertEquals(2, PowerMath.tierOfVoltage(33));
        assertEquals(3, PowerMath.tierOfVoltage(512));
        assertEquals(4, PowerMath.tierOfVoltage(513));
    }

    @Test
    void overclockQuadruplesEutAndCapsAtFour() {
        // LV 配方 30 EU/t：LV 机器不超频，MV ×4，HV ×16
        assertEquals(30L, PowerMath.overclockEut(30, 1, 1));
        assertEquals(120L, PowerMath.overclockEut(30, 1, 2));
        assertEquals(480L, PowerMath.overclockEut(30, 1, 3));
        assertEquals(1920L, PowerMath.overclockEut(30, 1, 4));
        assertEquals(7680L, PowerMath.overclockEut(30, 1, 5));
        // 最多 4 次超频：tier 10 的机器仍是 30 * 256
        assertEquals(7680L, PowerMath.overclockEut(30, 1, 10));
        // 机器档位低于配方 → 不超频也不降
        assertEquals(30L, PowerMath.overclockEut(30, 3, 1));
        // 配方 tier 0（ULV）按设计以 max(1, tier) 计
        assertEquals(30L, PowerMath.overclockEut(30, 0, 1));
        assertEquals(120L, PowerMath.overclockEut(30, 0, 2));
        assertEquals(0, PowerMath.overclockCount(1, 0));
        assertEquals(4, PowerMath.overclockCount(1, 99));
        assertEquals(0L, PowerMath.overclockEut(0, 1, 4));
    }

    @Test
    void ampsRoundUpAndNeverZero() {
        assertEquals(1, PowerMath.ampsFor(0, 32));
        assertEquals(1, PowerMath.ampsFor(1, 32));
        assertEquals(1, PowerMath.ampsFor(32, 32));
        assertEquals(2, PowerMath.ampsFor(33, 32));
        assertEquals(2, PowerMath.ampsFor(64, 32));
        assertEquals(3, PowerMath.ampsFor(65, 32));
        assertEquals(1, PowerMath.ampsFor(120, 128));
        assertEquals(4, PowerMath.ampsFor(400, 128));
    }

    @Test
    void usableAmpsLeavesMarginButKeepsSmallSourcesUsable() {
        assertEquals(3, PowerMath.usableAmps(4, 0.8));
        assertEquals(1, PowerMath.usableAmps(1, 0.8));
        assertEquals(12, PowerMath.usableAmps(16, 0.8));
        assertEquals(4, PowerMath.usableAmps(4, 1.0));
        assertEquals(0, PowerMath.usableAmps(4, 0.0));
        assertEquals(0, PowerMath.usableAmps(0, 0.8));
        assertEquals(4, PowerMath.usableAmps(4, 2.0));
    }

    @Test
    void lossAndDeliveryFollowDesignFormula() {
        // 设计 5.4：32V 源、1A、loss 1/m：8 格后 24V
        assertEquals(8L, PowerMath.lossVoltage(8, 1));
        assertEquals(24L, PowerMath.deliveredEuT(1, 32, 8, 1));
        // 多安培：2A × (32 − 3×2) = 52
        assertEquals(52L, PowerMath.deliveredEuT(2, 32, 3, 2));
        // 压降超过源电压：夹到 0，不出现负数
        assertEquals(0L, PowerMath.deliveredEuT(1, 32, 40, 1));
        assertEquals(32L, PowerMath.deliveredEuT(1, 32, 40, 0));
        // 边界：32V 1A loss1 走 2 格正好 30 EU/t
        assertEquals(30L, PowerMath.deliveredEuT(1, 32, 2, 1));
        assertEquals(29L, PowerMath.deliveredEuT(1, 32, 3, 1));
    }

    @Test
    void maxHopsForLossFindsExactBoundary() {
        assertEquals(2, PowerMath.maxHopsForLoss(30, 1, 32, 1));
        assertEquals(3, PowerMath.maxHopsForLoss(29, 1, 32, 1));
        assertEquals(0, PowerMath.maxHopsForLoss(32, 1, 32, 1));
        assertEquals(-1, PowerMath.maxHopsForLoss(33, 1, 32, 1));
        assertEquals(Integer.MAX_VALUE, PowerMath.maxHopsForLoss(32, 1, 32, 0));
        // 2A、32V、loss 1：2*(32−h) ≥ EU/t
        assertEquals(0, PowerMath.maxHopsForLoss(64, 2, 32, 1));
        assertEquals(1, PowerMath.maxHopsForLoss(62, 2, 32, 1));
        assertEquals(2, PowerMath.maxHopsForLoss(60, 2, 32, 1));
        assertEquals(-1, PowerMath.maxHopsForLoss(65, 2, 32, 1));
    }

    @Test
    void demandFactories() {
        BlockPos3 pos = new BlockPos3(1, 2, 3);
        PowerDemand fb = PowerDemand.fallback(pos, "macerator", 1);
        assertTrue(fb.estimated);
        assertEquals("tier-fallback", fb.demandSource);
        assertEquals(32, fb.effectiveVoltage());
        assertEquals(1, fb.amps);
        assertEquals(32L, fb.euPerTick);

        // 30 EU/t LV 配方装进 MV 机器：×4 = 120 EU/t，128V → 1A
        PowerDemand oc = PowerDemand.fromRecipe(pos, "macerator", 2, 1, 30, "gt:maceration:0:tin");
        assertFalse(oc.estimated);
        assertEquals(120L, oc.euPerTick);
        assertEquals(128, oc.effectiveVoltage());
        assertEquals(1, oc.amps);
        assertEquals("recipe:gt:maceration:0:tin", oc.demandSource);
        // 30 EU/t LV 配方装进 LV 机器：30 EU/t，1A
        PowerDemand lv = PowerDemand.fromRecipe(pos, "macerator", 1, 1, 30, "r");
        assertEquals(30L, lv.euPerTick);
        assertEquals(1, lv.requiredAmps());
        // 200 EU/t 的 MV 配方装进 HV 机器：800 EU/t，512V → ceil(800/512)=2A
        PowerDemand big = PowerDemand.fromRecipe(pos, "m", 3, 2, 200, "r");
        assertEquals(800L, big.euPerTick);
        assertEquals(2, big.amps);
        assertEquals(2, big.requiredAmps());
    }

    @Test
    void dirsHelpers() {
        BlockPos3 a = new BlockPos3(0, 0, 0);
        assertEquals(PowerDirs.EAST, PowerDirs.directionFromTo(a, PowerDirs.offset(a, PowerDirs.EAST)));
        assertEquals(PowerDirs.UP, PowerDirs.directionFromTo(a, PowerDirs.offset(a, PowerDirs.UP)));
        assertEquals(-1, PowerDirs.directionFromTo(a, new BlockPos3(2, 0, 0)));
        assertEquals(-1, PowerDirs.directionFromTo(a, a));
        assertEquals(PowerDirs.WEST, PowerDirs.OPPOSITE[PowerDirs.EAST]);
        assertEquals(PowerDirs.ALL, (1 << 6) - 1);
        assertTrue(PowerDirs.allows(PowerDirs.bit(PowerDirs.NORTH), PowerDirs.NORTH));
        assertFalse(PowerDirs.allows(PowerDirs.bit(PowerDirs.NORTH), PowerDirs.SOUTH));
    }

    @Test
    void sourceAvailabilityRules() {
        BlockPos3 pos = new BlockPos3(0, 0, 0);
        assertTrue(SourceCandidate.of(pos, SourceCandidate.Kind.GENERATOR, 32, 1).available());
        assertFalse(SourceCandidate.of(pos, SourceCandidate.Kind.GENERATOR, 32, 1, 0, false, false).available());
        assertFalse(SourceCandidate.of(pos, SourceCandidate.Kind.GENERATOR, 32, 1, 0, false, true).available(),
                "storedEu==0 && !producing 的发电机不进候选");
        assertTrue(SourceCandidate.of(pos, SourceCandidate.Kind.GENERATOR, 32, 1, 100, false, false).available());
        // 电池缓冲：存量不足 1A×V 不可用
        assertFalse(SourceCandidate.battery(pos, 32, 1, 31).available());
        assertTrue(SourceCandidate.battery(pos, 32, 1, 32).available());
        assertFalse(SourceCandidate.of(pos, SourceCandidate.Kind.GENERATOR, 0, 1).available());
    }
}
