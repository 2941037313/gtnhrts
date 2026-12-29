package com.gtnhrts.rts.step1.order;

import com.gtnhrts.rts.api.core.TaskAction;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeConditions;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.automation.step1.contract.Step1OrderIntake;
import com.gtnhrts.rts.automation.step1.contract.Step1RecipeSource;
import com.gtnhrts.rts.automation.step1.order.CraftOrderDriver;
import com.gtnhrts.rts.automation.step1.order.OrderQueueAction;
import com.gtnhrts.rts.automation.step1.order.OrderQueueResult;
import com.gtnhrts.rts.automation.step1.order.OrderQueueRuntime;
import com.gtnhrts.rts.automation.step1.order.OrderQueueView;
import com.gtnhrts.rts.core.action.InstructionExecutor;
import com.gtnhrts.rts.core.action.InstructionHandlerRegistry;
import com.gtnhrts.rts.core.control.ControlStateMachine;
import com.gtnhrts.rts.core.sched.SchedulerConfig;
import com.gtnhrts.rts.core.sched.SchedulerTickResult;
import com.gtnhrts.rts.core.sched.TaskRuntimeScheduleAdapter;
import com.gtnhrts.rts.core.sched.TaskScheduler;
import com.gtnhrts.rts.core.task.store.TaskServiceImpl;
import com.gtnhrts.rts.step1.order.OrderFakes.FakeFetchHandler;
import com.gtnhrts.rts.step1.order.OrderFakes.FakeNavigationService;
import com.gtnhrts.rts.step1.order.OrderFakes.FakeRecipeSource;
import com.gtnhrts.rts.step1.order.OrderFakes.FakeStationSource;
import com.gtnhrts.rts.step1.order.OrderFakes.FakeStockSource;
import com.gtnhrts.rts.step1.order.OrderFakes.InMemoryTaskStore;
import com.gtnhrts.rts.step1.order.OrderFakes.MarkerServices;
import com.gtnhrts.rts.step1.order.OrderFakes.MemoryIntentLog;
import com.gtnhrts.rts.step1.order.OrderFakes.RecordingSink;
import com.gtnhrts.rts.step1.order.OrderFakes.SequenceIds;
import com.gtnhrts.rts.step1.order.OrderFakes.TestClock;
import com.gtnhrts.rts.step1.order.OrderFakes.TestMainThread;
import com.gtnhrts.rts.step1.order.OrderFakes.TestTicker;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Headless integration harness: real {@code TaskServiceImpl/TaskRuntime/TaskScheduler/
 * InstructionExecutor/ControlStateMachine} plus the real W5 {@link OrderQueueRuntime} and
 * {@link CraftOrderDriver}, with only the world/ports replaced by deterministic fakes.
 */
final class OrderTestSupport {

    static final ScopeId PLAYER = ScopeId.solo("w5-order-test")
            .player(UUID.fromString("00000000-0000-0000-0000-0000000000aa"));

    private OrderTestSupport() {
    }

    static final class Harness {
        final InMemoryTaskStore store;
        final TestTicker ticker = new TestTicker();
        final TestMainThread main = new TestMainThread();
        final TestClock clock = new TestClock();
        final RecordingSink sink = new RecordingSink();
        final SequenceIds ids;
        final FakeRecipeSource recipes = new FakeRecipeSource();
        final FakeStationSource stations = new FakeStationSource();
        final FakeStockSource stock = new FakeStockSource();
        final FakeFetchHandler fetch;
        final FakeNavigationService nav;
        final FakeWorkbenchPort workbench;
        final ControlStateMachine control;
        final TaskServiceImpl tasks;
        final TaskRuntimeScheduleAdapter adapter;
        final InstructionHandlerRegistry handlerRegistry = new InstructionHandlerRegistry();
        final InstructionExecutor executor;
        final TaskScheduler scheduler;
        final CraftOrderDriver driver;
        OrderQueueRuntime orders;
        long tick;
        long worldRevision = 1L;
        boolean gate = true;

        Harness() {
            this(new InMemoryTaskStore(), 1L);
        }

        Harness(InMemoryTaskStore store, long firstTaskId) {
            this.store = store;
            this.ids = new SequenceIds(firstTaskId);
            this.fetch = new FakeFetchHandler(stock);
            this.nav = new FakeNavigationService(stations);
            this.workbench = FakeWorkbenchPort.furnace();
            this.fetch.workbench = workbench;
            this.control = new ControlStateMachine(worldRevision);
            this.tasks = new TaskServiceImpl(PLAYER, store, ticker, main, clock, sink, ids,
                    new com.gtnhrts.rts.core.task.store.TaskKindRegistry(), new MarkerServices());
            this.adapter = new TaskRuntimeScheduleAdapter(tasks);
            this.handlerRegistry.register(fetch);
            this.executor = new InstructionExecutor(handlerRegistry, new MemoryIntentLog(),
                    new MarkerServices(), sink);
            this.scheduler = new TaskScheduler(SchedulerConfig.standard(), clock, adapter, control,
                    executor, () -> gate, sink);
            this.orders = new OrderQueueRuntime(tasks, control, () -> gate, stations, stock,
                    recipes, nav, workbench);
            this.driver = new CraftOrderDriver(() -> orders);
            this.tasks.registerDriver(driver);
        }

        // ---- driving ticks (W7 order: coordinator tick, then scheduler tick) ----

        SchedulerTickResult tick() {
            long next = tick + 1L;
            ticker.set(next);
            orders.tick(next);
            SchedulerTickResult result = scheduler.tick(next, worldRevision);
            tick = next;
            return result;
        }

        int ticks() {
            return (int) tick;
        }

        /** Ticks until the condition holds or maxTicks is exhausted; returns ticks taken (-1 timeout). */
        int runUntil(BooleanSupplier condition, int maxTicks) {
            for (int i = 0; i < maxTicks; i++) {
                if (condition.getAsBoolean()) return i;
                tick();
            }
            return condition.getAsBoolean() ? maxTicks : -1;
        }

        void run(int count) {
            for (int i = 0; i < count; i++) tick();
        }

        // ---- orders ----

        Step1OrderIntake.Result intake(String planId, int quantity) {
            return intake(planId, recipes.recipes.keySet().iterator().next(), quantity, "", "");
        }

        Step1OrderIntake.Result intake(String planId, RecipeId recipeId, int quantity,
                String stationId, String storageId) {
            Recipe recipe = recipes.recipe(recipeId).orElseThrow();
            String goal = recipe.outputs().get(0).item().canonical();
            return orders.accept(new Step1OrderIntake.Request(new PlanId(planId), recipeId, goal,
                    quantity, stationId, storageId, planId, "PLAYER_UI"), tick);
        }

        String order(String planId, int quantity) {
            Step1OrderIntake.Result result = intake(planId, quantity);
            if (!result.accepted()) {
                throw new AssertionError("intake rejected: " + result.code() + " " + result.messageKey());
            }
            return result.taskId();
        }

        String order(String planId, RecipeId recipeId, int quantity) {
            Step1OrderIntake.Result result = intake(planId, recipeId, quantity, "", "");
            if (!result.accepted()) {
                throw new AssertionError("intake rejected: " + result.code() + " " + result.messageKey());
            }
            return result.taskId();
        }

        OrderQueueResult action(String taskId, OrderQueueAction action) {
            return orders.action(tick, taskId, action);
        }

        TaskView task(String taskId) {
            return tasks.find(TaskId.parse(taskId)).orElse(null);
        }

        OrderQueueView view() {
            return orders.queueView();
        }

        List<OrderQueueView.Entry> entries() {
            return orders.queueView().entries();
        }

        OrderQueueView.Entry entry(String taskId) {
            for (OrderQueueView.Entry entry : entries()) {
                if (entry.taskId().equals(taskId)) return entry;
            }
            return null;
        }

        // ---- world seeding helpers ----

        void seedChest(ItemKey key, int count) {
            stock.setStorage(key, count);
        }

        void seedChestCobble(int count) {
            seedChest(OrderFakes.COBBLE, count);
        }

        /** Replaces the player inventory (workbench slots 10..45) and mirrors it into the stock view. */
        void seedPlayer(Map<ItemKey, Integer> counts) {
            for (int slot = 10; slot <= 45; slot++) workbench.putPlayerStack(slot, OrderFakes.STONE, 0);
            int slot = 10;
            for (Map.Entry<ItemKey, Integer> entry : counts.entrySet()) {
                int remaining = entry.getValue();
                while (remaining > 0 && slot <= 45) {
                    int stack = Math.min(64, remaining);
                    workbench.putPlayerStack(slot, entry.getKey(), stack);
                    remaining -= stack;
                    slot++;
                }
            }
            syncStockPlayer();
        }

        void seedPlayerCobble(int count) {
            LinkedHashMap<ItemKey, Integer> map = new LinkedHashMap<>();
            if (count > 0) map.put(OrderFakes.COBBLE, count);
            seedPlayer(map);
        }

        void syncStockPlayer() {
            stock.replacePlayer(workbench.playerCounts());
        }

        /** Switches the workbench crafting rule to the big-output variant (same 8-cobble shape). */
        void useBigFurnaceRule() {
            LinkedHashMap<Integer, String> cells = new LinkedHashMap<>();
            for (int cell = 0; cell < 9; cell++) {
                if (cell != 4) cells.put(cell, OrderFakes.COBBLE.canonical());
            }
            workbench.setRule(new FakeWorkbenchPort.RecipeRule(OrderFakes.FURNACE.canonical(), 100,
                    cells));
        }

        /** Two-input shapeless placement: row-major cells 0 (cobble) and 1 (stone) -> 4 planks. */
        void useShapelessPlanksRule() {
            LinkedHashMap<Integer, String> cells = new LinkedHashMap<>();
            cells.put(0, OrderFakes.COBBLE.canonical());
            cells.put(1, OrderFakes.STONE.canonical());
            workbench.setRule(new FakeWorkbenchPort.RecipeRule(OrderFakes.PLANKS.canonical(), 4,
                    cells));
        }

        /** Adds a recipe that yields 100 furnaces from 8 cobblestone (capacity-failure scenario). */
        RecipeId addBigOutputRecipe() {
            List<com.gtnhrts.rts.api.recipe.Ingredient> inputs = new java.util.ArrayList<>();
            for (int i = 0; i < 8; i++) {
                inputs.add(new com.gtnhrts.rts.api.recipe.Ingredient(List.of(OrderFakes.COBBLE),
                        List.of(), 1, com.gtnhrts.rts.api.recipe.IngredientUse.CONSUME, 10_000, 1, 0));
            }
            RecipeId id = RecipeId.parse("vanilla:crafting/shaped/3x3/bigfurnace000001");
            Recipe recipe = new Recipe(id, "vanilla.crafting",
                    com.gtnhrts.rts.api.recipe.RecipeKind.CRAFTING, "crafting.table", inputs,
                    List.of(new OutputSpec(OrderFakes.FURNACE, null, 100, 10_000,
                            com.gtnhrts.rts.api.recipe.OutputRole.PRIMARY)),
                    new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false), null,
                    0, Set.of());
            recipes.add(recipe, new Step1RecipeSource.GridLayout(id, 3, 3,
                    List.of(0, 1, 2, 3, -1, 4, 5, 6, 7)));
            return id;
        }

        /** Two-input shapeless recipe (no stored layout): 1 cobble + 1 stone -> 4 planks. */
        RecipeId addShapelessPlanksRecipe() {
            RecipeId id = RecipeId.parse("vanilla:crafting/shapeless/planks00000000000001");
            Recipe recipe = OrderFakes.twoInputRecipe(id, OrderFakes.COBBLE, OrderFakes.STONE,
                    OrderFakes.PLANKS, 4);
            recipes.add(recipe, null);
            return id;
        }

        /** Fills every player slot with full stone stacks except the listed free slots. */
        void fillInventoryWithStone(int fromSlot, int toSlot) {
            for (int slot = fromSlot; slot <= toSlot; slot++) {
                workbench.putPlayerStack(slot, OrderFakes.STONE, 64);
            }
        }

        // ---- convenience assertions ----

        int playerCount(ItemKey key) {
            return workbench.playerCount(key);
        }

        int chestCount(ItemKey key) {
            return stock.storageCount(key);
        }

        long rootChildren() {
            return tasks.rootGroup().orderedChildren().size();
        }

        TaskView viewOf(String taskId) {
            return task(taskId);
        }

        String stateOf(String taskId) {
            TaskView view = task(taskId);
            return view == null ? "MISSING" : view.state().name();
        }

        int totalClicks() {
            return workbench.clickCount();
        }

        int totalOpens() {
            return workbench.openCount();
        }

        int totalFetches() {
            return fetch.requests.size();
        }

        void scheduleResource(OrderFakes.FakeRecipeSource source) {
            // reserved for future recipe variants
        }

        String canonical(ResourceKey key) {
            return key.canonical();
        }

        Optional<TaskView> find(String taskId) {
            return tasks.find(TaskId.parse(taskId));
        }
    }
}
