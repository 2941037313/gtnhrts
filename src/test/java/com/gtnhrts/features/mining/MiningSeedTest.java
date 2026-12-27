package com.gtnhrts.features.mining;

import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class MiningSeedTest {
    private static final String SERVER = "mp:test:25565";
    private static final long LOW_MASK = (1L << 48) - 1;

    @Test
    void recoveredOreSeedSurvivesRestartAndOnlyItsMatchingFullResultCanUpgradeIt(@TempDir Path dir) throws Exception {
        var file = dir.resolve("中文 存档/oresim_seeds.properties");
        var saved = new Properties();
        assertTrue(MiningSeed.storeRecovered(saved, SERVER, 17, false));
        MiningConfig.writeSeeds(file, saved);
        var restart = new Properties();
        try (var in = Files.newInputStream(file)) {
            restart.load(in);
        }
        assertEquals(new MiningSeed(17, true), MiningSeed.read(restart, SERVER));
        assertTrue(MiningSeed.recoveredOre(restart, SERVER));
        assertFalse(MiningSeed.storeRecovered(restart, SERVER, 18, false));
        assertFalse(MiningSeed.storeRecovered(restart, SERVER, 18, true));
        long full = (1L << 52) | 17L;
        assertTrue(MiningSeed.storeRecovered(restart, SERVER, full, true));
        assertFalse(MiningSeed.recoveredOre(restart, SERVER));
        MiningConfig.writeSeeds(file, restart);
        restart.clear();
        try (var in = Files.newInputStream(file)) {
            restart.load(in);
        }
        assertEquals(new MiningSeed(full, false), MiningSeed.read(restart, SERVER));
        assertFalse(MiningSeed.storeRecovered(restart, SERVER, 17, false));
        assertFalse(MiningSeed.storeRecovered(restart, SERVER, 17, true));
    }

    @Test
    void manualOreSeedsAndUnknownWorldsDoNotBecomeAutomaticRecords() {
        var saved = new Properties();
        assertFalse(MiningSeed.storeRecovered(saved, MiningSeed.dimensionKey("mp:unknown", -1), 0, true));
        assertFalse(MiningSeed.storeRecovered(saved, MiningSeed.dimensionKey("sp:default", 0), 0, false));
        assertFalse(MiningSeed.storeRecovered(saved, SERVER, -1, false));
        assertTrue(MiningSeed.storeRecovered(saved, SERVER, 0, false));
        MiningSeed.remove(saved, SERVER);
        assertTrue(saved.isEmpty());
        saved.setProperty(SERVER, "S48=0");
        assertFalse(MiningSeed.storeRecovered(saved, SERVER, 0, true));
        assertFalse(MiningSeed.recoveredOre(saved, SERVER));
        assertEquals(new MiningSeed(0, true), MiningSeed.read(saved, SERVER));
    }

    @Test
    void acceptsFullNegativeSeedsAndExplicitPartialValuesWithoutHashingNumbers() {
        assertEquals(new MiningSeed(Long.MIN_VALUE, false), MiningSeed.parse(" -9223372036854775808 "));
        assertEquals(new MiningSeed(-1, false), MiningSeed.parse("0xffffffffffffffff"));
        assertEquals(new MiningSeed(17, false), MiningSeed.parse("17"));
        assertEquals(new MiningSeed(17, true), MiningSeed.parse("s48: 17"));
        assertEquals(new MiningSeed(LOW_MASK, true), MiningSeed.parse("S48=0xffffffffffff"));
        assertEquals(new MiningSeed("a world".hashCode(), false), MiningSeed.parse("a world"));
    }

    @Test
    void invalidNumbersNeverBecomeUnrelatedSeeds() {
        for (String bad : new String[]{"S48=", "S48=-1", "S48=0x1000000000000", "S48=no",
                "9223372036854775808", "-9223372036854775809", "0xGG"}) {
            assertThrows(NumberFormatException.class, () -> MiningSeed.parse(bad));
        }
    }

    @Test
    void oldMultiplayerValuesWithoutProvenanceArePreservedForVeins() {
        var p = new Properties();
        p.setProperty(SERVER, Long.toString(LOW_MASK));
        assertEquals(new MiningSeed(LOW_MASK, true), MiningSeed.read(p, SERVER));
        assertEquals(1, p.size());
        p.setProperty(SERVER, "-19");
        assertEquals(new MiningSeed(-19L, false), MiningSeed.read(p, SERVER));
        p.setProperty(SERVER, Long.toString(LOW_MASK + 1));
        assertFalse(MiningSeed.read(p, SERVER).oreOnly());
        p.setProperty("sp:test", "8");
        assertFalse(MiningSeed.read(p, "sp:test").oreOnly());
    }

    @Test
    void explicitSmallWorldSeedSurvivesSaveReloadAndServerSwitch() throws Exception {
        var p = new Properties();
        p.setProperty("mp:other", "42");
        MiningSeed.storeWorldSeed(p, SERVER, 42);
        var bytes = new ByteArrayOutputStream();
        p.store(bytes, null);
        var reloaded = new Properties();
        reloaded.load(new ByteArrayInputStream(bytes.toByteArray()));
        assertEquals(new MiningSeed(42L, false), MiningSeed.read(reloaded, SERVER));
        assertEquals(new MiningSeed(42L, true), MiningSeed.read(reloaded, "mp:other"));
        reloaded.setProperty(SERVER, "43");
        assertTrue(MiningSeed.read(reloaded, SERVER).oreOnly());
        MiningSeed.storeWorldSeed(reloaded, SERVER, -1L);
        assertEquals(2, reloaded.size());
    }

    @Test
    void dimensionsHaveSeparateKeysAndClearingOnePreservesTheOtherWorlds() {
        var p = new Properties();
        String main = MiningSeed.dimensionKey(SERVER, 0);
        String resource = MiningSeed.dimensionKey(SERVER, 42);
        String planet = MiningSeed.dimensionKey(SERVER, -42);
        assertEquals(SERVER, main);
        MiningSeed.storeWorldSeed(p, main, 7);
        MiningSeed.storeWorldSeed(p, resource, 8);
        p.setProperty(planet, "S48=9");
        assertEquals(new MiningSeed(8, false), MiningSeed.read(p, resource));
        assertNull(MiningSeed.read(p, MiningSeed.dimensionKey("mp:other", -42)));
        MiningSeed.remove(p, resource);
        assertNull(MiningSeed.read(p, resource));
        assertEquals(new MiningSeed(7, false), MiningSeed.read(p, main));
        assertEquals(new MiningSeed(9, true), MiningSeed.read(p, planet));
    }

    @Test
    void planetsAndPortalsUseDestinationIdAndOnlyTheLowBits() {
        assertTrue(MiningSeed.sharesOverworldSeed(-1, "WorldProviderHell", false));
        assertTrue(MiningSeed.sharesOverworldSeed(7, MiningSeed.TWILIGHT_PROVIDER, false));
        assertTrue(MiningSeed.sharesOverworldSeed(123, MiningSeed.TWILIGHT_PROVIDER, false));
        assertTrue(MiningSeed.sharesOverworldSeed(28, "WorldProviderMoon", true));
        assertTrue(MiningSeed.sharesOverworldSeed(-42, "WorldProviderMoon", true));
        var main = new MiningSeed(-76543210987654321L, false);
        var shared = MiningSeed.sharedOres(SERVER, main);
        assertEquals(new MiningSeed(main.value() & LOW_MASK, true), shared);
        assertEquals(shared, MiningSeed.sharedOres(SERVER, shared));
        for (int dim : new int[]{-1, 7, 28, 29, 35, -42}) {
            long roll = GtnhOreSimMath.computeOreVeinSeed(shared.value(), dim, -7, 4);
            assertEquals(GtnhOreSimMath.computeOreVeinSeed(main.value(), dim, -7, 4), roll);
            assertNotEquals(GtnhOreSimMath.computeOreVeinSeed(main.value(), 0, -7, 4), roll);
        }
    }

    @Test
    void unrelatedDimensionsAndUnknownServersDoNotBorrowSeeds() {
        var main = new MiningSeed(0, true);
        for (int dim : new int[]{0, 1, 7, 28, 29, 42, -42}) {
            assertFalse(MiningSeed.sharesOverworldSeed(dim, "SomePlanet", false));
        }
        assertFalse(MiningSeed.sharesOverworldSeed(0, "WorldProviderMoon", true));
        assertFalse(MiningSeed.sharesOverworldSeed(28, "WorldProviderMoon", false));
        assertNull(MiningSeed.sharedOres("mp:unknown", main));
        assertNull(MiningSeed.sharedOres("mp:", main));
        assertNull(MiningSeed.sharedOres("sp:world", main));
        assertNull(MiningSeed.sharedOres(SERVER, null));
        assertEquals(main, MiningSeed.sharedOres(SERVER, main));
    }

    @Test
    void emptyOrMalformedRecordDoesNotCreateASeed() {
        var p = new Properties();
        assertNull(MiningSeed.read(p, SERVER));
        p.setProperty(SERVER, "invalid");
        assertNull(MiningSeed.read(p, SERVER));
    }
}
