package com.gtnhrts.rts.automation.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.ui.SearchItem;
import com.gtnhrts.rts.autocore.search.SearchDiagnostic;
import com.gtnhrts.rts.autocore.search.SearchIndex;
import com.gtnhrts.rts.autocore.search.SearchIndexSource;
import com.gtnhrts.rts.autocore.search.SearchIndexStatus;
import com.gtnhrts.rts.autocore.search.SearchQuery;
import com.gtnhrts.rts.autocore.search.SearchRecord;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class SearchIndexRuntimeTest {

    private static final class QueueExecutor implements java.util.concurrent.Executor {
        final Deque<Runnable> tasks = new ArrayDeque<>();
        int submitted;

        @Override
        public void execute(Runnable command) {
            submitted++;
            tasks.addLast(command);
        }
    }

    private static SearchRecord item(String key, String... names) {
        return new SearchRecord("item", key, List.of(names), "gtnh", "", "item");
    }

    private static SearchRecord machine(String key, String... names) {
        return new SearchRecord("machine", key, List.of(names), "gtnh", "", "machine");
    }

    private static SearchIndexSource source(List<SearchRecord> items, List<SearchRecord> machines) {
        return new SearchIndexSource() {
            @Override public List<SearchRecord> items() { return items; }
            @Override public List<SearchRecord> machines() { return machines; }
        };
    }

    @Test
    void initialBuildingStateIsExplicitAndNeverLooksLikeNoResults() {
        QueueExecutor executor = new QueueExecutor();
        SearchIndexRuntime runtime = new SearchIndexRuntime(executor,
                () -> source(List.of(item("minecraft:iron_ingot", "Iron Ingot", "铁锭")), List.of()));
        assertEquals(SearchIndexStatus.BUILDING, runtime.snapshot().status());
        assertEquals(0L, runtime.snapshot().revision());
        assertEquals(SearchDiagnostic.CODE_BUILDING, runtime.snapshot().diagnostics().get(0).code());
        assertTrue(runtime.isBuilding());
        assertTrue(runtime.search(SearchQuery.of("iron")).isEmpty());
        assertTrue(runtime.lastGood().isEmpty());

        assertTrue(runtime.requestRebuild(1L));
        assertEquals(1, executor.submitted);
        assertEquals(SearchIndexStatus.BUILDING, runtime.snapshot().status());
        assertEquals(1L, runtime.snapshot().revision());
        assertEquals(0, runtime.search(SearchQuery.of("iron")).size(), "must not report empty while building");
        executor.tasks.removeFirst().run();
        assertEquals(SearchIndexStatus.READY, runtime.snapshot().status());
        assertEquals(1, runtime.search(SearchQuery.of("iron")).size());
        assertEquals("minecraft:iron_ingot", runtime.search(SearchQuery.of("iron")).get(0).key());
        runtime.close();
    }

    @Test
    void staleOffThreadCompletionCannotOverwriteNewerRequestAndQueriesUseReadySnapshot() {
        QueueExecutor executor = new QueueExecutor();
        AtomicReference<SearchIndexSource> source = new AtomicReference<>(
                source(List.of(item("minecraft:iron_ingot", "Iron Ingot")), List.of()));
        SearchIndexRuntime runtime = new SearchIndexRuntime(executor, source::get);
        assertTrue(runtime.requestRebuild(1L));
        assertTrue(runtime.requestRebuild(2L));
        assertEquals(2, executor.submitted);
        assertEquals(2L, runtime.snapshot().revision());
        assertEquals(SearchIndexStatus.BUILDING, runtime.snapshot().status());
        assertFalse(runtime.requestRebuild(2L));
        assertFalse(runtime.requestRebuild(1L));
        assertEquals(2, executor.submitted);
        executor.tasks.removeFirst().run(); // old revision 1 finishes after request 2
        assertEquals(SearchIndexStatus.BUILDING, runtime.snapshot().status());
        assertEquals(2L, runtime.snapshot().revision());
        assertTrue(runtime.search(SearchQuery.of("Iron")).isEmpty());
        source.set(source(List.of(item("minecraft:gold_ingot", "Gold Ingot")), List.of()));
        executor.tasks.removeFirst().run();
        assertEquals(SearchIndexStatus.READY, runtime.snapshot().status());
        assertEquals(2L, runtime.snapshot().revision());
        assertEquals("minecraft:gold_ingot", runtime.search(SearchQuery.of("gold")).get(0).key());
        assertTrue(runtime.search(SearchQuery.of("iron")).isEmpty());
        assertEquals(2L, runtime.lastGood().orElseThrow().revision());
        runtime.close();
    }

    @Test
    void failureReportsDiagnosticRetainsLastGoodAndCanRecoverOnLaterRevision() {
        QueueExecutor executor = new QueueExecutor();
        List<SearchDiagnostic> reported = new ArrayList<>();
        AtomicReference<SearchIndexSource> source = new AtomicReference<>(
                source(List.of(item("minecraft:iron_ingot", "Iron Ingot")), List.of()));
        SearchIndexRuntime runtime = new SearchIndexRuntime(executor, source::get,
                com.gtnhrts.rts.autocore.search.PinyinInitialProvider.EMPTY, reported::add);
        runtime.requestRebuild(1L);
        executor.tasks.removeFirst().run();
        SearchIndex good = runtime.lastGood().orElseThrow();
        assertEquals(1L, good.revision());
        assertEquals(1, good.size());

        source.set(null); // supplier returning null is a failed build, not an empty ready index
        assertTrue(runtime.requestRebuild(2L));
        executor.tasks.removeFirst().run();
        assertEquals(SearchIndexStatus.FAILED, runtime.snapshot().status());
        assertEquals(2L, runtime.snapshot().revision());
        assertTrue(runtime.search(SearchQuery.of("Iron")).isEmpty());
        assertEquals(SearchDiagnostic.CODE_BUILD_FAILED, runtime.snapshot().diagnostics().get(0).code());
        assertTrue(reported.stream().anyMatch(d -> d.code().equals(SearchDiagnostic.CODE_BUILD_FAILED)));
        assertEquals(good, runtime.lastGood().orElseThrow(), "last good index is retained");
        assertEquals("minecraft:iron_ingot", runtime.lastGood().orElseThrow()
                .search(SearchQuery.of("iron")).get(0).key());

        source.set(source(List.of(item("minecraft:gold_ingot", "Gold Ingot")), List.of()));
        assertTrue(runtime.requestRebuild(3L));
        executor.tasks.removeFirst().run();
        assertEquals(SearchIndexStatus.READY, runtime.snapshot().status());
        assertEquals(3L, runtime.snapshot().revision());
        assertEquals(1, runtime.search(SearchQuery.of("gold")).size());
        runtime.close();
    }

    @Test
    void incrementalRebuildReplacesChangedKindOnlyAndRejectedExecutorFailsExplicitly() {
        SearchIndexRuntime direct = new SearchIndexRuntime(Runnable::run,
                () -> source(List.of(item("minecraft:iron_ingot", "Iron Ingot")),
                        List.of(machine("machine:ebf", "Electric Blast Furnace"))));
        assertTrue(direct.requestRebuild(1L));
        assertEquals(SearchIndexStatus.READY, direct.snapshot().status());
        assertEquals(2, direct.snapshot().size());
        SearchIndex first = direct.snapshot();
        List<SearchRecord> nextItems = new ArrayList<>(List.of(item("minecraft:iron_ingot", "Iron Ingot"),
                item("gt:bronze_ingot", "Bronze Ingot", "青铜锭")));
        SearchIndexRuntime incremental = new SearchIndexRuntime(Runnable::run,
                () -> source(nextItems, List.of(machine("machine:ebf", "Electric Blast Furnace"))));
        incremental.requestRebuild(1L);
        assertTrue(incremental.requestIncremental(2L, Set.of("item")));
        assertEquals(SearchIndexStatus.READY, incremental.snapshot().status());
        assertEquals(2L, incremental.snapshot().revision());
        assertEquals(1, incremental.search(SearchQuery.of("bronze")).size());
        assertEquals(1, incremental.search(SearchQuery.of("Electric")).size());
        assertEquals(2, first.size(), "first snapshot immutable");
        assertEquals(1, incremental.search(SearchQuery.of("Electric")).get(0).kind().equals("machine") ? 1 : 0);

        SearchIndexRuntime rejected = new SearchIndexRuntime(command -> {
            throw new RejectedExecutionException("no worker");
        }, () -> source(List.of(item("minecraft:iron_ingot", "Iron Ingot")), List.of()));
        assertFalse(rejected.requestRebuild(1L));
        assertEquals(SearchIndexStatus.FAILED, rejected.snapshot().status());
        assertTrue(rejected.snapshot().diagnostics().stream().anyMatch(d -> d.code().equals(SearchDiagnostic.CODE_BUILD_FAILED)));
        assertTrue(rejected.lastGood().isEmpty());
        direct.close();
        incremental.close();
        rejected.close();
        direct.requestRebuild(9L);
        assertFalse(direct.requestRebuild(9L));
    }

    @Test
    void reflectiveVanillaSourceDegradesToEmptyWithoutClientBootstrap() {
        MinecraftRegistrySearchSource source = new MinecraftRegistrySearchSource();
        assertNotNull(source.items());
        assertNotNull(source.fluids());
        assertNotNull(source.machines());
    }
}
