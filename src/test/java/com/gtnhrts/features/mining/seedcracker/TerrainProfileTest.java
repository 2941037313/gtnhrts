package com.gtnhrts.features.mining.seedcracker;

import org.junit.jupiter.api.Test;

import static com.gtnhrts.features.mining.seedcracker.TerrainProfile.*;
import static org.junit.jupiter.api.Assertions.*;

class TerrainProfileTest {
    @Test
    void worldTypeAndClientManagerDistinguishBothVersions() {
        assertEquals(Mode.RWG, Mode.from("rwg"));
        assertEquals(Mode.RWG2, Mode.from("RWG2"));
        assertEquals(Mode.RWG2_CONTINENTS, Mode.from("rwg2_continents"));
        assertEquals(Family.RWG, managerFamily("rwg.world.ChunkManagerRealistic"));
        assertEquals(Family.RWG2, managerFamily("rwg2.world.ChunkManagerRealistic"));
        assertEquals(Mode.OTHER, Mode.from("RWG2_CUSTOM"));
        assertEquals(Mode.UNKNOWN, Mode.from(null));
    }

    @Test
    void biomeEvidenceUsesActualClassAndIgnoresSharedBiomes() {
        assertEquals(Family.RWG, biomeFamily("rwg.biomes.base.BaseBiomeRiver"));
        assertEquals(Family.RWG2, biomeFamily("rwg2.biomes.base.BaseBiomeRiver"));
        assertEquals(Family.UNKNOWN, biomeFamily("biomesoplenty.common.biome.overworld.BiomeGenHeathland"));
        assertEquals(Family.UNKNOWN, biomeFamily("other.rwg.biomes.Test"));
    }

    @Test
    void bothRwg2ModesUseTheSameBiomesButKeepTheirOwnDeclaration() {
        for (Mode type : new Mode[]{ Mode.RWG2, Mode.RWG2_CONTINENTS }) {
            var first = new TerrainProfile(type, Family.RWG2, 0, 1);
            var checked = new TerrainProfile(type, Family.RWG2, 0, 3);
            assertFalse(first.confirmedRwgFamily());
            assertTrue(checked.confirmedRwgFamily());
            assertTrue(checked.compatibleWith(first));
            assertFalse(checked.allowsVanillaCheck());
            assertEquals(type, checked.declared());
        }
        assertFalse(new TerrainProfile(Mode.RWG2, Family.RWG2, 0, 2).compatibleWith(
                new TerrainProfile(Mode.RWG2_CONTINENTS, Family.RWG2, 0, 2)));
    }

    @Test
    void disagreementBetweenWorldManagerAndChunksNeverPermitsVanillaLifting() {
        for (var profile : new TerrainProfile[] {
                new TerrainProfile(Mode.RWG, Family.RWG2, 0, 0),
                new TerrainProfile(Mode.VANILLA, Family.VANILLA, 0, 1),
                new TerrainProfile(Mode.RWG2_CONTINENTS, Family.RWG2, 9, 0),
                new TerrainProfile(Mode.RWG, Family.RWG, 9, 1)
        }) {
            assertTrue(profile.conflict());
            assertFalse(profile.confirmedRwgFamily());
            assertFalse(profile.allowsVanillaCheck());
            assertFalse(profile.compatibleWith(profile));
        }
    }

    @Test
    void clearVanillaIsRequiredForTheVanillaBiomeLayer() {
        assertTrue(new TerrainProfile(Mode.VANILLA, Family.VANILLA, 0, 0).allowsVanillaCheck());
        assertFalse(new TerrainProfile(Mode.VANILLA, Family.UNKNOWN, 0, 0).allowsVanillaCheck());
        assertFalse(new TerrainProfile(Mode.OTHER, Family.VANILLA, 0, 0).allowsVanillaCheck());
        assertFalse(EMPTY.allowsVanillaCheck());
        assertFalse(new TerrainProfile(Mode.RWG, Family.RWG, 0, 0).confirmedRwgFamily());
    }
}
