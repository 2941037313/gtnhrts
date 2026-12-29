package com.gtnhrts.rts.step1.storage;

import com.gtnhrts.rts.api.core.CommandContext;
import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.interact.ClickKind;
import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickStatus;
import com.gtnhrts.rts.api.interact.CursorView;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.interact.SlotRole;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.interact.WindowSlot;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageProvider;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageService;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.automation.interact.window.StorageWindowDirectory;
import com.gtnhrts.rts.automation.interact.window.WindowExecutor;
import com.gtnhrts.rts.automation.interact.window.WindowExecutorPolicy;
import com.gtnhrts.rts.automation.interact.window.WindowGameBridge;
import com.gtnhrts.rts.automation.step1.contract.Step1StationSource;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageCodes;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageCommands;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageService;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageWiring;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaKind;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaSlotLayouts;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaStorageIds;
import com.gtnhrts.rts.core.action.InstructionExecutor;
import com.gtnhrts.rts.core.action.InstructionHandlerRegistry;
import com.gtnhrts.rts.core.action.IntentLog;
import com.gtnhrts.rts.core.action.IntentRecord;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.core.command.CommandBusImpl;
import com.gtnhrts.rts.core.command.CommandLog;
import com.gtnhrts.rts.core.command.CommandRegistry;
import com.gtnhrts.rts.core.command.CommandRegistryImpl;
import com.gtnhrts.rts.core.control.ControlStateMachine;
import com.gtnhrts.rts.core.ledger.LedgerLog;
import com.gtnhrts.rts.core.ledger.ReservationLedgerImpl;
import com.gtnhrts.rts.core.runtime.Clock;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.Ticker;
import com.gtnhrts.rts.core.sched.SchedulerConfig;
import com.gtnhrts.rts.core.sched.TaskRuntimeScheduleAdapter;
import com.gtnhrts.rts.core.sched.TaskScheduler;
import com.gtnhrts.rts.core.task.model.TaskDocument;
import com.gtnhrts.rts.core.task.model.TaskIdSource;
import com.gtnhrts.rts.core.task.store.TaskKindRegistry;
import com.gtnhrts.rts.core.task.store.TaskServiceImpl;
import com.gtnhrts.rts.core.task.store.TaskStorePort;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Headless W3 wiring harness: real WindowExecutor + real TaskServiceImpl/TaskScheduler/
 * InstructionExecutor + real StorageFlowWiring + real ReservationLedgerImpl, over a fake
 * WindowGameBridge that models chest/player/cursor cells and applies accepted clicks. No Minecraft
 * ItemStack/Inventory classes are touched (r2Test cannot initialise them).
 */
final class Step1StorageHarness {
    static final UUID PLAYER_UUID = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    static final ScopeId SCOPE = ScopeId.solo("w3-test").player(PLAYER_UUID);
    static final String SCOPE_KEY = "w3testscope";
    static final ModuleId OWNER = new ModuleId("automation");
    static final long WORLD_REVISION = 1L;
    static final String CHEST_ID_0 = VanillaStorageIds.encodeBlock(SCOPE_KEY, VanillaKind.CHEST, 0, 10, 64, 20).value();
    static final String CHEST_ID_1 = VanillaStorageIds.encodeBlock(SCOPE_KEY, VanillaKind.CHEST, 0, 12, 64, 20).value();

    static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "");
    static final ItemKey COBBLE = ItemKey.of("minecraft:cobblestone", 0, "");
    static final ItemKey DIRT = ItemKey.of("minecraft:dirt", 0, "");
    static final ItemKey WOOL_PLAIN = ItemKey.of("minecraft:wool", 0, "");
    static final ItemKey WOOL_NBT = ItemKey.of("minecraft:wool", 0, "tag:0:0:1:1:x:1:0:4:test:0");

    static final RtsServices SERVICES = new RtsServices() {
        @Override public <T> Optional<T> find(Class<T> type) { return Optional.empty(); }
        @Override public <T> T require(Class<T> type) { throw new IllegalStateException("missing " + type); }
        @Override public boolean has(Class<?> type) { return false; }
    };

    static final class Cell {
        ItemKey key;
        int count;

        void set(ItemKey key, int count) {
            this.key = key;
            this.count = count;
        }

        String token() {
            return key == null || count <= 0 ? "" : key.canonical();
        }

        void clear() {
            key = null;
            count = 0;
        }
    }

    static final class Cursor {
        ItemKey key;
        int count;

        CursorView view() {
            return new CursorView(key == null || count <= 0 ? "" : key.canonical(), count);
        }

        void set(ItemKey key, int count) {
            this.key = key;
            this.count = count;
        }

        void clear() {
            key = null;
            count = 0;
        }
    }

    static final class ChestModel {
        final VanillaKind kind;
        final Cell[] container;

        ChestModel(VanillaKind kind) {
            this.kind = kind;
            this.container = new Cell[kind.storageSlots()];
            for (int i = 0; i < container.length; i++) container[i] = new Cell();
        }
    }

    static final class FakeBridge implements WindowGameBridge {
        final Supplier<Long> tick;
        final Cell[] player = new Cell[36];
        final Map<WorldPos, ChestModel> chests = new LinkedHashMap<>();
        final Set<WorldPos> unopenable = new java.util.HashSet<>();
        final Map<String, ClickOutcome> outcomes = new LinkedHashMap<>();
        final List<ClickOp> ops = new ArrayList<>();
        final Cursor cursor = new Cursor();
        String clickMode = "accept"; // accept | reject | timeout
        int loseAfterClicks = -1;
        boolean confirmOnOpen = true;
        boolean windowLost;
        boolean owned;
        int sentOps;
        int activations;
        int closedCount;
        int windowId = 7;
        final List<String> trace = new ArrayList<>();
        WorldPos activePos;
        long activeSeq;
        String activeType;
        int activeSlotCount;
        int activeContainerSlots;
        String activeDigest;

        FakeBridge(Supplier<Long> tick) {
            this.tick = tick;
            for (int i = 0; i < player.length; i++) player[i] = new Cell();
        }

        ChestModel chest(WorldPos pos, VanillaKind kind) {
            ChestModel model = new ChestModel(kind);
            chests.put(pos, model);
            return model;
        }

        Cell[] playerCells() {
            return player;
        }

        private static VanillaKind kindFor(String type) {
            for (VanillaKind kind : VanillaKind.values()) {
                if (kind != VanillaKind.PLAYER && kind.containerType().equals(type)) return kind;
            }
            return null;
        }

        private ChestModel activeModel() {
            return activePos == null ? null : chests.get(activePos);
        }

        @Override
        public Optional<TargetFacts> inspectTarget(InteractionTarget target) {
            if (target == null || !chests.containsKey(target.pos()) || unopenable.contains(target.pos())) {
                return Optional.empty();
            }
            return Optional.of(new TargetFacts(true, target.expectedType(), 800L));
        }

        @Override
        public String layoutDigestFor(InteractionTarget target) {
            VanillaKind kind = kindFor(target.expectedType());
            return kind == null ? "layout-fake" : VanillaSlotLayouts.expectedLayoutDigest(kind);
        }

        @Override
        public void activate(InteractionTarget target, long openSeq) {
            activations++;
            ChestModel model = chests.get(target.pos());
            if (model == null) {
                owned = false;
                activePos = null;
                return;
            }
            VanillaKind kind = model.kind;
            activePos = target.pos();
            activeSeq = openSeq;
            activeType = target.expectedType();
            activeSlotCount = kind.windowSlots();
            activeContainerSlots = kind.storageSlots();
            activeDigest = VanillaSlotLayouts.expectedLayoutDigest(kind);
            windowLost = false;
            owned = confirmOnOpen;
        }

        @Override
        public WindowSnapshot readSnapshot(InteractionTarget target, long openSeq) {
            long now = Math.max(0L, tick.get());
            ChestModel model = activeModel();
            boolean visible = owned && !windowLost && model != null;
            List<WindowSlot> slots = new ArrayList<>();
            if (model != null) {
                for (int i = 0; i < activeContainerSlots; i++) {
                    Cell cell = model.container[i];
                    SlotRole role = model.kind == VanillaKind.FURNACE && i == 2 ? SlotRole.OUTPUT : SlotRole.NORMAL;
                    slots.add(new WindowSlot(i, role, cell.token(), cell.count, VanillaSlotLayouts.ITEM_CAPACITY));
                }
                for (int i = 0; i < 36; i++) {
                    Cell cell = player[i];
                    SlotRole role = i < 27 ? SlotRole.PLAYER : SlotRole.HOTBAR;
                    slots.add(new WindowSlot(activeContainerSlots + i, role, cell.token(), cell.count,
                            VanillaSlotLayouts.ITEM_CAPACITY));
                }
            }
            WindowIdentity identity = visible
                    ? new WindowIdentity(target.pos(), target.expectedType(), windowId, activeSeq,
                    activeSlotCount, activeDigest)
                    : new WindowIdentity(target.pos(), target.expectedType(), 0, 0, 0, "");
            return new WindowSnapshot(identity, slots, cursor.view(), visible,
                    new Observation(now, WORLD_REVISION, "fake-bridge",
                            visible ? com.gtnhrts.rts.api.world.Confidence.OBSERVED
                                    : com.gtnhrts.rts.api.world.Confidence.UNKNOWN));
        }

        private Cell cellAt(int windowSlot) {
            ChestModel model = activeModel();
            if (model == null) return null;
            if (windowSlot >= 0 && windowSlot < activeContainerSlots) return model.container[windowSlot];
            int playerIndex = windowSlot - activeContainerSlots;
            if (playerIndex >= 0 && playerIndex < 36) return player[playerIndex];
            return null;
        }

        @Override
        public void sendClick(ClickOp op) {
            sentOps++;
            ops.add(op);
            trace.add("click#" + sentOps + " " + op.kind() + " slot=" + op.slot() + " btn=" + op.button()
                    + " exp=" + op.expectedCount() + "/" + op.expectedItemToken()
                    + " cursor=" + cursor.count + ":" + (cursor.key == null ? "" : cursor.key.canonical()));
            if ("timeout".equals(clickMode)) return; // no observed outcome; the executor settles TIMEOUT by tick
            if ("reject".equals(clickMode)) {
                outcomes.put(op.opId(), new ClickOutcome(ClickStatus.REJECTED, 0));
                return;
            }
            int moved = applyClick(op);
            trace.add("  moved=" + moved + " cursor=" + cursor.count + ":" + (cursor.key == null ? "" : cursor.key.canonical()));
            outcomes.put(op.opId(), moved > 0 ? new ClickOutcome(ClickStatus.ACCEPTED, moved)
                    : new ClickOutcome(ClickStatus.REJECTED, 0));
            if (loseAfterClicks > 0 && sentOps >= loseAfterClicks) windowLost = true;
        }

        /** Real click semantics on the fake cell model; updates only cells/cursor the click touches. */
        private int applyClick(ClickOp op) {
            Cell cell = cellAt(op.slot());
            if (cell == null) return 0;
            String expected = op.expectedItemToken() == null ? "" : op.expectedItemToken();
            if (op.kind() == ClickKind.PICKUP) {
                if (cursor.count > 0 || cell.count <= 0 || cell.key == null) return 0;
                if (!expected.isEmpty() && !expected.equals(cell.key.canonical())) return 0;
                int take;
                if (op.button() == 1) {
                    take = (cell.count + 1) / 2;
                    if (op.expectedCount() > 0 && op.expectedCount() != take) take = Math.min(take, op.expectedCount());
                } else {
                    take = cell.count;
                }
                if (take <= 0) return 0;
                cursor.set(cell.key, take);
                cell.count -= take;
                if (cell.count <= 0) cell.clear();
                return take;
            }
            if (op.kind() == ClickKind.PLACE) {
                if (cursor.count <= 0 || cursor.key == null) return 0;
                if (cell.count > 0 && !cursor.key.equals(cell.key)) return 0;
                int space = VanillaSlotLayouts.ITEM_CAPACITY - cell.count;
                if (space <= 0) return 0;
                int add = op.button() == 1 ? Math.min(1, Math.min(space, cursor.count))
                        : Math.min(space, cursor.count);
                if (add <= 0) return 0;
                cell.key = cursor.key;
                cell.count += add;
                cursor.count -= add;
                if (cursor.count <= 0) cursor.clear();
                return add;
            }
            return 0;
        }

        @Override
        public Optional<ClickOutcome> clickOutcome(ClickOp op) {
            return Optional.ofNullable(outcomes.remove(op.opId()));
        }

        @Override
        public boolean windowOwnedBy(WindowIdentity identity) {
            return owned && !windowLost && identity != null && identity.windowId() == windowId
                    && identity.openSeq() == activeSeq && activePos != null;
        }

        @Override
        public void closeOwnedWindow(WindowIdentity identity) {
            closedCount++;
            owned = false;
        }

        List<ClickOp> ops() {
            return ops;
        }
    }

    static final class FakeStationSource implements Step1StationSource {
        final Map<String, StorageCatalogEntry> entries = new LinkedHashMap<>();
        final Map<String, InteractionTarget> targets = new LinkedHashMap<>();
        boolean available = true;
        boolean complete = true;
        long worldRevision = WORLD_REVISION;
        long tick;
        List<String> statusCodes = List.of();
        WorldPos feet = new WorldPos(0, new BlockPos(0, 64, 0));

        void addContainer(String storageId, VanillaKind kind, WorldPos pos, boolean reachable) {
            entries.put(storageId, new StorageCatalogEntry(storageId, kind.providerId(), kind.containerType(),
                    "0", pos.pos().x(), pos.pos().y(), pos.pos().z(), reachable, OptionalInt.empty(),
                    reachable ? "" : "RTS-WORLD-003"));
            if (reachable) {
                targets.put(storageId, new InteractionTarget(pos, BlockFace.NORTH, kind.containerType(),
                        Set.of(), 4500L));
            }
        }

        void hideTarget(String storageId) {
            targets.remove(storageId);
        }

        @Override
        public Optional<Snapshot> snapshot() {
            if (!available) return Optional.empty();
            return Optional.of(new Snapshot(worldRevision, tick,
                    new Observation(tick, worldRevision, "fake-world",
                            com.gtnhrts.rts.api.world.Confidence.OBSERVED),
                    List.of(), new ArrayList<>(entries.values()), complete, statusCodes));
        }

        @Override
        public Optional<InteractionTarget> targetFor(StorageRef ref) {
            return ref == null ? Optional.empty() : Optional.ofNullable(targets.get(ref.id().value()));
        }

        @Override
        public Optional<InteractionTarget> targetFor(com.gtnhrts.rts.api.machine.Station station) {
            return Optional.empty();
        }

        @Override
        public List<com.gtnhrts.rts.api.nav.StandingSpot> standingSpots(InteractionTarget target) {
            return List.of();
        }

        @Override
        public Optional<WorldSnapshot> worldSnapshot() {
            return Optional.empty();
        }

        @Override
        public Optional<WorldPos> playerFeet() {
            return Optional.of(feet);
        }

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public List<String> statusCodes() {
            return statusCodes;
        }
    }

    static final class FakeWorld implements WorldQuery {
        long revision;
        long tick;

        FakeWorld(long revision) {
            this.revision = revision;
        }

        @Override
        public WorldSnapshot snapshot(ViewScope scope) {
            return null;
        }

        @Override
        public long revision() {
            return revision;
        }
    }

    static final class FakeStorage implements StorageService {
        final FakeBridge bridge;
        final StorageRef playerRef;
        final Map<String, StorageRef> containers = new LinkedHashMap<>();
        final Map<String, WorldPos> positions = new LinkedHashMap<>();
        boolean playerReadable = true;
        boolean containerReadable = true;
        final Map<String, Map<ItemKey, Integer>> rawOverride = new LinkedHashMap<>();
        long revision;

        FakeStorage(FakeBridge bridge, StorageRef playerRef) {
            this.bridge = bridge;
            this.playerRef = playerRef;
        }

        void add(String storageId, VanillaKind kind, WorldPos pos) {
            containers.put(storageId, new StorageRef(new StorageId(storageId), kind.providerId()));
            positions.put(storageId, pos);
        }

        @Override
        public StorageSnapshot snapshot(StorageRef ref) {
            Objects.requireNonNull(ref, "ref");
            long now = Math.max(0L, bridge.tick.get());
            revision++;
            if (ref.id().equals(playerRef.id())) {
                if (!playerReadable) {
                    return new StorageSnapshot(ref.id(), now, revision, Source.PLAYER_INVENTORY,
                            Confidence.UNKNOWN, List.of(), List.of("RTS-RES-001"));
                }
                List<StorageEntry> entries = new ArrayList<>();
                for (int i = 0; i < 36; i++) {
                    Cell cell = bridge.player[i];
                    if (cell.count > 0 && cell.key != null) {
                        entries.add(new StorageEntry(new SlotRef(ref.id(), i), cell.key, cell.count, Unit.COUNT,
                                VanillaSlotLayouts.ITEM_CAPACITY, Confidence.OBSERVED, now));
                    }
                }
                return new StorageSnapshot(ref.id(), now, revision, Source.PLAYER_INVENTORY,
                        Confidence.OBSERVED, entries, List.of());
            }
            StorageRef known = containers.get(ref.id().value());
            if (known == null || !known.providerId().equals(ref.providerId())) {
                return new StorageSnapshot(ref.id(), now, revision, Source.CONTAINER, Confidence.UNKNOWN,
                        List.of(), List.of("RTS-RES-003"));
            }
            if (!containerReadable) {
                return new StorageSnapshot(ref.id(), now, revision, Source.CONTAINER, Confidence.UNKNOWN,
                        List.of(), List.of("RTS-RES-001"));
            }
            List<StorageEntry> entries = new ArrayList<>();
            Map<ItemKey, Integer> override = rawOverride.get(ref.id().value());
            if (override != null) {
                int slot = 0;
                for (Map.Entry<ItemKey, Integer> entry : override.entrySet()) {
                    entries.add(new StorageEntry(new SlotRef(ref.id(), slot++), entry.getKey(), entry.getValue(),
                            Unit.COUNT, VanillaSlotLayouts.ITEM_CAPACITY, Confidence.OBSERVED, now));
                }
            } else {
                WorldPos pos = positions.get(ref.id().value());
                ChestModel model = pos == null ? null : bridge.chests.get(pos);
                if (model == null) {
                    return new StorageSnapshot(ref.id(), now, revision, Source.CONTAINER, Confidence.UNKNOWN,
                            List.of(), List.of("RTS-RES-003"));
                }
                for (int i = 0; i < model.container.length; i++) {
                    Cell cell = model.container[i];
                    if (cell.count > 0 && cell.key != null) {
                        entries.add(new StorageEntry(new SlotRef(ref.id(), i), cell.key, cell.count, Unit.COUNT,
                                VanillaSlotLayouts.ITEM_CAPACITY, Confidence.OBSERVED, now));
                    }
                }
            }
            return new StorageSnapshot(ref.id(), now, revision, Source.CONTAINER, Confidence.OBSERVED,
                    entries, List.of());
        }

        @Override
        public Optional<StorageSnapshot> cached(StorageId id) {
            return Optional.empty();
        }

        @Override
        public StorageProvider providerFor(StorageId id) {
            return null;
        }

        @Override
        public List<StorageRef> knownStorages() {
            List<StorageRef> known = new ArrayList<>();
            known.add(playerRef);
            known.addAll(containers.values());
            return List.copyOf(known);
        }
    }

    static final class ManualTicker implements Ticker {
        private long tick;

        ManualTicker(long tick) {
            this.tick = tick;
        }

        @Override
        public long tick() {
            return tick;
        }

        void set(long tick) {
            this.tick = tick;
        }
    }

    static final class SimpleMainThread implements MainThread {
        @Override
        public boolean isMainThread() {
            return true;
        }

        @Override
        public void execute(Runnable task) {
            task.run();
        }
    }

    static final class FixedClock implements Clock {
        @Override
        public long epochMillis() {
            return 1_700_000_000_000L;
        }

        @Override
        public long monotonicNanos() {
            return 1_000_000L;
        }
    }

    static final class MemoryIntentLog implements IntentLog {
        final List<IntentRecord> records = new ArrayList<>();

        @Override
        public IntentRecord append(IntentRecord record) {
            long seq = record.seq() == 0 ? records.size() + 1L : record.seq();
            IntentRecord assigned = new IntentRecord(record.formatVersion(), seq, record.kind(),
                    record.instructionId(), record.taskId(), record.taskRevision(), record.handlerKind(),
                    record.args(), record.policy(), record.status(), record.code(), record.messageKey(),
                    record.evidence(), record.observedAtTick(), record.recordedAtTick());
            records.add(assigned);
            return assigned;
        }

        @Override
        public List<IntentRecord> replay() {
            return List.copyOf(records);
        }
    }

    static final class MemoryCommandLog implements CommandLog {
        final Map<ScopeId, List<String>> lines = new LinkedHashMap<>();

        @Override
        public void append(ScopeId scope, String line) {
            lines.computeIfAbsent(scope, key -> new ArrayList<>()).add(line);
        }

        @Override
        public List<String> replay(ScopeId scope) {
            return List.copyOf(lines.getOrDefault(scope, List.of()));
        }
    }

    static final class FakeTaskStore implements TaskStorePort {
        TaskDocument storedDoc;
        String checksum;
        int saveCalls;

        @Override
        public Optional<StoredTasks> load() {
            return storedDoc == null ? Optional.empty() : Optional.of(new StoredTasks(storedDoc, checksum));
        }

        @Override
        public String save(TaskDocument document, String expectedChecksum) {
            saveCalls++;
            if (!Objects.equals(expectedChecksum, checksum)) {
                throw new com.gtnhrts.rts.api.data.DataStoreException("RTS-DATA-005",
                        "rts.core.data.diag.conflict");
            }
            storedDoc = document;
            checksum = "sha256:fake-" + saveCalls;
            return checksum;
        }
    }

    // ------------------------------------------------------------------ harness

    final FakeBridge bridge;
    final FakeStationSource stations = new FakeStationSource();
    final FakeStorage fakeStorage;
    final FakeWorld world = new FakeWorld(WORLD_REVISION);
    final ManualTicker ticker = new ManualTicker(0L);
    final ControlStateMachine control = new ControlStateMachine(WORLD_REVISION);
    final SimpleMainThread mainThread = new SimpleMainThread();
    /** Monotonic runtime clock for the scheduler. */
    final FixedClock clock = new FixedClock();
    /** Wall clock for TaskService/ledger/command bus (they take java.time.Clock). */
    final java.time.Clock wallClock = java.time.Clock.fixed(
            java.time.Instant.ofEpochMilli(1_700_000_000_000L), java.time.ZoneOffset.UTC);
    final List<DiagnosticEvent> events = new ArrayList<>();
    final DiagnosticSink sink = events::add;
    final AtomicReference<Step1StorageService> sessionRef = new AtomicReference<>();
    final WindowExecutor windows;
    final Step1StorageService service;
    final ReservationLedgerImpl ledger;
    final TaskServiceImpl tasks;
    final TaskScheduler scheduler;
    final InstructionExecutor executor;
    final MemoryIntentLog intentLog = new MemoryIntentLog();
    final CommandRegistry registry;
    final CommandBus bus;
    final Step1StorageCommands commands;
    final StorageRef playerRef;
    final List<StorageRef> chestRefs = new ArrayList<>();
    private final AtomicLong commandSeq = new AtomicLong();

    Step1StorageHarness(VanillaKind... kinds) {
        VanillaKind[] actual = kinds == null || kinds.length == 0 ? new VanillaKind[] {VanillaKind.CHEST} : kinds;
        bridge = new FakeBridge(ticker::tick);
        playerRef = new StorageRef(VanillaStorageIds.encodePlayer(SCOPE_KEY, PLAYER_UUID),
                VanillaKind.PLAYER.providerId());
        fakeStorage = new FakeStorage(bridge, playerRef);
        fakeStorage.add(playerRef.id().value(), VanillaKind.PLAYER, new WorldPos(0, new BlockPos(0, 64, 0)));
        for (int i = 0; i < actual.length; i++) {
            VanillaKind kind = actual[i];
            WorldPos pos = chestPos(i);
            bridge.chest(pos, kind);
            StorageId id = VanillaStorageIds.encodeBlock(SCOPE_KEY, kind, 0, pos.pos().x(), pos.pos().y(), pos.pos().z());
            stations.addContainer(id.value(), kind, pos, true);
            fakeStorage.add(id.value(), kind, pos);
            chestRefs.add(new StorageRef(id, kind.providerId()));
        }
        StorageWindowDirectory directory = ref -> stations.targetFor(ref);
        windows = new WindowExecutor(WindowExecutorPolicy.defaults(), bridge, directory, control, ticker, world);

        TaskKindRegistry drivers = new TaskKindRegistry();
        Step1StorageWiring.registerDrivers(drivers, sessionRef::get);
        TaskIdSource ids = () -> TaskId.of(new UUID(0L, 1000L + commandSeq.incrementAndGet() * 7L));
        tasks = new TaskServiceImpl(SCOPE, new FakeTaskStore(), ticker, mainThread, wallClock, sink, ids,
                drivers, SERVICES);
        ledger = Step1StorageService.ledger(SCOPE, tasks, new LedgerLog() {
            private final Map<ScopeId, List<String>> lines = new LinkedHashMap<>();
            @Override public void append(ScopeId scope, String line) {
                lines.computeIfAbsent(scope, key -> new ArrayList<>()).add(line);
            }
            @Override public List<String> replay(ScopeId scope) {
                return List.copyOf(lines.getOrDefault(scope, List.of()));
            }
        }, sink, wallClock);
        StorageService observing = Step1StorageService.observing(fakeStorage, ledger);
        service = new Step1StorageService(new Step1StorageService.Deps(stations, observing, ledger, windows,
                SERVICES, control, ticker, sink, wallClock, playerRef, null, SCOPE_KEY));
        sessionRef.set(service);

        InstructionHandlerRegistry handlers = new InstructionHandlerRegistry();
        Step1StorageWiring.registerFlowHandlers(handlers, sessionRef::get);
        executor = new InstructionExecutor(handlers, intentLog, SERVICES, sink);
        TaskRuntimeScheduleAdapter adapter = new TaskRuntimeScheduleAdapter(tasks);
        scheduler = new TaskScheduler(SchedulerConfig.standard(), clock, adapter, control, executor,
                () -> true, sink);

        registry = new CommandRegistryImpl(sink);
        commands = Step1StorageCommands.register(registry, OWNER, sessionRef::get, tasks);
        bus = new CommandBusImpl(SCOPE, registry, new MemoryCommandLog(), sink, mainThread, ticker, wallClock,
                "w3-test");
    }

    static WorldPos chestPos(int index) {
        return new WorldPos(0, new BlockPos(10 + index * 2, 64, 20));
    }

    StorageRef chestRef(int index) {
        return chestRefs.get(index);
    }

    String chestId(int index) {
        return chestRefs.get(index).id().value();
    }

    ChestModel chest(int index) {
        return bridge.chests.get(chestPos(index));
    }

    Cell[] chestCells(int index) {
        return chest(index).container;
    }

    Cell[] playerCells() {
        return bridge.player;
    }

    void chestPut(int index, int slot, ItemKey key, int count) {
        chestCells(index)[slot].set(key, count);
    }

    void playerPut(int slot, ItemKey key, int count) {
        bridge.player[slot].set(key, count);
    }

    static long total(Cell[] cells, ItemKey key) {
        long total = 0L;
        for (Cell cell : cells) {
            if (cell.key != null && cell.key.equals(key) && cell.count > 0) total += cell.count;
        }
        return total;
    }

    static long total(StorageSnapshot snapshot, ItemKey key) {
        long total = 0L;
        for (StorageEntry entry : snapshot.entries()) {
            if (entry.key().equals(key)) total += entry.amount();
        }
        return total;
    }

    // ------------------------------------------------------------------ ticking

    void tick() {
        long next = ticker.tick() + 1L;
        ticker.set(next);
        stations.tick = next;
        world.tick = next;
        scheduler.tick(next, world.revision());
    }

    int tickUntil(BooleanSupplier condition, int maxTicks) {
        for (int i = 0; i < maxTicks && !condition.getAsBoolean(); i++) tick();
        if (!condition.getAsBoolean()) {
            throw new AssertionError("condition not reached within " + maxTicks + " ticks");
        }
        return maxTicks;
    }

    void tickTimes(int count) {
        for (int i = 0; i < count; i++) tick();
    }

    /** Ticks until the task reaches a terminal or attention state. */
    void runTask(TaskId id, int maxTicks) {
        tickUntil(() -> {
            TaskView view = tasks.find(id).orElse(null);
            return view == null || view.state().isTerminal() || view.state() == TaskState.NEEDS_ATTENTION;
        }, maxTicks);
    }

    // ------------------------------------------------------------------ commands/tasks

    UUID nextCommandId() {
        return new UUID(0L, 0x5EED0000L + commandSeq.incrementAndGet());
    }

    CommandResult send(String name, Map<String, String> args) {
        return send(nextCommandId(), name, args);
    }

    CommandResult send(UUID id, String name, Map<String, String> args) {
        RtsCommand command = new RtsCommand(CommandId.of(id), name, args, CommandOrigin.PLAYER_UI, "ui");
        return bus.execute(command, Map.of());
    }

    CommandResult check() {
        return send(Step1StorageCodes.CMD_CHECK, Map.of());
    }

    CommandResult fetch(String storageId, ItemKey item, int count) {
        return send(Step1StorageCodes.CMD_FETCH, transferArgs(storageId, item, count));
    }

    CommandResult deposit(String storageId, ItemKey item, int count) {
        return send(Step1StorageCodes.CMD_DEPOSIT, transferArgs(storageId, item, count));
    }

    static Map<String, String> transferArgs(String storageId, ItemKey item, int count) {
        Map<String, String> args = new LinkedHashMap<>();
        args.put("storage", storageId);
        args.put("item", item.canonical());
        args.put("count", Integer.toString(count));
        return args;
    }

    TaskId taskId(CommandResult result) {
        return TaskId.parse(result.data().get("taskId"));
    }

    TaskView task(TaskId id) {
        return tasks.find(id).orElse(null);
    }

    Step1StorageService service() {
        return sessionRef.get();
    }

    /** Clears accumulated window/click counters and op log (not bridge model state). */
    void resetBridgeCounters() {
        bridge.activations = 0;
        bridge.closedCount = 0;
        bridge.sentOps = 0;
        bridge.ops.clear();
        bridge.outcomes.clear();
        bridge.trace.clear();
    }

    void controlToPlayer() {
        control.requestPlayerOwnership(PlayerControl.Reason.MANUAL_INPUT, ticker.tick());
    }

    void controlToAuto() {
        if (control.owner() == ControlOwner.PLAYER || control.owner() == ControlOwner.WAITING_PLAYER) {
            control.requestAutoAfterPlayer(ticker.tick());
        } else if (control.owner() != ControlOwner.AUTO) {
            control.requestResume(ticker.tick());
        }
    }

    void controlToStopped() {
        control.requestEmergencyStop(ticker.tick());
    }
}
