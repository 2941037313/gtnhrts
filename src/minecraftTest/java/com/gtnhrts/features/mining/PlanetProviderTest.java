package com.gtnhrts.features.mining;

import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldProviderSurface;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PlanetProviderTest {
    private static final class LunarGenerator {}

    // 轻量测试环境没有 Galacticraft，只模拟这两个由世界提供器决定的行为。
    static class Planet extends WorldProvider {
        public Class<?> getChunkProviderClass() {
            return LunarGenerator.class;
        }

        @Override public String getDimensionName() {
            return "月球";
        }
    }

    @Test
    void checksGeneratorIdentityRatherThanLocalizedNameOrDimensionId() throws Exception {
        var provider = new Planet();
        provider.dimensionId = -42;
        assertTrue(GtnhOreSimulator.matchesPlanetProvider(provider, Planet.class, LunarGenerator.class.getName()));
        assertFalse(GtnhOreSimulator.matchesPlanetProvider(provider, Planet.class, "other.ChunkProviderMoon"));
        assertFalse(GtnhOreSimulator.matchesPlanetProvider(
                new WorldProviderSurface(), Planet.class, LunarGenerator.class.getName()));
    }

    @Test
    void anIndependentSeedOverridesAnOtherwiseMatchingGenerator() throws Exception {
        var provider = new Planet() {
            @Override public long getSeed() {
                return 98765L;
            }
        };
        assertFalse(GtnhOreSimulator.matchesPlanetProvider(provider, Planet.class, LunarGenerator.class.getName()));
    }
}
