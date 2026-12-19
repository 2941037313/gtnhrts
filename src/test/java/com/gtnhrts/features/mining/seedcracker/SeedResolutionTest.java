package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.LongStream;

import static com.gtnhrts.features.mining.seedcracker.SeedResolution.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class SeedResolutionTest {
    private final AtomicBoolean cancelled = new AtomicBoolean();

    @Test
    void oneStructureSeedWithoutBiomeValidationIsOnlyForVeins() {
        assertEquals(new SeedResolution(ORE_ONLY, 13L), SeedResolution.resolve(List.of(13L), null, cancelled));
        assertEquals(new SeedResolution(AMBIGUOUS, null), SeedResolution.resolve(List.of(13L, 14L), null, cancelled));
    }

    @Test
    void biomeMismatchAndMultipleMatchesNeverFallBackToTheFirstCandidate() {
        assertEquals(new SeedResolution(NO_MATCH, null), SeedResolution.resolve(List.of(2L), n -> false, cancelled));
        assertEquals(new SeedResolution(AMBIGUOUS, null),
                SeedResolution.resolve(List.of(2L), n -> n == 2L || n == (Long.MIN_VALUE | 2L), cancelled));
        assertEquals(new SeedResolution(AMBIGUOUS, null),
                SeedResolution.resolve(List.of(2L, 4L), n -> n == 2L || n == 4L, cancelled));
    }

    @Test
    void uniqueNegativeWorldSeedMayComeFromALowerRankedStructureCandidate() {
        long seed = 0xfedc000000000004L;
        assertEquals(new SeedResolution(WORLD, seed),
                SeedResolution.resolve(List.of(2L, 4L), n -> n == seed, cancelled));
    }

    @Test
    void cancelledAndTruncatedSearchCannotPublishASpuriousWinner() {
        List<Long> cut = LongStream.rangeClosed(0, SeedResolution.MAX_CANDIDATES).boxed().toList();
        assertEquals(new SeedResolution(AMBIGUOUS, null), SeedResolution.resolve(cut, n -> fail(), cancelled));
        assertEquals(new SeedResolution(CANCELLED, null), SeedResolution.resolve(List.of(2L), n -> {
            cancelled.set(true);
            return true;
        }, cancelled));
    }

    @Test
    void upperBitCheckStopsAtSecondMatchAndNeverUsesOtherThreads() {
        Thread worker = Thread.currentThread();
        var checked = new java.util.concurrent.atomic.AtomicInteger();
        var result = SeedResolution.resolve(List.of(7L), seed -> {
            assertSame(worker, Thread.currentThread());
            checked.incrementAndGet();
            return true;
        }, cancelled);
        assertEquals(AMBIGUOUS, result.kind());
        assertEquals(2, checked.get());
    }

    @Test
    void duplicateVeinsAndOtherDimensionsCannotInflateOverworldEvidence() {
        GtnhVeinObs a = new GtnhVeinObs(0, "Overworld", 1, 1, "ore.mix.a", 26, 33, 37);
        GtnhVeinObs b = new GtnhVeinObs(0, "Overworld", 1, 1, "ore.mix.b", 31, 37, 10);
        GtnhVeinObs other = new GtnhVeinObs(-1, "Nether", 4, 7, "ore.mix.a", 26, 33, 40);
        assertEquals(1, List.of(a, a, b, other).stream()
                .filter(sample -> VeinEvidence.usable(sample, 0, true)).distinct().count());
    }
}
