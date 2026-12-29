package com.gtnhrts.rts.step1.order;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionContext;
import com.gtnhrts.rts.api.core.InstructionHandler;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.MachineCapability;
import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.nav.NavigationHandle;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationService;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeConditions;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.storage.flow.FlowArgs;
import com.gtnhrts.rts.autocore.storage.flow.FlowKind;
import com.gtnhrts.rts.autocore.storage.flow.FlowRequest;
import com.gtnhrts.rts.automation.step1.contract.Step1RecipeSource;
import com.gtnhrts.rts.automation.step1.contract.Step1StationSource;
import com.gtnhrts.rts.automation.step1.contract.Step1StockSource;
import com.gtnhrts.rts.core.action.IntentLog;
import com.gtnhrts.rts.core.action.IntentRecord;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.Ticker;
import com.gtnhrts.rts.core.task.model.TaskDocument;
import com.gtnhrts.rts.core.task.model.TaskIdSource;
import com.gtnhrts.rts.core.task.store.TaskStorePort;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;

/** Deterministic doubles for the W5 order driver/queue tests. No Minecraft classes are touched. */
final class OrderFakes {

    private OrderFakes() {
    }

    static final ItemKey COBBLE = ItemKey.of("minecraft:cobblestone", 0, "");
    static final ItemKey FURNACE = ItemKey.of("minecraft:furnace", 0, "");
    static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "");
    static final ItemKey PLANKS = ItemKey.of("minecraft:planks", 0, "");

    static final RecipeId FURNACE_RECIPE = RecipeId.parse("vanilla:crafting/shaped/3x3/furnace0000000001");
    static final String CHEST_ID = "v1/testscope/CHEST/0/10/64/10";
    static final String PLAYER_STORAGE_ID = "v1/testscope/player/00000000-0000-0000-0000-0000000000aa";
    static final WorldPos TABLE_POS = new WorldPos(0, new BlockPos(0, 64, 2));
    static final WorldPos CHEST_POS = new WorldPos(0, new BlockPos(10, 64, 10));
    static final WorldPos TABLE_SPOT = new WorldPos(0, new BlockPos(0, 64, 1));
    static final WorldPos CHEST_SPOT = new WorldPos(0, new BlockPos(11, 64, 10));
    static final WorldPos START_FEET = new WorldPos(0, new BlockPos(5, 64, 5));
    static final StorageRef CHEST_REF = new StorageRef(new StorageId(CHEST_ID), "vanilla.chest");

    static ItemKey key(String itemId, int meta) {
        return ItemKey.of(itemId, meta, "");
    }

    // ------------------------------------------------------------------
    // Runtime / task-stack doubles.

    static final class TestTicker implements Ticker {
        private long tick;

        TestTicker() {
            this(0L);
        }

        TestTicker(long initial) {
            this.tick = Math.max(0L, initial);
        }

        @Override
        public long tick() {
            return tick;
        }

        void set(long value) {
            tick = Math.max(0L, value);
        }
    }

    static final class TestMainThread implements MainThread {
        @Override
        public boolean isMainThread() {
            return true;
        }

        @Override
        public void execute(Runnable task) {
            Objects.requireNonNull(task, "task").run();
        }
    }

    static final class TestClock extends Clock implements com.gtnhrts.rts.core.runtime.Clock {
        private long epochMillis = 1_700_000_000_000L;

        @Override
        public long epochMillis() {
            return epochMillis;
        }

        @Override
        public long monotonicNanos() {
            return epochMillis * 1_000_000L;
        }

        @Override
        public long millis() {
            return epochMillis;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(epochMillis);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    static final class RecordingSink implements DiagnosticSink {
        final List<DiagnosticEvent> events = new ArrayList<>();

        @Override
        public void emit(DiagnosticEvent event) {
            events.add(event);
        }

        boolean hasCode(String code) {
            for (DiagnosticEvent event : events) {
                if (code.equals(event.reasonCode())) return true;
            }
            return false;
        }
    }

    static final class SequenceIds implements TaskIdSource {
        private long next;

        SequenceIds() {
            this(1L);
        }

        SequenceIds(long first) {
            this.next = Math.max(1L, first);
        }

        @Override
        public TaskId next() {
            return TaskId.of(new UUID(0L, next++));
        }
    }

    static final class InMemoryTaskStore implements TaskStorePort {
        TaskDocument doc;
        String checksum;
        int saves;

        @Override
        public Optional<StoredTasks> load() {
            return doc == null ? Optional.empty() : Optional.of(new StoredTasks(doc, checksum));
        }

        @Override
        public String save(TaskDocument document, String expectedChecksum) {
            if (!Objects.equals(expectedChecksum, checksum)) {
                throw new DataStoreException("RTS-DATA-005", "rts.core.data.diag.conflict");
            }
            doc = document;
            checksum = "sha256:test-" + (++saves);
            return checksum;
        }
    }

    static final class MemoryIntentLog implements IntentLog {
        final List<IntentRecord> records = new ArrayList<>();

        @Override
        public IntentRecord append(IntentRecord record) {
            long seq = record.seq() == 0 ? records.size() + 1L : record.seq();
            IntentRecord assigned = new IntentRecord(record.formatVersion(), seq, record.kind(),
                    record.instructionId(), record.taskId(), record.taskRevision(),
                    record.handlerKind(), record.args(), record.policy(), record.status(),
                    record.code(), record.messageKey(), record.evidence(),
                    record.observedAtTick(), record.recordedAtTick());
            records.add(assigned);
            return assigned;
        }

        @Override
        public List<IntentRecord> replay() {
            return List.copyOf(records);
        }
    }

    static final class MarkerServices implements RtsServices {
        @Override
        public <T> Optional<T> find(Class<T> type) {
            return Optional.empty();
        }

        @Override
        public <T> T require(Class<T> type) {
            throw new IllegalStateException("no service: " + type.getSimpleName());
        }

        @Override
        public boolean has(Class<?> type) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // Recipe / stock / station doubles.

    static Recipe furnaceRecipe() {
        List<Ingredient> inputs = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            inputs.add(new Ingredient(List.of(COBBLE), List.of(), 1, IngredientUse.CONSUME, 10_000, 1, 0));
        }
        return new Recipe(FURNACE_RECIPE, "vanilla.crafting", RecipeKind.CRAFTING, "crafting.table",
                inputs, List.of(new OutputSpec(FURNACE, null, 1, 10_000, OutputRole.PRIMARY)),
                new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false), null, 0,
                Set.of());
    }

    /** A two-ingredient shapeless-style recipe without a stored layout (planks-like output x4). */
    static Recipe twoInputRecipe(RecipeId id, ItemKey a, ItemKey b, ItemKey output, int outputCount) {
        return new Recipe(id, "vanilla.crafting", RecipeKind.CRAFTING, "crafting.table",
                List.of(new Ingredient(List.of(a), List.of(), 1, IngredientUse.CONSUME, 10_000, 1, 0),
                        new Ingredient(List.of(b), List.of(), 1, IngredientUse.CONSUME, 10_000, 1, 0)),
                List.of(new OutputSpec(output, null, outputCount, 10_000, OutputRole.PRIMARY)),
                new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false), null, 0,
                Set.of());
    }

    static final class FakeRecipeSource implements Step1RecipeSource {
        final Map<RecipeId, Recipe> recipes = new LinkedHashMap<>();
        final Map<RecipeId, GridLayout> layouts = new LinkedHashMap<>();
        long revision = 1L;

        FakeRecipeSource() {
            addFurnace();
        }

        void addFurnace() {
            add(furnaceRecipe(), new GridLayout(FURNACE_RECIPE, 3, 3, List.of(0, 1, 2, 3, -1, 4, 5, 6, 7)));
        }

        void add(Recipe recipe, GridLayout layout) {
            recipes.put(recipe.id(), recipe);
            if (layout != null) layouts.put(recipe.id(), layout);
            revision++;
        }

        @Override
        public long revision() {
            return revision;
        }

        @Override
        public Optional<Recipe> recipe(RecipeId id) {
            return Optional.ofNullable(recipes.get(id));
        }

        @Override
        public List<Recipe> recipesProducing(ResourceKey output) {
            List<Recipe> out = new ArrayList<>();
            for (Recipe recipe : recipes.values()) {
                for (OutputSpec spec : recipe.outputs()) {
                    if (spec.item() != null && spec.item().equals(output)) out.add(recipe);
                }
            }
            return out;
        }

        @Override
        public Optional<GridLayout> layout(RecipeId id) {
            return Optional.ofNullable(layouts.get(id));
        }
    }

    static final class FakeStockSource implements Step1StockSource {
        final Map<ItemKey, Integer> player = new LinkedHashMap<>();
        final Map<ItemKey, Integer> storage = new LinkedHashMap<>();
        boolean known = true;
        long revision = 1L;
        String unknownReasonKey = "";

        void setPlayer(ItemKey key, int count) {
            if (count <= 0) player.remove(key);
            else player.put(key, count);
            revision++;
        }

        void setStorage(ItemKey key, int count) {
            if (count <= 0) storage.remove(key);
            else storage.put(key, count);
            revision++;
        }

        int playerCount(ItemKey key) {
            return player.getOrDefault(key, 0);
        }

        int storageCount(ItemKey key) {
            return storage.getOrDefault(key, 0);
        }

        void replacePlayer(Map<ItemKey, Integer> counts) {
            player.clear();
            for (Map.Entry<ItemKey, Integer> entry : counts.entrySet()) {
                if (entry.getValue() != null && entry.getValue() > 0) {
                    player.put(entry.getKey(), entry.getValue());
                }
            }
            revision++;
        }

        void bump() {
            revision++;
        }

        @Override
        public boolean known() {
            return known;
        }

        @Override
        public Map<ResourceKey, Integer> confirmedStock() {
            LinkedHashMap<ResourceKey, Integer> out = new LinkedHashMap<>();
            if (!known) return out;
            out.putAll(player);
            for (Map.Entry<ItemKey, Integer> entry : storage.entrySet()) {
                out.merge(entry.getKey(), entry.getValue(), Integer::sum);
            }
            return out;
        }

        @Override
        public Map<ResourceKey, Integer> playerStock() {
            if (!known) return Map.of();
            return new LinkedHashMap<>(player);
        }

        @Override
        public Map<ResourceKey, Integer> storageStock() {
            if (!known) return Map.of();
            return new LinkedHashMap<>(storage);
        }

        @Override
        public long stockRevision() {
            return revision;
        }

        @Override
        public Observation observation() {
            return new Observation(0L, 0L, "fake-stock", known ? Confidence.OBSERVED : Confidence.UNKNOWN);
        }

        @Override
        public String unknownReasonKey() {
            return unknownReasonKey;
        }
    }

    static final class FakeStationSource implements Step1StationSource {
        final List<Station> stations = new ArrayList<>();
        final List<StorageCatalogEntry> entries = new ArrayList<>();
        WorldPos tablePos = TABLE_POS;
        WorldPos chestPos = CHEST_POS;
        WorldPos playerFeet = START_FEET;
        List<StandingSpot> tableSpots = List.of(spot(TABLE_SPOT, BlockFace.NORTH));
        List<StandingSpot> chestSpots = List.of(spot(CHEST_SPOT, BlockFace.WEST));
        StorageRef chestRef = CHEST_REF;
        boolean available = true;
        boolean tableTargetResolvable = true;
        boolean chestTargetResolvable = true;
        long worldRevision = 1L;
        final List<String> statusCodes = new ArrayList<>();

        FakeStationSource() {
            stations.add(tableStation());
            // The informational player entry is present first, like W2's real catalog; fetch must skip it.
            entries.add(new StorageCatalogEntry(PLAYER_STORAGE_ID, "player.inventory", "player", "0",
                    5, 64, 5, true, OptionalInt.empty(), ""));
            entries.add(new StorageCatalogEntry(CHEST_ID, "vanilla.chest", "chest", "0",
                    chestPos.pos().x(), chestPos.pos().y(), chestPos.pos().z(), true,
                    OptionalInt.empty(), ""));
        }

        static StandingSpot spot(WorldPos feet, BlockFace facing) {
            return new StandingSpot(feet, facing, feet.pos().x() + 0.5, feet.pos().y() + 1.0,
                    feet.pos().z() + 0.5, 4.0, 1.0);
        }

        Station tableStation() {
            MachineSpec spec = new MachineSpec("crafting.table", "crafting.table",
                    Set.of(RecipeKind.CRAFTING), 0, 0, false, false, 0, 0, 0, 0, 0, 0);
            MachineCapability capability = new MachineCapability(0, 0, false, Set.of(), 0, 0, 0, 0, 0,
                    false, Set.of("crafting.table"), Evidence.CONFIRMED);
            Observation observation = new Observation(0L, worldRevision, "fake-station", Confidence.OBSERVED);
            return new Station(new StationId("station:crafting-table:0"), tablePos, spec, capability,
                    TriState.NO, TriState.NO, false, Set.of(), observation);
        }

        void removeTable() {
            stations.clear();
        }

        void restoreTable() {
            if (stations.isEmpty()) stations.add(tableStation());
        }

        void setPlayerFeet(WorldPos feet) {
            this.playerFeet = feet;
        }

        @Override
        public Optional<Snapshot> snapshot() {
            if (!available) return Optional.empty();
            return Optional.of(new Snapshot(worldRevision, 0L,
                    new Observation(0L, worldRevision, "fake-station", Confidence.OBSERVED),
                    stations, entries, true, statusCodes));
        }

        InteractionTarget tableTarget() {
            return new InteractionTarget(tablePos, BlockFace.UP, "vanilla.crafting_table", Set.of(), 4500L);
        }

        InteractionTarget chestTarget() {
            return new InteractionTarget(chestPos, BlockFace.UP, "vanilla.chest", Set.of(), 4500L);
        }

        @Override
        public Optional<InteractionTarget> targetFor(StorageRef ref) {
            if (!chestTargetResolvable || ref == null || !chestRef.id().equals(ref.id())) {
                return Optional.empty();
            }
            return Optional.of(chestTarget());
        }

        @Override
        public Optional<InteractionTarget> targetFor(Station station) {
            if (!tableTargetResolvable || station == null || !station.pos().equals(tablePos)) {
                return Optional.empty();
            }
            return Optional.of(tableTarget());
        }

        @Override
        public List<StandingSpot> standingSpots(InteractionTarget target) {
            if (target == null) return List.of();
            if (target.pos().equals(tablePos)) return tableSpots;
            if (target.pos().equals(chestPos)) return chestSpots;
            return List.of();
        }

        @Override
        public Optional<WorldSnapshot> worldSnapshot() {
            if (!available) return Optional.empty();
            Observation observation = new Observation(0L, worldRevision, "fake-station", Confidence.OBSERVED);
            PlayerView player = new PlayerView(playerFeet, playerFeet, BlockFace.NORTH, true, false, 0L);
            return Optional.of(new WorldSnapshot(worldRevision, 0, 0L, observation, player,
                    List.of(), List.of()));
        }

        @Override
        public Optional<WorldPos> playerFeet() {
            return available ? Optional.of(playerFeet) : Optional.empty();
        }

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public List<String> statusCodes() {
            return List.copyOf(statusCodes);
        }
    }

    // ------------------------------------------------------------------
    // automation.fetch handler double: decodes the real FlowArgs grammar and moves stock.

    static final class FakeFetchHandler implements InstructionHandler {
        static final String KIND = FlowKind.FETCH.instructionKind();

        final FakeStockSource stock;
        FakeWorkbenchPort workbench;
        int delayTicks = 1;
        InstructionStatus forcedOutcome = InstructionStatus.COMPLETED;
        String forcedCode = "";
        String forcedMessage = "rts.automation.storage.flow.result.failed";
        boolean partialOnCancel;
        final List<FlowRequest> requests = new ArrayList<>();

        FakeFetchHandler(FakeStockSource stock) {
            this.stock = Objects.requireNonNull(stock, "stock");
        }

        @Override
        public String kind() {
            return KIND;
        }

        @Override
        public InstructionResult begin(InstructionContext c, Instruction i) {
            FlowRequest request;
            try {
                request = FlowArgs.decode(i.args());
                if (request.kind() != FlowKind.FETCH || request.sources().size() != 1) {
                    throw new IllegalArgumentException("bad fetch request");
                }
            } catch (RuntimeException invalid) {
                return failed(c, "RTS-RES-007", "rts.automation.storage.flow.result.failed", "invalid-args");
            }
            requests.add(request);
            String problem = problem(request);
            if ("stock".equals(problem)) {
                return failed(c, "RTS-RES-002", "rts.automation.storage.flow.result.failed",
                        "insufficient-stock");
            }
            if ("room".equals(problem)) {
                return failed(c, "RTS-RES-016", "rts.automation.storage.flow.result.failed",
                        "no-inventory-room");
            }
            c.state(new Session(request, c.tick()));
            return InstructionResult.running(c.instructionId(), "rts.automation.storage.flow.result.running",
                    c.tick());
        }

        @Override
        public InstructionResult tick(InstructionContext c) {
            Session session = c.state(Session.class);
            if (session == null) {
                return failed(c, "RTS-RES-017", "rts.automation.storage.flow.result.failed", "no-session");
            }
            if (c.cancelRequested()) {
                if (partialOnCancel) {
                    for (ResourceAmount item : session.request.items()) {
                        move(item.key(), (int) Math.max(0, item.amount() / 2));
                    }
                    return InstructionResult.terminal(c.instructionId(), InstructionStatus.PARTIAL,
                            "RTS-RES-012", "rts.automation.storage.flow.result.partial",
                            Map.of("flow", "partial"), c.tick());
                }
                return InstructionResult.terminal(c.instructionId(), InstructionStatus.CANCELLED, "",
                        "", Map.of("flow", "cancelled"), c.tick());
            }
            if (c.tick() - session.beginTick < delayTicks) {
                return InstructionResult.running(c.instructionId(), "rts.automation.storage.flow.result.running",
                        c.tick());
            }
            if (forcedOutcome != InstructionStatus.COMPLETED) {
                if (forcedOutcome == InstructionStatus.UNCERTAIN) {
                    return InstructionResult.terminal(c.instructionId(), InstructionStatus.UNCERTAIN,
                            "RTS-RES-017", "rts.automation.storage.flow.result.uncertain",
                            Map.of("flow", "uncertain"), c.tick());
                }
                if (forcedOutcome == InstructionStatus.PARTIAL) {
                    return InstructionResult.terminal(c.instructionId(), InstructionStatus.PARTIAL,
                            "RTS-RES-012", "rts.automation.storage.flow.result.partial",
                            Map.of("flow", "partial"), c.tick());
                }
                String code = forcedCode.isEmpty() ? "RTS-RES-017" : forcedCode;
                return InstructionResult.terminal(c.instructionId(), InstructionStatus.FAILED, code,
                        forcedMessage, Map.of("flow", "failed"), c.tick());
            }
            String problem = problem(session.request);
            if ("stock".equals(problem)) {
                return failed(c, "RTS-RES-002", "rts.automation.storage.flow.result.failed",
                        "insufficient-stock");
            }
            if ("room".equals(problem)) {
                return failed(c, "RTS-RES-016", "rts.automation.storage.flow.result.failed",
                        "no-inventory-room");
            }
            for (ResourceAmount item : session.request.items()) {
                move(item.key(), (int) item.amount());
            }
            return InstructionResult.terminal(c.instructionId(), InstructionStatus.COMPLETED, "",
                    "rts.automation.storage.flow.result.completed", Map.of("flow", "completed"), c.tick());
        }

        @Override
        public InstructionResult reconcile(InstructionContext c, Instruction i) {
            return InstructionResult.terminal(c.instructionId(), InstructionStatus.COMPLETED, "",
                    "rts.automation.storage.flow.result.completed", Map.of("reconcile", "position-only"),
                    c.tick());
        }

        private String problem(FlowRequest request) {
            for (ResourceAmount item : request.items()) {
                if (item.key() instanceof ItemKey key) {
                    if (stock.storageCount(key) < item.amount()) return "stock";
                    if (workbench != null && !workbench.canAddPlayer(key, (int) item.amount())) {
                        return "room";
                    }
                }
            }
            return "";
        }

        private void move(ResourceKey resource, int amount) {
            if (!(resource instanceof ItemKey key) || amount <= 0) return;
            int have = stock.storageCount(key);
            int moved = Math.min(have, amount);
            if (moved <= 0) return;
            if (workbench != null && !workbench.addPlayer(key, moved)) return;
            stock.setStorage(key, have - moved);
            stock.setPlayer(key, stock.playerCount(key) + moved);
        }

        private InstructionResult failed(InstructionContext c, String code, String message, String reason) {
            return InstructionResult.terminal(c.instructionId(), InstructionStatus.FAILED, code, message,
                    Map.of("reason", reason), c.tick());
        }

        private record Session(FlowRequest request, long beginTick) {
        }
    }

    // ------------------------------------------------------------------
    // Navigation double: arrives at the target's first standing spot after N ticks.

    static final class FakeNavigationService implements NavigationService {
        final FakeStationSource stations;
        int ticksToArrive = 2;
        boolean failPlan;
        boolean failStart;
        NavigationStatus endStatus = NavigationStatus.AT_STANDING;
        final List<NavigationRequest> requests = new ArrayList<>();
        int starts;
        int cancels;
        private long pathSeq;

        FakeNavigationService(FakeStationSource stations) {
            this.stations = Objects.requireNonNull(stations, "stations");
        }

        @Override
        public Path plan(NavigationRequest request) {
            requests.add(request);
            List<StandingSpot> spots = stations.standingSpots(request.target());
            Observation observation = new Observation(0L, request.snapshot().revision(), "fake-nav",
                    Confidence.OBSERVED);
            if (failPlan || spots.isEmpty()) {
                return new Path("fake-path-" + (++pathSeq), 0L, request.snapshot().revision(),
                        NavigationStatus.FAILED, List.of(), null, request.target(), observation,
                        "RTS-NAV-001");
            }
            return new Path("fake-path-" + (++pathSeq), 0L, request.snapshot().revision(),
                    NavigationStatus.PLANNED, List.of(), spots.get(0), request.target(), observation, "");
        }

        @Override
        public NavigationHandle start(NavigationRequest request, Path path) {
            if (failStart) return null;
            starts++;
            return new Handle(request, path);
        }

        @Override
        public void cancel(String requestId) {
            cancels++;
        }

        private final class Handle implements NavigationHandle {
            private final NavigationRequest request;
            private final Path path;
            private int ticks;
            private NavigationStatus status = NavigationStatus.MOVING;

            Handle(NavigationRequest request, Path path) {
                this.request = request;
                this.path = path;
            }

            @Override
            public String requestId() {
                return request.requestId();
            }

            @Override
            public NavigationStatus status() {
                return status;
            }

            @Override
            public void tick() {
                if (status != NavigationStatus.MOVING) return;
                ticks++;
                if (ticks < ticksToArrive) return;
                if (endStatus == NavigationStatus.AT_STANDING && path.standingSpot() != null) {
                    stations.setPlayerFeet(path.standingSpot().feet());
                }
                status = endStatus;
            }

            @Override
            public void cancel() {
                cancels++;
                if (status == NavigationStatus.MOVING || status == NavigationStatus.PLANNED) {
                    status = NavigationStatus.CANCELLED;
                }
            }

            @Override
            public Path currentPath() {
                return path;
            }
        }
    }
}
