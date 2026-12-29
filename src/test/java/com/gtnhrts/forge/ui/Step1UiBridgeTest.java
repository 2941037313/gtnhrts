package com.gtnhrts.forge.ui;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskFilter;
import com.gtnhrts.rts.api.core.TaskGroup;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskOutcome;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.automation.step1.contract.Step1StationSource;
import com.gtnhrts.rts.automation.step1.order.OrderQueueView;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanFingerprint;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanPreview;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageService;
import com.gtnhrts.rts.ui.page.recipe.RecipeOrderFlow;
import com.gtnhrts.rts.ui.page.recipe.RecipePreviewView;
import com.gtnhrts.rts.ui.page.storage.Step1StockPanel;
import com.gtnhrts.rts.ui.page.storage.StorageCatalogView;
import com.gtnhrts.rts.ui.page.tasks.Step1OrderQueue;
import com.gtnhrts.rts.ui.page.tasks.TasksPage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** W6 bridge: real W2/W3/W4/W5 records map to neutral UI projections; unknown stays unknown. */
final class Step1UiBridgeTest {
    private static final ItemKey COBBLE = new ItemKey("minecraft:cobblestone", 0, "");
    private static final ItemKey PLANKS = new ItemKey("minecraft:planks", 0, "");
    private static final ItemKey FURNACE = new ItemKey("minecraft:furnace", 0, "");
    private static final String STORAGE_ID = "v1/scope/CHEST/0/10/64/20";
    private static final String LOCKED_STORAGE = "v1/scope/CHEST/0/20/64/20";
    private static final TaskId TASK = TaskId.parse("20000000-0000-0000-0000-000000000001");
    private static final TaskId TASK2 = TaskId.parse("20000000-0000-0000-0000-000000000002");

    private static Step1UiBridge bridge(Supplier<Step1StorageService.UiSnapshot> stock,
            Supplier<OrderQueueView> orders, Supplier<Step1StationSource> stations,
            java.util.function.Function<String, RecipePlanPreview> previews,
            Step1UiBridge.TaskLookup tasks) {
        return new Step1UiBridge(stations, stock, orders, previews, tasks);
    }

    private static Step1StorageService.UiSnapshot known() {
        Map<ResourceKey, Integer> confirmed = new LinkedHashMap<>();
        confirmed.put(COBBLE, 72);
        confirmed.put(PLANKS, 2);
        Map<ResourceKey, Integer> player = new LinkedHashMap<>();
        player.put(COBBLE, 8);
        player.put(PLANKS, 2);
        Map<ResourceKey, Integer> storage = new LinkedHashMap<>();
        storage.put(COBBLE, 64);
        Map<String, Map<ResourceKey, Integer>> byStorage = new LinkedHashMap<>();
        byStorage.put(STORAGE_ID, storage);
        return new Step1StorageService.UiSnapshot(true, "", 5L, 42L, 7L, confirmed, player, storage,
                byStorage,
                List.of(new Step1StorageService.StorageStatus(STORAGE_ID, "vanilla.chest", "minecraft:chest",
                                true, true, storage, ""),
                        new Step1StorageService.StorageStatus(LOCKED_STORAGE, "vanilla.chest",
                                "minecraft:chest", false, false, Map.of(), "RTS-WORLD-003")),
                List.of("RTS-WORLD-005"));
    }

    private static Step1StationSource stations(Step1StationSource.Snapshot snapshot) {
        return new Step1StationSource() {
            @Override public Optional<Snapshot> snapshot() { return Optional.ofNullable(snapshot); }
            @Override public Optional<InteractionTarget> targetFor(StorageRef ref) { return Optional.empty(); }
            @Override public Optional<InteractionTarget> targetFor(Station station) { return Optional.empty(); }
            @Override public List<com.gtnhrts.rts.api.nav.StandingSpot> standingSpots(InteractionTarget target) { return List.of(); }
            @Override public Optional<WorldSnapshot> worldSnapshot() { return Optional.empty(); }
            @Override public Optional<WorldPos> playerFeet() { return Optional.empty(); }
            @Override public boolean available() { return snapshot != null && snapshot.complete(); }
            @Override public List<String> statusCodes() {
                return snapshot == null ? List.of("RTS-WORLD-001") : snapshot.statusCodes();
            }
        };
    }

    private static TaskView task(TaskId id, String kind, TaskState state, TaskFailure failure) {
        return new TaskView(id, new TaskSpec(TaskKind.of(kind), "rts.automation.step1.order.title", null,
                Map.of("recipeId", "minecraft:furnace", "goalKey", "minecraft:furnace@0", "quantity", "2")),
                state, new TaskProgress(1, 2, "rts.automation.step1.progress.place"), 4L, failure,
                List.of(), null);
    }

    @Test
    void stockSnapshotMapsRealCountsPerStorageAndKeepsUnknownOutOfZero() {
        Step1UiBridge bridge = bridge(Step1UiBridgeTest::known, () -> null, () -> null, id -> null,
                Step1UiBridge.TaskLookup.NONE);
        Step1StockPanel.Snapshot snapshot = bridge.stockPanelSource().read();
        assertNotNull(snapshot);
        assertTrue(snapshot.known());
        assertEquals(5L, snapshot.stockRevision());
        assertEquals(42L, snapshot.observedAtTick());
        assertEquals(7L, snapshot.worldRevision());
        assertEquals(List.of("RTS-WORLD-005"), snapshot.discoveryStatusCodes());
        assertEquals(2, snapshot.storages().size());
        Step1StockPanel.StorageRow read = snapshot.storages().get(0);
        assertEquals(STORAGE_ID, read.storageId());
        assertEquals("minecraft:chest @ 10,64,20", read.label());
        assertTrue(read.reachable());
        assertTrue(read.read());
        assertEquals(List.of(new Step1StockPanel.StockLine(COBBLE.canonical(), "minecraft:cobblestone@0", 64)),
                read.stock());
        Step1StockPanel.StorageRow locked = snapshot.storages().get(1);
        assertEquals("minecraft:chest @ 20,64,20", locked.label());
        assertFalse(locked.reachable());
        assertFalse(locked.read());
        assertEquals("RTS-WORLD-003", locked.reasonKey());

        // Exact item identity stays in itemKey; human label is separate and never merged by NBT.
        assertEquals(List.of(new Step1StockPanel.StockLine(COBBLE.canonical(), "minecraft:cobblestone@0", 8),
                        new Step1StockPanel.StockLine(PLANKS.canonical(), "minecraft:planks@0", 2)),
                snapshot.playerStock());
        assertEquals(List.of(new Step1StockPanel.StockLine(COBBLE.canonical(), "minecraft:cobblestone@0", 64)),
                snapshot.storageStock());
        assertEquals(List.of(new Step1StockPanel.StockLine(COBBLE.canonical(), "minecraft:cobblestone@0", 72),
                        new Step1StockPanel.StockLine(PLANKS.canonical(), "minecraft:planks@0", 2)),
                snapshot.confirmedStock());

        // Catalog view is derived from the same rows; locked storage is UNAVAILABLE, not silently listed.
        StorageCatalogView.Snapshot catalog = bridge.catalogSource().read();
        assertTrue(catalog.available());
        assertEquals("step1:5", catalog.revision());
        assertEquals(2, catalog.entries().size());
        assertEquals("minecraft:chest @ 10,64,20", catalog.entries().get(0).key());
        assertEquals("vanilla.chest", catalog.entries().get(0).source());
        assertEquals(STORAGE_ID, catalog.entries().get(0).scope());
        assertEquals(StorageCatalogView.Availability.AVAILABLE, catalog.entries().get(0).availability());
        assertEquals("CONFIRMED", catalog.entries().get(0).confidence());
        assertEquals(StorageCatalogView.Availability.UNAVAILABLE, catalog.entries().get(1).availability());
        assertEquals("OBSERVED", catalog.entries().get(1).confidence());
    }

    @Test
    void unknownStockAndCatalogOnlyFallbackNeverInventCounts() {
        // W3 present but stock not checked: known=false, counts empty, reason preserved.
        Step1StorageService.UiSnapshot unknown = new Step1StorageService.UiSnapshot(false, "RTS-INT-003", 1L,
                0L, 0L, Map.of(), Map.of(), Map.of(), Map.of(),
                List.of(new Step1StorageService.StorageStatus(STORAGE_ID, "vanilla.chest", "minecraft:chest",
                        true, false, Map.of(), "RTS-INT-003")), List.of("RTS-WORLD-002"));
        Step1UiBridge bridge = bridge(() -> unknown, () -> null, () -> null, id -> null,
                Step1UiBridge.TaskLookup.NONE);
        Step1StockPanel.Snapshot snapshot = bridge.stockPanelSource().read();
        assertFalse(snapshot.known());
        assertEquals("RTS-INT-003", snapshot.unknownReasonKey());
        assertTrue(snapshot.playerStock().isEmpty());
        assertTrue(snapshot.confirmedStock().isEmpty());
        assertEquals(1, snapshot.storages().size());
        assertFalse(snapshot.storages().get(0).read());
        assertTrue(snapshot.storages().get(0).stock().isEmpty(), "unread storage has no counts, not zero");
        assertEquals(List.of("RTS-WORLD-002"), snapshot.discoveryStatusCodes());

        // W3 not wired: W2 discovery provides the catalog only; counts stay unknown/unread.
        Step1StationSource.Snapshot discovered = new Step1StationSource.Snapshot(3L, 9L,
                new Observation(9L, 9L, "test", Confidence.OBSERVED), List.of(),
                List.of(new Step1StationSource.StorageCatalogEntry(STORAGE_ID, "vanilla.chest", "minecraft:chest",
                                "0", 10, 64, 20, true, OptionalInt.empty(), ""),
                        new Step1StationSource.StorageCatalogEntry("v1/scope/PLAYER/0/0/0/0", "vanilla.player",
                                "player", "0", 0, 0, 0, true, OptionalInt.empty(), "")),
                false, List.of("RTS-WORLD-002"));
        Step1UiBridge fallback = bridge(() -> null, () -> null, () -> stations(discovered), id -> null,
                Step1UiBridge.TaskLookup.NONE);
        Step1StockPanel.Snapshot catalogOnly = fallback.stockPanelSource().read();
        assertNotNull(catalogOnly);
        assertFalse(catalogOnly.known());
        assertEquals(1, catalogOnly.storages().size(), "player inventory is informational, not a block target");
        Step1StockPanel.StorageRow row = catalogOnly.storages().get(0);
        assertEquals(STORAGE_ID, row.storageId());
        assertTrue(row.reachable());
        assertFalse(row.read());
        assertTrue(row.stock().isEmpty());
        assertEquals(List.of("RTS-WORLD-002"), catalogOnly.discoveryStatusCodes());
        assertFalse(catalogOnly.discoveryStatusCodes().isEmpty());
        // No station source and no stock service: the panel reports unavailable, never "0 items".
        assertNull(bridge(() -> null, () -> null, () -> null, id -> null, Step1UiBridge.TaskLookup.NONE)
                .stockPanelSource().read());

        // A failed task is surfaced as a failure code/key, never as completion.
        TaskFailure failure = new TaskFailure("RTS-RES-003", "rts.step1.storage.reason.unknownStorage", Map.of(), false);
        Step1UiBridge withTasks = bridge(Step1UiBridgeTest::known, () -> null, () -> null, id -> null,
                id -> TASK.canonical().equals(id)
                        ? Optional.of(task(TASK, "step1.inventory_check", TaskState.FAILED, failure))
                        : Optional.empty());
        Step1StockPanel.TaskInfo info = withTasks.stockPanelSource().task(TASK.canonical());
        assertEquals("FAILED", info.state());
        assertEquals("RTS-RES-003", info.failureCode());
        assertEquals("rts.step1.storage.reason.unknownStorage", info.failureMessageKey());
        assertTrue(info.terminal());
        assertNull(withTasks.stockPanelSource().task("missing-task"));
    }

    @Test
    void previewReadPortMapsRealPlanPreviewAndTaskState() {
        List<RecipePlanPreview.MaterialLine> materials = List.of(
                new RecipePlanPreview.MaterialLine(COBBLE, 16, 7, true, "MISSING_RESOURCE"),
                new RecipePlanPreview.MaterialLine(PLANKS, 2, 5, false, ""));
        RecipePlanPreview preview = new RecipePlanPreview(new PlanId("plan-42"), RecipeId.parse("minecraft:furnace"),
                FURNACE, 1, 2, 2, PlanStatus.NO_SOLUTION, false, false, false, "material_shortage",
                "RTS-PLAN-007", "rts.automation.step1.plan.preview_not_ready", 1L, 7L, 3L, 42L,
                new RecipePlanFingerprint("world:test", 1L, 7L, true, "s", 3L, "c", "st", "sg"),
                materials,
                List.of(new PlanDiagnostic("RTS-PLAN-007", PlanSeverity.ERROR,
                        "rts.automation.step1.plan.preview_not_ready", Map.of(), -1, "plan")),
                "table-1", STORAGE_ID, RecipePlanPreview.compactShortage(materials), 9L);
        TaskFailure failure = new TaskFailure("RTS-STEP1-008", "rts.automation.step1.order.insufficient_materials",
                Map.of(), false);
        Step1UiBridge bridge = bridge(() -> null, () -> null, () -> null,
                id -> "plan-42".equals(id) ? preview : null,
                id -> TASK.canonical().equals(id)
                        ? Optional.of(task(TASK, "step1.craft_order", TaskState.FAILED, failure))
                        : Optional.empty());
        RecipePreviewView.ReadPort port = bridge.recipePreviewPort();
        assertNull(port.read("plan-missing"));
        assertNull(port.read(""));
        RecipePreviewView.Preview mapped = port.read("plan-42");
        assertNotNull(mapped);
        assertEquals("plan-42", mapped.planId());
        assertEquals("minecraft:furnace", mapped.recipeKey());
        assertEquals("9", mapped.revision());
        assertEquals(9L, mapped.planVersion());
        assertFalse(mapped.ready());
        assertFalse(mapped.canSubmit());
        assertFalse(mapped.stale());
        assertFalse(mapped.awaiting());
        assertEquals("material_shortage", mapped.cause());
        assertEquals("RTS-PLAN-007", mapped.code());
        assertEquals(2, mapped.quantity());
        assertEquals(2, mapped.goalAmount());
        assertEquals("minecraft:cobblestone@0 7/16", mapped.shortage(), "compact shortage comes from W4");
        assertEquals(2, mapped.materials().size());
        RecipePreviewView.Line first = mapped.materials().get(0);
        assertEquals(COBBLE.canonical(), first.key());
        assertEquals("minecraft:cobblestone@0", first.labelKey());
        assertEquals(7, first.amount());
        assertEquals(16, first.required());
        assertEquals(9, first.missing());
        RecipePreviewView.Line second = mapped.materials().get(1);
        assertEquals(0, second.missing(), "surplus materials are not a gap");
        assertEquals(List.of("rts.automation.step1.plan.preview_not_ready"), mapped.gapKeys());
        assertEquals("rts.automation.step1.plan.preview_not_ready", mapped.summaryKey());

        RecipeOrderFlow.TaskStatusPort statuses = bridge.recipeTaskStatus();
        RecipeOrderFlow.TaskStatus status = statuses.read(TASK.canonical());
        assertEquals("FAILED", status.state());
        assertEquals("RTS-STEP1-008", status.failureCode());
        assertEquals("rts.automation.step1.order.insufficient_materials", status.failureMessageKey());
        assertEquals(RecipeOrderFlow.TaskStatus.EMPTY, statuses.read("missing"));
    }

    @Test
    void orderQueueProjectionKeepsResumePendingAndRecoveringFlags() {
        OrderQueueView.Entry recovering = new OrderQueueView.Entry(TASK.canonical(), "minecraft:furnace",
                "minecraft:furnace@0", 1, 0, "RECOVERING", 2L, false, false, false, false, false, false, "",
                "", "", "", "plan-a", false, false, true, false, true);
        OrderQueueView.Entry paused = new OrderQueueView.Entry(TASK2.canonical(), "minecraft:furnace",
                "minecraft:furnace@0", 2, 1, "PAUSED", 3L, false, false, true, false, false, false, "",
                "INIT", "", "", "plan-b", false, true, true, false, false);
        OrderQueueView view = new OrderQueueView(12L, "", List.of(recovering, paused), true, true,
                "recovering", TASK.canonical());
        Step1UiBridge bridge = bridge(() -> null, () -> view, () -> null, id -> null,
                Step1UiBridge.TaskLookup.NONE);
        Step1OrderQueue queue = bridge.orderQueue();
        assertEquals(12L, queue.tick());
        assertEquals("", queue.activeTaskId());
        assertTrue(queue.recovering());
        assertTrue(queue.blocked());
        assertEquals("recovering", queue.blockReason());
        assertEquals(TASK.canonical(), queue.blockTaskId());
        assertEquals(2, queue.entries().size());
        Step1OrderQueue.Entry first = queue.entries().get(0);
        assertEquals(TASK.canonical(), first.taskId());
        assertTrue(first.recovering());
        assertTrue(first.canCancel());
        assertFalse(first.canResume());
        assertFalse(first.canPause());
        Step1OrderQueue.Entry second = queue.entries().get(1);
        assertTrue(second.resumePending());
        assertFalse(second.active());
        assertTrue(second.canResume());
        assertEquals("INIT", second.phase());
        assertEquals("plan-b", second.planId());
        assertEquals(1, second.done());
        assertEquals(2, second.quantity());
        assertTrue(queue.find(TASK2.canonical()).isPresent());
        assertTrue(queue.isOrder(TASK.canonical()));
        assertFalse(queue.isOrder("not-an-order"));
        // No queue runtime wired: empty view, pages show no fake orders.
        assertEquals(Step1OrderQueue.empty(), bridge(() -> null, () -> null, () -> null, id -> null,
                Step1UiBridge.TaskLookup.NONE).orderQueue());
    }

    @Test
    void wiringBuildsPagesTasksDataAndPublishesTheSynchronousCommandSet() {
        assertEquals(java.util.Set.of("recipe.preview", "recipe.order", "step1.storage.check",
                "step1.storage.fetch", "step1.storage.deposit"), Step1UiWiring.SYNCHRONOUS_COMMANDS);

        TaskView running = task(TASK, "step1.craft_order", TaskState.RUNNING, null);
        TaskView paused = task(TASK2, "step1.craft_order", TaskState.PAUSED, null);
        TaskGroup root = new TaskGroup(null, List.of(TASK, TASK2), 6L);
        TaskService taskService = new TaskService() {
            @Override public TaskOutcome create(TaskSpec spec) { throw new UnsupportedOperationException(); }
            @Override public TaskOutcome apply(TaskId id, com.gtnhrts.rts.api.core.TaskAction action, long rev) { throw new UnsupportedOperationException(); }
            @Override public TaskOutcome reorder(TaskId parent, List<TaskId> children, long rev) { throw new UnsupportedOperationException(); }
            @Override public Optional<TaskView> find(TaskId id) {
                if (TASK.equals(id)) return Optional.of(running);
                if (TASK2.equals(id)) return Optional.of(paused);
                return Optional.empty();
            }
            @Override public List<TaskView> list(TaskFilter filter) { return List.of(running, paused); }
            @Override public TaskGroup rootGroup() { return root; }
            @Override public TaskGroup group(TaskId parentId) { return root; }
        };
        RtsServices services = new RtsServices() {
            @Override public <T> Optional<T> find(Class<T> type) {
                return TaskService.class.equals(type) ? Optional.of(type.cast(taskService)) : Optional.empty();
            }
            @Override public <T> T require(Class<T> type) { return find(type).orElseThrow(); }
            @Override public boolean has(Class<?> type) { return TaskService.class.equals(type); }
        };
        OrderQueueView view = new OrderQueueView(12L, TASK.canonical(),
                List.of(new OrderQueueView.Entry(TASK.canonical(), "minecraft:furnace", "minecraft:furnace@0", 1,
                                0, "RUNNING", 3L, false, true, false, false, false, false, "", "PLACE", "", "",
                                "plan-a", true, false, true, false, false)),
                false, true, "active", TASK.canonical());
        Step1UiBridge bridge = bridge(Step1UiBridgeTest::known, () -> view, () -> null, id -> null,
                id -> taskService.find(TaskId.parse(id)));
        TasksPage.TasksReadOnlySource source = Step1UiWiring.tasksSource(services, bridge);
        TasksPage.TasksData data = source.read();
        assertEquals(2, data.tasks().size());
        assertEquals(1, data.queues().size());
        assertEquals(List.of(TASK, TASK2), data.queues().get(0).orderedIds());
        assertEquals(2, data.queues().get(0).members().size());
        assertEquals(1, data.orders().entries().size());
        assertTrue(data.orders().entries().get(0).active());
        assertEquals(TASK.canonical(), data.orders().activeTaskId());
        assertEquals("active", data.orders().blockReason());

        assertNotNull(Step1UiWiring.tasksPage(services, bridge));
        assertNotNull(Step1UiWiring.recipePage((q, seq, rev) -> null, null, bridge));
        var storagePage = Step1UiWiring.storagePage(bridge);
        assertNotNull(storagePage.stockPanel());
        assertNotNull(storagePage.catalogView());
        // Empty services degrade to no tasks/queues instead of throwing.
        RtsServices empty = new RtsServices() {
            @Override public <T> Optional<T> find(Class<T> type) { return Optional.empty(); }
            @Override public <T> T require(Class<T> type) { throw new IllegalStateException(); }
            @Override public boolean has(Class<?> type) { return false; }
        };
        TasksPage.TasksData degraded = Step1UiWiring.tasksSource(empty, bridge).read();
        assertTrue(degraded.tasks().isEmpty());
        assertTrue(degraded.queues().isEmpty());
        assertEquals(1, degraded.orders().entries().size());
    }
}
