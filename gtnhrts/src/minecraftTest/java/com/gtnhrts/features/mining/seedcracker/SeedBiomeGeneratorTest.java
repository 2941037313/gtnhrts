package com.gtnhrts.features.mining.seedcracker;

import net.minecraft.world.WorldType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SeedBiomeGeneratorTest {
    @Test
    void flatOrUnknownTerrainDoesNotSupplyEvidenceForUpperBits() {
        assertFalse(GtnhSeedCracker.usesVanillaBiomes(WorldType.FLAT));
        assertFalse(GtnhSeedCracker.usesVanillaBiomes(null));
        assertTrue(GtnhSeedCracker.usesVanillaBiomes(WorldType.DEFAULT));
        assertTrue(GtnhSeedCracker.usesVanillaBiomes(WorldType.LARGE_BIOMES));
        assertFalse(GtnhSeedCracker.matchesBiomes1710(42L, WorldType.DEFAULT, List.of()));
    }
}
