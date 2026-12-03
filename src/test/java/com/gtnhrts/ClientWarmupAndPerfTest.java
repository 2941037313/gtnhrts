package com.gtnhrts;

import com.gtnhrts.ai.AiToolSchema;
import com.gtnhrts.api.ui.AiUiApi;
import com.gtnhrts.core.ClientWarmupManager;
import com.gtnhrts.crops.CropsNhPlanner;
import com.gtnhrts.oresim.math.GtnhOreSimMath;
import com.gtnhrts.oresim.math.PureXstr;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure-Java headless regression tests for Pass-4 backend first-open performance optimizations:
 * <ul>
 *   <li>{@link ClientWarmupManager.BudgetedMainThreadQueue} FIFO, dedup, time-slicing &amp; exception isolation</li>
 *   <li>{@link ClientWarmupManager.DeduplicatedAsyncRunner} in-flight key dedup &amp; generation cancellation</li>
 *   <li>{@link AiToolSchema#scorePreNormalizedItemSearchMatch} parity with {@code scoreItemSearchMatch} &amp; tool count cache</li>
 *   <li>{@link GtnhOreSimMath#findRichestOilChunkInRegion} bit-exact parity with 64 independent skip-based oil predictions</li>
 * </ul>
 * Strictly zero {@code net.minecraft.*} runtime classloading.
 */
class ClientWarmupAndPerfTest {

    @Test
    void budgetedMainThreadQueueEnforcesFifoDedupSlicingBudgetAndExceptionIsolation() {
        ClientWarmupManager.BudgetedMainThreadQueue queue = new ClientWarmupManager.BudgetedMainThreadQueue();
        List<String> events = new ArrayList<>();

        // Multi-tick sliced task requiring 3 steps
        final AtomicInteger sliceSteps = new AtomicInteger(0);
        ClientWarmupManager.MainThreadSliceTask sliced = new ClientWarmupManager.MainThreadSliceTask() {
            @Override
            public String name() {
                return "sliced_scan";
            }

            @Override
            public boolean step(long deadlineNanos) {
                int s = sliceSteps.incrementAndGet();
                events.add("slice:" + s);
                return s >= 3;
            }
        };

        // Throwing task must not break subsequent tasks
        ClientWarmupManager.MainThreadSliceTask failing = new ClientWarmupManager.MainThreadSliceTask() {
            @Override
            public String name() {
                return "failing_task";
            }

            @Override
            public boolean step(long deadlineNanos) {
                events.add("fail");
                throw new IllegalStateException("simulated error");
            }
        };

        ClientWarmupManager.MainThreadSliceTask tail = new ClientWarmupManager.MainThreadSliceTask() {
            @Override
            public String name() {
                return "tail_task";
            }

            @Override
            public boolean step(long deadlineNanos) {
                events.add("tail");
                return true;
            }
        };

        assertTrue(queue.enqueueIfAbsent(sliced));
        assertFalse(queue.enqueueIfAbsent(sliced), "Duplicate task name must be rejected while queued");
        assertTrue(queue.enqueueIfAbsent(failing));
        assertTrue(queue.enqueueIfAbsent(tail));
        assertEquals(3, queue.size());

        // Tick 1 & 2: sliced task returns false -> stops slice immediately, 0 tasks finished
        assertEquals(0, queue.runTickSlice(10_000_000L));
        assertEquals(0, queue.runTickSlice(10_000_000L));
        assertEquals(3, queue.size());

        // Tick 3: sliced finishes, failing throws and is isolated, tail runs and finishes
        int doneTick3 = queue.runTickSlice(50_000_000L);
        assertEquals(3, doneTick3);
        assertTrue(queue.isEmpty());
        assertEquals(Arrays.asList("slice:1", "slice:2", "slice:3", "fail", "tail"), events);

        // Once completed, the same task name may be enqueued again (e.g. after world switch)
        assertTrue(queue.enqueueIfAbsent(tail));
        assertEquals(1, queue.size());
        queue.clear();
        assertTrue(queue.isEmpty());
    }

    @Test
    void deduplicatedAsyncRunnerDeduplicatesInFlightAndCancelsStaleWorldGenerations() throws Exception {
        ClientWarmupManager.DeduplicatedAsyncRunner runner =
                new ClientWarmupManager.DeduplicatedAsyncRunner("gtnhrts-test-warmup");
        try {
            CountDownLatch task1Started = new CountDownLatch(1);
            CountDownLatch releaseTask1 = new CountDownLatch(1);
            CountDownLatch task1Finished = new CountDownLatch(1);
            AtomicInteger task1Runs = new AtomicInteger(0);

            assertTrue(runner.submit("key:dup", () -> {
                task1Runs.incrementAndGet();
                task1Started.countDown();
                try {
                    releaseTask1.await(3, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {}
                task1Finished.countDown();
            }));

            assertTrue(task1Started.await(3, TimeUnit.SECONDS));
            assertTrue(runner.isInFlight("key:dup"));
            // Duplicate submission while in-flight must be ignored
            assertFalse(runner.submit("key:dup", task1Runs::incrementAndGet));

            // Queue a world-scoped task for the current generation AND a global task behind task1
            int genBefore = runner.currentGeneration();
            AtomicInteger staleWorldRuns = new AtomicInteger(0);
            AtomicInteger globalRuns = new AtomicInteger(0);
            CountDownLatch globalDone = new CountDownLatch(1);

            assertTrue(runner.submitForGeneration("world:stale", genBefore, staleWorldRuns::incrementAndGet));
            assertTrue(runner.submit("global:keep", () -> {
                globalRuns.incrementAndGet();
                globalDone.countDown();
            }));

            // Advance generation BEFORE releasing task1 -> world:stale must be skipped, global:keep must still run!
            assertEquals(genBefore + 1, runner.advanceGeneration());
            releaseTask1.countDown();

            assertTrue(task1Finished.await(3, TimeUnit.SECONDS));
            assertTrue(globalDone.await(3, TimeUnit.SECONDS));

            assertEquals(1, task1Runs.get(), "In-flight duplicate key must execute only once");
            assertEquals(0, staleWorldRuns.get(), "World-scoped task from previous generation must be skipped");
            assertEquals(1, globalRuns.get(), "Global task must still run across generation changes");

            // After completion, key:dup can be submitted again
            CountDownLatch rerunDone = new CountDownLatch(1);
            assertTrue(runner.submit("key:dup", () -> {
                task1Runs.incrementAndGet();
                rerunDone.countDown();
            }));
            assertTrue(rerunDone.await(3, TimeUnit.SECONDS));
            assertEquals(2, task1Runs.get());
        } finally {
            runner.shutdownNow();
        }
    }

    @Test
    void preNormalizedItemSearchScoringMatchesOriginalAcrossLocales() {
        String[] queries = {
                "铁板",
                "砖高炉",
                "iron plate",
                "gregtech:gt.metaitem.01@17032",
                "lv macerator",
                "青铜 研磨",
                "copper",
                "§6钢锭",
                "circuit",
                "nonexistent_xyz"
        };

        Object[][] items = {
                {"铁板", "gregtech:gt.metaitem.01", 17032, true, 64},
                {"§e砖高炉", "gregtech:gt.blockmachines", 140, true, 0},
                {"Iron Plate", "gregtech:gt.metaitem.01", 17032, true, 12},
                {"青铜研磨机 (LV)", "gregtech:gt.blockmachines", 301, true, 1},
                {"Basic Electronic Circuit", "gregtech:gt.metaitem.01", 32701, true, 0},
                {"钢锭", "gregtech:gt.metaitem.01", 11305, false, 128},
                {"Copper Ingot", "minecraft:iron_ingot", 0, false, 3},
                {"LV Macerator", "gregtech:gt.blockmachines", 301, true, 0}
        };

        for (String q : queries) {
            String normQ = AiToolSchema.normalizeSearchText(q);
            String[] tokens = normQ.indexOf(' ') >= 0 ? normQ.split("\\s+") : null;
            for (Object[] item : items) {
                String disp = (String) item[0];
                String reg = (String) item[1];
                int meta = (Integer) item[2];
                boolean craftable = (Boolean) item[3];
                int stock = (Integer) item[4];

                int expected = AiToolSchema.scoreItemSearchMatch(q, disp, reg, meta, craftable, stock);
                String nd = AiToolSchema.normalizeSearchText(disp);
                String nr = AiToolSchema.normalizeSearchText(reg);
                int actual = AiToolSchema.scorePreNormalizedItemSearchMatch(
                        normQ, tokens, nd, nr, nr + "@" + meta, craftable, stock);

                assertEquals(expected, actual,
                        "Score mismatch for query='" + q + "' item='" + disp + "' (" + reg + ":" + meta + ")");
            }
        }
    }

    @Test
    void aiExposedToolCountAndDescriptorCacheStayConsistent() {
        int fullSize = AiToolSchema.buildOpenAiToolsJson().size();
        assertEquals(fullSize, AiToolSchema.getExposedToolCount());
        assertTrue(AiToolSchema.getExposedToolCount() >= 26);

        List<AiUiApi.ToolDescriptor> first = AiUiApi.extractToolDescriptors();
        List<AiUiApi.ToolDescriptor> second = AiUiApi.extractToolDescriptors();
        assertEquals(fullSize, first.size());
        assertSame(first, second, "Tool descriptors should return cached immutable snapshot");
    }

    @Test
    void oreSimSequentialOilRegionMatchesIndependentSkipBitForBit() {
        long[] seeds = {0L, 1L, -42L, 123456789012345L, -90817263544332211L, 0xCAFEBABEL};
        int[] baseAmounts = {0, 4000, 5000, 6667, 15000, 85000, 320000};
        int[] dims = {0, -1, 7, 29};

        for (long worldSeed : seeds) {
            for (int dimId : dims) {
                for (int baseAmount : baseAmounts) {
                    int rx = (int) (worldSeed & 7L) - 3;
                    int rz = (int) ((worldSeed >>> 3) & 7L) - 3;
                    long oilSeed = worldSeed + (long) dimId * 2L + (long) rx + 8267L * (long) rz;

                    // Reference: 64 independent skip-based RNG evaluations (exact legacy behavior)
                    int refBestIdx = -1;
                    int refBestPristine = 0;
                    for (int dx = 0; dx < 8; dx++) {
                        for (int dz = 0; dz < 8; dz++) {
                            PureXstr rng = new PureXstr(oilSeed);
                            // Simulate advance past getRandomFluid & getRandomAmount (2 draws)
                            rng.nextInt(100);
                            rng.nextInt(1000);
                            int skip = (dx << 3) | dz;
                            for (int i = 0; i < skip; i++) {
                                rng.next(24);
                            }
                            int pristine = (int) ((float) baseAmount * (0.75F + rng.nextFloat() / 2.0F));
                            int litersPerCycle = pristine > 5000 ? (pristine / 5000) : 0;
                            if (litersPerCycle <= 0) continue;
                            if (refBestIdx < 0 || pristine > refBestPristine) {
                                refBestIdx = skip;
                                refBestPristine = pristine;
                            }
                        }
                    }

                    // Optimized: single sequential pass
                    PureXstr fastRng = new PureXstr(oilSeed);
                    fastRng.nextInt(100);
                    fastRng.nextInt(1000);
                    long packed = GtnhOreSimMath.findRichestOilChunkInRegion(fastRng, baseAmount);

                    if (refBestIdx < 0) {
                        assertEquals(-1L, packed,
                                "Expected no valid oil chunk for baseAmount=" + baseAmount + " seed=" + worldSeed);
                    } else {
                        assertTrue(packed >= 0L);
                        int fastIdx = (int) (packed >>> 32);
                        int fastPristine = (int) (packed & 0xFFFFFFFFL);
                        assertEquals(refBestIdx, fastIdx, "Winning chunk index mismatch for seed=" + worldSeed);
                        assertEquals(refBestPristine, fastPristine, "Winning pristine amount mismatch for seed=" + worldSeed);
                    }
                }
            }
        }
    }

    @Test
    void cropsPlannerDefersPoolPairSelectionToActualChainOnly() {
        // Construct 20 decoy pools (100+ decoy crops) plus 1 target pool used to breed target_mid -> target_final
        List<CropsNhPlanner.MutationPoolDef> pools = new ArrayList<>();
        Set<String> owned = new HashSet<>(Arrays.asList("cropsnh:base1", "cropsnh:base2", "cropsnh:base3", "cropsnh:unusable"));
        for (int p = 0; p < 20; p++) {
            List<String> members = new ArrayList<>();
            members.add("cropsnh:base1");
            members.add("cropsnh:base2");
            for (int m = 0; m < 6; m++) {
                members.add("cropsnh:decoy_" + p + "_" + m);
            }
            pools.add(new CropsNhPlanner.MutationPoolDef("decoyPool_" + p, members));
        }
        pools.add(new CropsNhPlanner.MutationPoolDef("targetPool",
                Arrays.asList("cropsnh:base1", "cropsnh:base2", "cropsnh:base3", "cropsnh:unusable", "cropsnh:target_mid")));
        List<CropsNhPlanner.CropMutationEdge> dets = Collections.singletonList(
                new CropsNhPlanner.CropMutationEdge(
                        "cropsnh:target_final",
                        Arrays.asList("cropsnh:target_mid", "cropsnh:base3"),
                        false, "", Collections.emptyList(), null));

        AtomicInteger selectorCalls = new AtomicInteger(0);
        CropsNhPlanner.PoolPairSelector selector = (outCrop, pool, knownMembers, detList) -> {
            selectorCalls.incrementAndGet();
            // Growable filter must already have excluded cropsnh:unusable!
            assertFalse(knownMembers.contains("cropsnh:unusable"));
            return Arrays.asList("cropsnh:base2", "cropsnh:base3");
        };

        List<CropsNhPlanner.CropMutationEdge> chain = CropsNhPlanner.planMutationChain(
                owned,
                "cropsnh:target_final",
                dets,
                pools,
                selector,
                crop -> !"cropsnh:unusable".equals(crop));

        assertEquals(2, chain.size());
        assertEquals("cropsnh:target_mid", chain.get(0).outputCrop);
        assertEquals(Arrays.asList("cropsnh:base2", "cropsnh:base3"), chain.get(0).parents);
        assertEquals("cropsnh:target_final", chain.get(1).outputCrop);
        assertEquals(1, selectorCalls.get(),
                "PoolPairSelector must be invoked strictly for the 1 pool edge on the extracted chain, not 120+ decoy pool crops");

        // Unreachable target (like T16 primordialBerry with missing parents) must invoke selector ZERO times!
        selectorCalls.set(0);
        List<CropsNhPlanner.CropMutationEdge> empty = CropsNhPlanner.planMutationChain(
                owned,
                "cropsnh:unreachable_endgame",
                dets,
                pools,
                selector,
                crop -> !"cropsnh:unusable".equals(crop));
        assertTrue(empty.isEmpty());
        assertEquals(0, selectorCalls.get(),
                "Unreachable target must not invoke expensive PoolPairSelector on unrelated pools");
    }

    @Test
    void warmupCoordinatorNeverCallsOpenGlDirectly() throws Exception {
        String src = new String(Files.readAllBytes(
                Paths.get("src/main/java/com/gtnhrts/core/ClientWarmupManager.java")), StandardCharsets.UTF_8);
        assertFalse(src.contains("GL11"), "ClientWarmupManager must never call OpenGL");
        assertFalse(src.contains("Tessellator"), "ClientWarmupManager must never touch Tessellator");
        assertTrue(src.contains("[GTNH-RTS][Perf]"), "ClientWarmupManager must emit [GTNH-RTS][Perf] timing logs");
    }
}
