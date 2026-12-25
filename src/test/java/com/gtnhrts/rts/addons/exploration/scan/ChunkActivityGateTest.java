package com.gtnhrts.rts.addons.exploration.scan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.OreEvidence;
import com.gtnhrts.rts.api.exploration.ScanRequest;
import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

final class ChunkActivityGateTest {

    private static final ScopeId SCOPE = ScopeId.solo("ScanWorld");

    @Test
    void gateUsesOnlyLoadedBlocksAndTracksNegativeChunks() {
        WorldSnapshot snapshot = ScanFixtures.snapshot(0, 40, 7, List.of(
                ScanFixtures.ore(new BlockPos(0, 64, 0), ScanFixtures.ORE),
                ScanFixtures.air(new BlockPos(16, 65, -1)),
                ScanFixtures.unloaded(new BlockPos(32, 64, 0)),
                ScanFixtures.stone(new BlockPos(-1, 64, -1))));
        ChunkActivityGate gate = new ChunkActivityGate(snapshot);

        assertEquals(3, gate.activeChunkCount());
        assertTrue(gate.isLoaded(0, 0));
        assertTrue(gate.isLoaded(1, -1));
        assertTrue(gate.isLoaded(-1, -1));
        assertFalse(gate.isLoaded(2, 0));
        assertTrue(gate.isLoadedAt(new BlockPos(16, 65, -1)));
        assertFalse(gate.isLoadedAt(new BlockPos(32, 64, 0)));
        assertEquals(Set.of(ChunkActivityGate.chunkKey(0, 0), ChunkActivityGate.chunkKey(1, -1),
                ChunkActivityGate.chunkKey(-1, -1)), gate.activeChunks());
        assertThrows(UnsupportedOperationException.class, () -> gate.activeChunks().clear());

        ChunkActivityGate empty = new ChunkActivityGate(ScanFixtures.snapshot(0, 1, 1, List.of()));
        assertEquals(0, empty.activeChunkCount());
        assertFalse(empty.isLoadedAt(new BlockPos(0, 64, 0)));
    }

    @Test
    void scannerReportsMeasuredHitsAndCountsUnloadedPositionsWithoutLoading() {
        BlockPos ironOne = new BlockPos(0, 64, 0);
        BlockPos ironTwo = new BlockPos(0, 64, 1);
        WorldSnapshot snapshot = ScanFixtures.snapshot(0, 40, 7, List.of(
                ScanFixtures.ore(ironOne, ScanFixtures.ORE),
                ScanFixtures.stone(new BlockPos(1, 64, 0)),
                ScanFixtures.ore(ironTwo, ScanFixtures.ORE),
                ScanFixtures.stone(new BlockPos(1, 64, 1))));
        ScanRequest request = ScanRequest.of(SCOPE, 0, ScanScope.of(0, 64, 0, 2, 64, 2), 9);
        ScanResult result = new WorldOreScanner(ScanFixtures.IRON_ORE).scan(snapshot, request);

        assertEquals(9, result.consideredBlocks());
        assertEquals(4, result.scannedBlocks());
        assertEquals(5, result.unloadedBlocks());
        assertEquals(0, result.skippedBlocks());
        assertFalse(result.budgetExhausted());
        assertFalse(result.complete());
        assertFalse(result.isCompleteCoverage());
        assertEquals(2, result.hits().size());
        assertEquals(List.of(ironOne, ironTwo), result.hits().stream().map(OreEvidence::pos).toList());
        for (OreEvidence hit : result.hits()) {
            assertEquals(EvidenceGrade.MEASURED, hit.grade());
            assertEquals(Confidence.OBSERVED, hit.confidence());
            assertEquals(1, hit.samples());
            assertEquals(40, hit.observedAtTick());
            assertEquals(7, hit.worldRevision());
            assertEquals("world.test", hit.source());
            assertEquals(null, hit.depositId());
            assertEquals("world.test", hit.source());
        }
        assertEquals(ScanFixtures.ORE, result.hits().get(0).oreKey());
        assertTrue(result.diagnostics().contains(ScanResult.DIAG_UNLOADED_SKIPPED));
        assertEquals(0, result.hits().stream().filter(hit -> !hit.grade().mayTarget()).count());
    }

    @Test
    void scannerStopsExactlyAtBudgetAndReportsExplicitDiagnostic() {
        BlockPos ironOne = new BlockPos(0, 64, 0);
        BlockPos ironTwo = new BlockPos(0, 64, 1);
        WorldSnapshot snapshot = ScanFixtures.snapshot(0, 40, 7, List.of(
                ScanFixtures.ore(ironOne, ScanFixtures.ORE),
                ScanFixtures.ore(ironTwo, ScanFixtures.ORE),
                ScanFixtures.stone(new BlockPos(1, 64, 0)),
                ScanFixtures.stone(new BlockPos(1, 64, 1))));
        ScanRequest request = ScanRequest.of(SCOPE, 0, ScanScope.of(0, 64, 0, 1, 64, 1), 2);
        ScanResult result = new WorldOreScanner(ScanFixtures.IRON_ORE).scan(snapshot, request);

        assertEquals(2, result.consideredBlocks());
        assertEquals(2, result.scannedBlocks());
        assertEquals(2, result.hits().size());
        assertTrue(result.budgetExhausted());
        assertFalse(result.complete());
        assertTrue(result.diagnostics().contains(ScanResult.DIAG_BUDGET_EXHAUSTED));
        assertFalse(result.diagnostics().contains(ScanResult.DIAG_UNLOADED_SKIPPED));

        ScanRequest exact = ScanRequest.of(SCOPE, 0, ScanScope.of(0, 64, 0, 1, 64, 1), 4);
        ScanResult finished = new WorldOreScanner(ScanFixtures.IRON_ORE).scan(snapshot, exact);
        assertFalse(finished.budgetExhausted());
        assertTrue(finished.complete());
        assertEquals(4, finished.consideredBlocks());
        assertEquals(4, finished.scannedBlocks());
        assertTrue(finished.diagnostics().isEmpty());
    }

    @Test
    void requestedUnloadedOnlyPolicyNeverTurnsUnloadedIntoAHitOrLoadsIt() {
        BlockPos pos = new BlockPos(8, 64, 8);
        BlockView fakeUnloadedOre = new BlockView(pos, ScanFixtures.ORE, "", false, false, false, true,
                false, false, Set.of("rts:unloaded"),
                new Observation(40, 7, "world.unloaded", Confidence.UNKNOWN));
        WorldSnapshot snapshot = ScanFixtures.snapshot(0, 40, 7, List.of(fakeUnloadedOre));
        AtomicInteger matcherCalls = new AtomicInteger();
        Predicate<BlockView> matcher = block -> {
            matcherCalls.incrementAndGet();
            return true;
        };
        ScanRequest request = new ScanRequest(SCOPE, 0, ScanScope.at(pos), false, 10);
        ScanResult result = new WorldOreScanner(matcher).scan(snapshot, request);

        assertEquals(0, matcherCalls.get());
        assertEquals(0, result.scannedBlocks());
        assertEquals(1, result.unloadedBlocks());
        assertEquals(1, result.consideredBlocks());
        assertTrue(result.hits().isEmpty());
        assertFalse(result.complete());
        assertTrue(result.diagnostics().contains(ScanResult.DIAG_UNLOADED_SKIPPED));
    }

    @Test
    void loadedButUnreadableBlockIsSkippedExplicitlyAndDimensionMismatchIsRejected() {
        BlockPos pos = new BlockPos(0, 64, 0);
        BlockView readFailed = new BlockView(pos, "", "", true, false, false, false, false, false,
                Set.of("rts:read-failed"), new Observation(40, 7, "world.read-failed", Confidence.UNKNOWN));
        WorldSnapshot snapshot = ScanFixtures.snapshot(0, 40, 7, List.of(readFailed));
        ScanRequest request = ScanRequest.of(SCOPE, 0, ScanScope.at(pos), 4);
        ScanResult result = new WorldOreScanner(ScanFixtures.IRON_ORE).scan(snapshot, request);

        assertEquals(1, result.consideredBlocks());
        assertEquals(0, result.scannedBlocks());
        assertEquals(1, result.skippedBlocks());
        assertEquals(0, result.unloadedBlocks());
        assertFalse(result.complete());
        assertTrue(result.diagnostics().contains(ScanResult.DIAG_LOADED_UNREADABLE));
        assertTrue(result.hits().isEmpty());

        ScanRequest wrongDimension = ScanRequest.of(SCOPE, 1, ScanScope.at(pos), 4);
        assertThrows(IllegalArgumentException.class,
                () -> new WorldOreScanner(ScanFixtures.IRON_ORE).scan(snapshot, wrongDimension));
    }
}

/** Minimal P029-style snapshots for read-only exploration tests. No Minecraft classes are used. */
final class ScanFixtures {

    static final String ORE = "gt:iron_ore";
    static final long TICK = 40;
    static final long REVISION = 7;
    static final Predicate<BlockView> IRON_ORE = block -> ORE.equals(block.blockId());

    private ScanFixtures() {
    }

    static Observation observation() {
        return new Observation(TICK, REVISION, "world.test", Confidence.OBSERVED);
    }

    static PlayerView player() {
        WorldPos feet = new WorldPos(0, new BlockPos(0, 64, 0));
        return new PlayerView(new WorldPos(0, new BlockPos(0, 65, 0)), feet, BlockFace.NORTH, true, false, 0);
    }

    static WorldSnapshot snapshot(int dimension, long tick, long revision, List<BlockView> blocks) {
        Observation overall = new Observation(tick, revision, "world.test", Confidence.OBSERVED);
        return new WorldSnapshot(revision, dimension, tick, overall, player(), blocks, List.of());
    }

    static BlockView air(BlockPos pos) {
        return new BlockView(pos, "minecraft:air", "0", true, true, false, false, false, true,
                Set.of("rts:air"), observation());
    }

    static BlockView stone(BlockPos pos) {
        return new BlockView(pos, "minecraft:stone", "0", true, false, true, true, true, false,
                Set.of(), observation());
    }

    static BlockView glass(BlockPos pos) {
        return new BlockView(pos, "minecraft:glass", "0", true, false, false, false, true, false,
                Set.of(), observation());
    }

    static BlockView ore(BlockPos pos, String blockId) {
        return new BlockView(pos, blockId, "0", true, false, false, true, true, false,
                Set.of(), observation());
    }

    static BlockView unloaded(BlockPos pos) {
        return new BlockView(pos, "", "", false, false, false, false, false, false,
                Set.of("rts:unloaded"), new Observation(TICK, REVISION, "world.unloaded", Confidence.UNKNOWN));
    }
}
