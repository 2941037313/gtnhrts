package com.gtnhrts.rts.automation.interact.actions;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionPolicy;
import com.gtnhrts.rts.api.build.ProtectionSource;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionContext;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.InstructionProgress;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickReceipt;
import com.gtnhrts.rts.api.interact.ClickStatus;
import com.gtnhrts.rts.api.interact.CloseReceipt;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.CloseStatus;
import com.gtnhrts.rts.api.interact.CursorView;
import com.gtnhrts.rts.api.interact.InteractionPort;
import com.gtnhrts.rts.api.interact.InteractionSession;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.interact.OpenPolicy;
import com.gtnhrts.rts.api.interact.SessionState;
import com.gtnhrts.rts.api.interact.TargetResolver;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.interact.WindowSlot;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.NavigationHandle;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationService;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.PathNode;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.PlayerControlState;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.nav.SyntheticInputPort;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.automation.input.InputOwnerSource;
import com.gtnhrts.rts.automation.input.InputRouteView;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

final class ActionHandlerContractTest {
    static final int DIM = 0;
    static final long REV = 7L;
    static final InstructionId IID = InstructionId.parse("00000000-0000-0000-0000-000000000046");
    static final TaskId TASK = TaskId.parse("00000000-0000-0000-0000-000000000046");
    static final BlockPos TARGET = new BlockPos(3, 64, 0);
    static final WorldPos START = new WorldPos(0, new BlockPos(0, 64, 0));

    @Test
    void handlerRegistryExposesExactlyFiveFrozenKindsAndRejectsUnknown() {
        List<String> kinds = ActionInstructionKinds.handlers().stream().map(h -> h.kind()).toList();
        assertEquals(List.of("automation.use", "automation.place", "automation.break",
                "automation.attack", "automation.configure"), kinds);
        assertTrue(ActionInstructionKinds.handlerFor("automation.sleep").isEmpty());
        for (String kind : kinds) assertTrue(ActionInstructionKinds.handlerFor(kind).isPresent());
        com.gtnhrts.rts.core.action.InstructionHandlerRegistry registry =
                new com.gtnhrts.rts.core.action.InstructionHandlerRegistry();
        ActionInstructionKinds.registerAll(registry);
        assertEquals(5, registry.size());
        for (String kind : kinds) assertTrue(registry.find(kind).isPresent());
        assertThrows(IllegalArgumentException.class, () -> ActionInstructionKinds.registerAll(registry));
        assertEquals("RTS-ACT-001", ActionCodes.INVALID_ARGS);
        assertEquals("RTS-ACT-011", ActionCodes.TARGET_FORBIDDEN);
    }

    @Test
    void unknownKindMissingUnknownOrIllegalArgsFail001Or002WithoutInputOrWorldMutation() {
        Fixture f = new Fixture();
        Instruction unknown = f.instruction("automation.jump", Map.of("x", "1"));
        assertEquals(InstructionStatus.FAILED,
                handler("automation.use").begin(f, unknown).status());
        Fixture g = new Fixture();
        InstructionResult missing = handler("automation.use").begin(g, g.instruction("automation.use", Map.of("dim", "0")));
        assertEquals(InstructionStatus.FAILED, missing.status());
        assertEquals(ActionCodes.INVALID_ARGS, missing.code());
        assertEquals("rts.automation.interact.actions.invalidArgs", missing.messageKey());
        assertTrue(g.input.events.isEmpty());
        Fixture h = new Fixture();
        InstructionResult extra = handler("automation.use").begin(h, h.instruction("automation.use",
                Map.of("dim", "0", "x", "3", "y", "64", "z", "0", "face", "WEST", "unknown", "1")));
        assertEquals(InstructionStatus.FAILED, extra.status());
        assertEquals(ActionCodes.INVALID_ARGS, extra.code());
        Fixture i = new Fixture();
        InstructionResult badCoord = handler("automation.use").begin(i, i.instruction("automation.use",
                Map.of("dim", "0", "x", "3", "y", "-1", "z", "0", "face", "WEST")));
        assertEquals(ActionCodes.INVALID_ARGS, badCoord.code());
        assertTrue(i.input.events.isEmpty());
        assertTrue(i.diagnostics.entries().isEmpty(), "parse failures do not touch action diagnostics");
        Fixture unk = new Fixture();
        InstructionResult noHandler = ActionInstructionKinds.handlerFor("automation.sleep")
                .map(hh -> hh.begin(unk, unk.instruction("automation.sleep", Map.of()))).orElse(null);
        assertNull(noHandler, "no fallback handler is registered for unknown kinds");
        assertThrows(ActionInstructionKinds.InvalidArgs.class, () -> ActionInstructionKinds.parse(
                unk.instruction("automation.use", Map.of("x", "3"))));
        assertEquals("rts.automation.interact.actions.unsupported",
                ActionInstructionKinds.messageKey(ActionCodes.UNSUPPORTED));
    }

    @Test
    void missingOrMismatchedUnsafeUnknownToolFails004Or005WithoutAnyInput() {
        Fixture f = new Fixture();
        f.protection(ProtectionDecision.ALLOW);
        Instruction breakIns = f.instruction("automation.break", f.targetArgs("WEST",
                "toolClass", "pickaxe", "maxBreakTicks", "4"));
        InstructionResult missing = handler("automation.break").begin(f, breakIns);
        // begin only prepares/checks aim; first tick is the side-effect boundary where tool is checked.
        assertEquals(InstructionStatus.RUN, missing.status());
        Fixture missingTick = new Fixture();
        missingTick.protection(ProtectionDecision.ALLOW);
        InstructionResult noTool = missingTick.beginTick("automation.break", missingTick.instruction(
                "automation.break", missingTick.targetArgs("WEST", "toolClass", "pickaxe", "maxBreakTicks", "4")));
        assertEquals(InstructionStatus.FAILED, noTool.status());
        assertEquals(ActionCodes.TOOL_REQUIRED, noTool.code());
        assertTrue(missingTick.input.events.isEmpty());

        Fixture wrong = new Fixture();
        wrong.protection(ProtectionDecision.ALLOW);
        wrong.heldMain(new HeldToolView("test:pick", 1, "pickaxe", 2, 100, 200, true, false));
        handler("automation.break").begin(wrong, wrong.instruction("automation.break",
                wrong.targetArgs("WEST", "toolClass", "axe", "maxBreakTicks", "4")));
        InstructionResult wrongClass = handler("automation.break").tick(wrong);
        assertEquals(InstructionStatus.FAILED, wrongClass.status());
        assertEquals(ActionCodes.TOOL_REQUIRED, wrongClass.code());
        assertTrue(wrong.input.events.isEmpty());

        Fixture low = new Fixture();
        low.protection(ProtectionDecision.ALLOW);
        low.heldMain(new HeldToolView("test:pick", 1, "pickaxe", 1, 1, 200, true, false));
        Map<String, String> args = low.targetArgs("WEST", "toolClass", "pickaxe", "minHarvestLevel", "3",
                "minDurability", "10", "maxBreakTicks", "4");
        handler("automation.break").begin(low, low.instruction("automation.break", args));
        InstructionResult unsafe = handler("automation.break").tick(low);
        assertEquals(InstructionStatus.FAILED, unsafe.status());
        assertEquals(ActionCodes.TOOL_UNSAFE, unsafe.code());
        assertTrue(low.input.events.isEmpty());
        assertEquals("RTS-ACT-005", ToolChecker.check(new HeldToolView("x", 1, "pickaxe", 3, 10, 20, false, false),
                new ToolRequirement("pickaxe", 3, 10, false)).code());
        assertEquals("RTS-ACT-005", ToolChecker.check(new HeldToolView("x", 1, "axe", 3, 10, 20, true, true),
                new ToolRequirement("axe", 3, 10, false)).code());
        assertTrue(ToolChecker.check(new HeldToolView("x", 1, "pickaxe", 3, 10, 20, true, false),
                new ToolRequirement("pickaxe", 3, 10, false)).ok());
    }

    @Test
    void duplicateInstructionIdBeginRejectsWith018NoSecondIntentOrInput() {
        Fixture f = new Fixture();
        Instruction ins = f.instruction("automation.use", f.targetArgs("WEST"));
        InstructionHandlerLite h = handler("automation.use");
        assertEquals(InstructionStatus.RUN, h.begin(f, ins).status());
        InstructionResult dup = h.begin(f, ins);
        assertEquals(InstructionStatus.FAILED, dup.status());
        assertEquals(ActionCodes.INT_REUSED_OP, dup.code());
        assertTrue(f.input.events.isEmpty());
    }

    static InstructionHandlerLite handler(String kind) {
        return new InstructionHandlerLite(ActionInstructionKinds.handlerFor(kind).orElseThrow());
    }

    /** Tiny convenience wrapper exposing the frozen handler without extra production code. */
    static final class InstructionHandlerLite {
        final com.gtnhrts.rts.api.core.InstructionHandler delegate;
        InstructionHandlerLite(com.gtnhrts.rts.api.core.InstructionHandler delegate) { this.delegate = delegate; }
        InstructionResult begin(InstructionContext c, Instruction i) { return delegate.begin(c, i); }
        InstructionResult tick(InstructionContext c) { return delegate.tick(c); }
        InstructionResult reconcile(InstructionContext c, Instruction i) { return delegate.reconcile(c, i); }
    }

    static final class FakeControl implements PlayerControl {
        boolean auto = true;
        ControlOwner owner = ControlOwner.AUTO;
        Reason reason = Reason.NONE;
        long since;
        public ControlOwner owner() { return owner; }
        public Reason reason() { return reason; }
        public long sinceTick() { return since; }
        public boolean canAutoRun() { return auto; }
        public PlayerControlState state() { return new PlayerControlState(owner, reason, since, REV, null); }
        public void requestPlayerOwnership(Reason r, long t) { owner = ControlOwner.PLAYER; reason = r; since = t; auto = false; }
        public void requestPause(Reason r, long t) { owner = ControlOwner.PAUSED; reason = r; since = t; auto = false; }
        public void requestResume(long t) { }
        public void requestEmergencyStop(long t) { owner = ControlOwner.STOPPED; reason = Reason.EMERGENCY_STOP; auto = false; since = t; }
        public void requestAutoAfterPlayer(long t) { }
        public ControlLease acquireAuto(TaskId taskId, long t) { return null; }
        public boolean releaseAuto(ControlLease lease, long t) { return true; }
    }

    static final class FakeInput implements SyntheticInputPort {
        final List<InputEvent> events = new ArrayList<>();
        final List<String> releases = new ArrayList<>();
        boolean accept = true;
        Consumer<InputEvent> onSend;
        public boolean send(InputEvent event, PlayerControl control) {
            if (!accept) return false;
            events.add(event);
            if (onSend != null) onSend.accept(event);
            return true;
        }
        public void releaseAll(String reason) { releases.add(reason); }
    }

    static final class FakeNav implements NavigationService {
        int planCalls;
        boolean failPlan;
        boolean failStart;
        NavigationStatus status = NavigationStatus.MOVING;
        NavigationRequest last;
        final MockHandle handle = new MockHandle();
        public Path plan(NavigationRequest req) {
            planCalls++;
            last = req;
            if (failPlan) return new Path("nav:" + req.requestId() + ":" + req.generation(), req.generation(),
                    req.snapshot().revision(), NavigationStatus.FAILED, List.of(), null, req.target(),
                    req.snapshot().observation(), ActionCodes.INT_NO_PATH);
            PathNode a = new PathNode(req.start(), com.gtnhrts.rts.api.nav.MoveKind.WALK, 0, 0.0d);
            PathNode b = new PathNode(new WorldPos(req.start().dimension(), new BlockPos(1, 64, 0)),
                    com.gtnhrts.rts.api.nav.MoveKind.WALK, 1, 1.0d);
            return new Path("nav:" + req.requestId() + ":" + req.generation(), req.generation(),
                    req.snapshot().revision(), NavigationStatus.PLANNED, List.of(a, b), null, req.target(),
                    req.snapshot().observation(), null);
        }
        public NavigationHandle start(NavigationRequest req, Path path) {
            if (failStart) return null;
            handle.id = req.requestId();
            handle.path = path;
            return handle;
        }
        public void cancel(String requestId) { if ("movement".equals(requestId)) handle.cancel(); }
        final class MockHandle implements NavigationHandle {
            String id; Path path; boolean cancelled;
            public String requestId() { return id; }
            public NavigationStatus status() { return cancelled ? NavigationStatus.CANCELLED : status; }
            public void tick() { }
            public void cancel() { cancelled = true; }
            public Path currentPath() { return path; }
        }
    }

    static final class Fixture implements InstructionContext, RtsServices, WorldQuery {
        final Map<Class<?>, Object> registry = new LinkedHashMap<>();
        final Map<Class<?>, Object> stateMap = new LinkedHashMap<>();
        final LinkedHashMap<BlockPos, BlockView> blocks = new LinkedHashMap<>();
        final LinkedHashMap<HeldToolProbe.Hand, HeldToolView> held = new LinkedHashMap<>();
        final ActionDiagnostics diagnostics = new ActionDiagnostics();
        final FakeControl control = new FakeControl();
        final FakeInput input = new FakeInput();
        final FakeNav nav = new FakeNav();
        final FakeInteraction interaction = new FakeInteraction(this);
        final List<InstructionProgress> progress = new ArrayList<>();
        WorldPos feet = START;
        long tick = 1L;
        boolean cancel;
        boolean auto = true;
        InputOwner routeOwner = InputOwner.WORLD;
        boolean routeAvailable = true;
        BlockFace preferred = BlockFace.WEST;
        WorldPos standFeet;
        boolean standAvailable = true;
        long standReachMm = 1000L;
        int protectionCalls;
        ProtectionDecision decision = ProtectionDecision.ALLOW;
        boolean protectionRegistered;
        String lastProtectionAction;
        long lastProtectionRevision = -1L;
        WorldSnapshot current;
        LinkedHashMap<String, String> cfgArgs;

        Fixture() {
            registry.put(WorldQuery.class, this);
            registry.put(TargetResolver.class, new FakeResolver(this));
            registry.put(SyntheticInputPort.class, input);
            registry.put(PlayerControl.class, control);
            registry.put(HeldToolProbe.class, (HeldToolProbe) (view, hand) -> Optional.ofNullable(held.get(hand)));
            registry.put(InputOwnerSource.class, (InputOwnerSource) () -> routeAvailable
                    ? InputRouteView.of(routeOwner, 0L, tick) : InputRouteView.unavailable());
            registry.put(ActionDiagnostics.class, diagnostics);
            blocks.put(TARGET, block(TARGET, "test:machine", true, false, true, false, Set.of()));
            for (int x = -2; x <= 4; x++) for (int z = -2; z <= 2; z++) {
                BlockPos p = new BlockPos(x, 64, z);
                if (!blocks.containsKey(p)) blocks.put(p, block(p, "minecraft:air", true, true, false, false, Set.of()));
                BlockPos ground = new BlockPos(x, 63, z);
                blocks.put(ground, block(ground, "minecraft:stone", true, false, true, false, Set.of()));
            }
            refresh();
        }

        static BlockView block(BlockPos pos, String id, boolean loaded, boolean passable, boolean standable,
                boolean sight, Set<String> tags) {
            return new BlockView(pos, id, "m0", loaded, passable, standable, sight, false, false, tags,
                    new Observation(1L, REV, "test", Confidence.OBSERVED));
        }

        void refresh() {
            BlockView[] arr = blocks.values().toArray(BlockView[]::new);
            current = new WorldSnapshot(REV, DIM, tick, new Observation(tick, REV, "test", Confidence.OBSERVED),
                    new PlayerView(new WorldPos(DIM, new BlockPos(feet.pos().x(), feet.pos().y() + 1, feet.pos().z())),
                            feet, BlockFace.EAST, true, false, interaction.openWindowId), Arrays.asList(arr), List.of());
        }
        Fixture at(WorldPos newFeet) { feet = newFeet; standFeet = null; refresh(); return this; }
        Fixture allowAuto(boolean value) { auto = value; control.auto = value; return this; }
        Fixture protection(ProtectionDecision value) {
            protectionRegistered = true; decision = value;
            registry.put(ProtectionPolicy.class, (ProtectionPolicy) (GridPos pos, String action, long revision) -> {
                protectionCalls++; lastProtectionAction = action; lastProtectionRevision = revision;
                return new ProtectionVerdict(decision, ProtectionSource.PASSIVE, "test-policy");
            });
            return this;
        }
        Fixture heldMain(HeldToolView view) { held.put(HeldToolProbe.Hand.MAIN, view); return this; }
        Fixture withConfigureArgs(String ignored, String clickKind, String expectedToken, int expectedCount) {
            cfgArgs = baseArgs();
            cfgArgs.put("containerType", "test:container");
            cfgArgs.put("slot", "0");
            cfgArgs.put("expectedItemToken", expectedToken);
            cfgArgs.put("expectedCount", Integer.toString(expectedCount));
            cfgArgs.put("targetItemToken", "test:changed");
            cfgArgs.put("targetCount", "0");
            cfgArgs.put("clickKind", clickKind);
            cfgArgs.put("button", "0");
            return this;
        }
        Fixture blockAt(BlockPos pos, String id, boolean loaded, boolean passable, boolean standable,
                boolean sight, Set<String> tags) {
            blocks.put(pos, block(pos, id, loaded, passable, standable, sight, tags));
            refresh();
            return this;
        }
        LinkedHashMap<String, String> targetArgs(String face, String... extra) {
            LinkedHashMap<String, String> args = baseArgs();
            args.put("face", face);
            for (int i = 0; i + 1 < extra.length; i += 2) args.put(extra[i], extra[i + 1]);
            return args;
        }
        LinkedHashMap<String, String> baseArgs() {
            LinkedHashMap<String, String> args = new LinkedHashMap<>();
            args.put("dim", "0"); args.put("x", "3"); args.put("y", "64"); args.put("z", "0");
            args.put("face", preferred.name()); args.put("maxReachMm", "4500"); args.put("autoMove", "true");
            return args;
        }
        Instruction instruction(String kind, Map<String, String> args) {
            return new Instruction(IID, TASK, kind, args, InstructionPolicy.world(100, true));
        }
        Instruction instruction(String kind, LinkedHashMap<String, String> args) {
            return new Instruction(IID, TASK, kind, args, InstructionPolicy.world(100, true));
        }
        @Override public InstructionId instructionId() { return IID; }
        @Override public TaskId taskId() { return TASK; }
        @Override public long tick() { return tick; }
        @Override public boolean cancelRequested() { return cancel; }
        @Override public RtsServices services() { return this; }
        @Override public void reportProgress(InstructionProgress p) { progress.add(p); }
        @SuppressWarnings("unchecked") @Override public <T> T state(Class<T> type) { return (T) stateMap.get(type); }
        @Override public void state(Object value) { stateMap.put(value.getClass(), value); }
        @SuppressWarnings("unchecked") @Override public <T> Optional<T> find(Class<T> type) {
            Object value = registry.get(type); return type.isInstance(value) ? Optional.of((T) value) : Optional.empty();
        }
        @Override public <T> T require(Class<T> type) { return find(type).orElseThrow(); }
        @Override public boolean has(Class<?> type) { return registry.containsKey(type); }
        @Override public WorldSnapshot snapshot(ViewScope scope) { return current; }
        @Override public long revision() { return REV; }
        int run(String kind, Instruction ins) {
            ActionInstructionKinds.handlerFor(kind).orElseThrow().begin(this, ins);
            InstructionResult r = ActionInstructionKinds.handlerFor(kind).orElseThrow().tick(this);
            return 0;
        }
        InstructionResult beginTick(String kind, Instruction ins) {
            var h = ActionInstructionKinds.handlerFor(kind).orElseThrow();
            h.begin(this, ins);
            return h.tick(this);
        }
        ActionInstructionHandler rawHandler(String kind) {
            return (ActionInstructionHandler) ActionInstructionKinds.handlerFor(kind).orElseThrow();
        }
    }

    static final class FakeResolver implements TargetResolver {
        final Fixture f;
        FakeResolver(Fixture f) { this.f = f; }
        @Override public Optional<InteractionTarget> resolve(WorldSnapshot view, WorldPos origin, BlockPos target,
                BlockFace preferredFace) {
            BlockView v = null;
            for (BlockView b : view.blocks()) if (b.pos().equals(target)) v = b;
            if (v == null || !v.loaded()) return Optional.empty();
            return Optional.of(new InteractionTarget(new WorldPos(view.dimension(), target),
                    preferredFace, "test:" + v.blockId(), Set.of(), 4500L));
        }
        @Override public List<StandingSpot> standingSpots(WorldSnapshot view, InteractionTarget target,
                MovementPolicy policy) {
            if (!f.standAvailable) return List.of();
            WorldPos spotFeet = f.standFeet == null ? view.player().feet() : f.standFeet;
            double d = f.standReachMm / 1000.0d;
            return List.of(new StandingSpot(spotFeet, BlockFace.EAST, target.pos().pos().x() + 0.5d,
                    target.pos().pos().y() + 0.5d, target.pos().pos().z() + 0.5d, d, 0.0d));
        }
    }

    static final class FakeInteraction implements InteractionPort {
        final Fixture f;
        int openCalls, readCalls, clickCalls, closeCalls, abortCalls;
        long openWindowId;
        WindowIdentity snapshotIdentity;
        SessionState openState = SessionState.CONFIRMED;
        WindowIdentity identity;
        String containerType = "test:container";
        int windowId = 42;
        boolean synced = true;
        List<WindowSlot> slots = new ArrayList<>();
        CursorView cursor = new CursorView(null, 0);
        ClickStatus clickStatus = ClickStatus.ACCEPTED;
        int acceptedCount = 1;
        boolean mutateOnClick = true;
        CloseStatus closeStatus = CloseStatus.CLOSED;
        boolean readNull;
        boolean throwOpen, throwClick, throwRead, throwClose;
        Session session;
        final List<String> ops = new ArrayList<>();
        final List<CloseReason> closes = new ArrayList<>();
        FakeInteraction(Fixture f) {
            this.f = f;
            slots.add(new WindowSlot(0, com.gtnhrts.rts.api.interact.SlotRole.PLAYER, "test:wand", 1, 64));
            slots.add(new WindowSlot(1, com.gtnhrts.rts.api.interact.SlotRole.PLAYER, null, 0, 64));
            slots.add(new WindowSlot(2, com.gtnhrts.rts.api.interact.SlotRole.PLAYER, "test:ore", 3, 64));
        }
        void register() { f.registry.put(InteractionPort.class, this); }
        @Override public InteractionSession open(InteractionTarget target, OpenPolicy policy) {
            openCalls++;
            if (throwOpen) throw new IllegalStateException("raw-open");
            if (identity == null) identity = new WindowIdentity(target.pos(), containerType, windowId, 9L, slots.size(), "digest");
            session = new Session("sess-" + openCalls, target, openState, openState == SessionState.CONFIRMED ? identity : null);
            return session;
        }
        @Override public WindowSnapshot read(InteractionSession session) {
            readCalls++;
            if (throwRead) throw new IllegalStateException("raw-read");
            if (readNull) return null;
            WindowIdentity id = snapshotIdentity != null ? snapshotIdentity
                    : (session instanceof Session s && s.identity != null ? s.identity
                    : new WindowIdentity(session.target().pos(), containerType, windowId, 9L, slots.size(), "digest"));
            return new WindowSnapshot(id, List.copyOf(slots), cursor, synced, new Observation(f.tick, REV, "test", Confidence.OBSERVED));
        }
        @Override public ClickReceipt click(InteractionSession session, ClickOp op) {
            clickCalls++;
            ops.add(op.opId());
            if (throwClick) throw new IllegalStateException("raw-click");
            if (mutateOnClick && clickStatus == ClickStatus.ACCEPTED) {
                if (op.kind() == com.gtnhrts.rts.api.interact.ClickKind.PICKUP) {
                    WindowSlot old = slots.stream().filter(s -> s.index() == op.slot()).findFirst().orElseThrow();
                    cursor = new CursorView(old.itemToken(), old.count());
                    slots.set(op.slot(), new WindowSlot(op.slot(), old.role(), null, 0, old.maxStack()));
                } else if (op.kind() == com.gtnhrts.rts.api.interact.ClickKind.PLACE) {
                    WindowSlot old = slots.stream().filter(s -> s.index() == op.slot()).findFirst().orElseThrow();
                    slots.set(op.slot(), new WindowSlot(op.slot(), old.role(), cursor.itemToken(),
                            old.count() + cursor.count(), old.maxStack()));
                    cursor = new CursorView(null, 0);
                } else {
                    WindowSlot old = slots.stream().filter(s -> s.index() == op.slot()).findFirst().orElseThrow();
                    slots.set(op.slot(), new WindowSlot(op.slot(), old.role(), "test:changed", Math.max(0, old.count() - 1), old.maxStack()));
                }
            }
            return new ClickReceipt(op.opId(), clickStatus, acceptedCount, op.expectedWindow(),
                    new Observation(f.tick, REV, "test", Confidence.OBSERVED), "");
        }
        @Override public CloseReceipt close(InteractionSession session, CloseReason reason) {
            closeCalls++; closes.add(reason);
            if (throwClose) throw new IllegalStateException("raw-close");
            if (session instanceof Session s) s.closeState = reason == CloseReason.YIELD ? SessionState.YIELDED : SessionState.CLOSED;
            return new CloseReceipt(session.sessionId(), closeStatus, cursor,
                    new Observation(f.tick, REV, "test", Confidence.OBSERVED), "");
        }
        @Override public void abortPending(InteractionSession session, String reason) {
            abortCalls++;
            if (session instanceof Session s) s.state = SessionState.FAILED;
        }
        static final class Session implements InteractionSession {
            final String id; final InteractionTarget target; SessionState state; WindowIdentity identity;
            SessionState closeState;
            Session(String id, InteractionTarget target, SessionState state, WindowIdentity identity) {
                this.id = id; this.target = target; this.state = state; this.identity = identity;
            }
            public String sessionId() { return id; }
            public InteractionTarget target() { return target; }
            public SessionState state() { return closeState != null ? closeState : state; }
            public WindowIdentity identity() { return identity; }
            public long openedAtTick() { return 1L; }
        }
    }
}
