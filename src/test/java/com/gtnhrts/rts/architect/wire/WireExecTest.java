package com.gtnhrts.rts.architect.wire;

import com.gtnhrts.rts.architect.wire.exec.*;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.archcore.wire.model.*;
import com.gtnhrts.rts.archcore.wire.router.WireRouter;
import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionPolicy;
import com.gtnhrts.rts.api.build.ProtectionSource;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.ReceiptState;
import com.gtnhrts.rts.api.storage.TransferReceipt;
import com.gtnhrts.rts.api.wire.*;
import com.gtnhrts.rts.api.world.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class WireExecTest {
    static final WiringFamily FAMILY = WiringFamily.GT_CABLE;
    static final String CABLE = "test:cable";
    static final ItemKey ITEM = ItemKey.of("test:cable", 0, "");
    static final TaskId TASK = TaskId.parse("00000000-0000-0000-0000-000000000098");
    static final GridPos A = new GridPos(1, 1, 0);
    static final GridPos B = new GridPos(2, 1, 0);

    static WireTypeSpec type() {
        return new WireTypeSpec(FAMILY, CABLE, "test:wire", 0, ITEM, Optional.empty(), Optional.empty(),
                Optional.empty(), false, 6);
    }
    static WireTypeCatalog catalog() { return WireTypeCatalog.of(List.of(type())); }
    static WiringSpec spec(boolean junction, boolean reuse) {
        List<WireEndpoint> endpoints = List.of(new WireEndpoint(A, Face.WEST, FAMILY, CABLE),
                new WireEndpoint(B, Face.EAST, FAMILY, CABLE));
        return new WiringSpec("wire-1", 0, FAMILY, CABLE, endpoints,
                new WireConstraints(32, 16, Set.of(), false, 0), junction, reuse);
    }
    static WireRoute route() {
        LinkedHashMap<GridPos, Integer> conn = new LinkedHashMap<>();
        conn.put(A, WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST));
        conn.put(B, WireConnections.bit(Face.EAST) | WireConnections.bit(Face.WEST));
        return new WireRoute(List.of(A, B), conn, Map.of(), Map.of(), Map.of(ITEM, 2));
    }

    static final class FakeProtection implements ProtectionPolicy {
        ProtectionDecision decision = ProtectionDecision.ALLOW;
        int calls;
        String lastAction;
        long lastRevision = -1L;
        public ProtectionVerdict check(GridPos pos, String action, long revision) {
            calls++; lastAction = action; lastRevision = revision;
            return new ProtectionVerdict(decision, ProtectionSource.PASSIVE, "test");
        }
    }
    static final class FakeMaterial implements WireMaterialPort {
        int prepareCalls, handCalls, returnCalls;
        boolean prepareReady = true, handReady = true, returnConfirmed = true;
        int shortage;
        HandResult handResult;
        Map<ItemKey, Integer> withdrawn = new LinkedHashMap<>();
        Map<ItemKey, Integer> lastRequired = new LinkedHashMap<>();
        Map<ItemKey, Integer> lastReturned = new LinkedHashMap<>();
        public PrepareResult prepare(WireExecRequest request, Map<ItemKey, Integer> required) {
            prepareCalls++; lastRequired = new LinkedHashMap<>(required);
            if (prepareReady && withdrawn.isEmpty()) withdrawn.putAll(required);
            return new PrepareResult(prepareReady, shortage, List.of(), withdrawn);
        }
        public HandResult ensureHand(WireExecRequest request, ItemKey piece) {
            handCalls++;
            if (handResult != null) return handResult;
            if (!handReady) return new HandResult(false, null, "NEED_SHARED_CHANGE:P034/P042");
            return new HandResult(true, new TransferReceipt("hand-" + handCalls, 0, piece, 1, 1, 0,
                    ReceiptState.CONFIRMED, Map.of(), 1L), "");
        }
        public LeftoverResult returnLeftover(WireExecRequest request, Map<ItemKey, Integer> leftover) {
            returnCalls++; lastReturned = new LinkedHashMap<>(leftover);
            int total = leftover.values().stream().mapToInt(Integer::intValue).sum();
            return new LeftoverResult(returnConfirmed, returnConfirmed ? total : 0, List.of());
        }
    }
    static final class FakeQuery implements WorldQuery {
        long revision = 1L;
        public WorldSnapshot snapshot(ViewScope scope) {
            List<BlockPos> cells = List.of(new BlockPos(0,1,0), new BlockPos(1,1,0), new BlockPos(2,1,0),
                    new BlockPos(3,1,0));
            List<BlockView> blocks = new ArrayList<>();
            Set<GridPos> machinesAt = Set.of(new GridPos(0,1,0), new GridPos(3,1,0));
            for (BlockPos p : cells) {
                GridPos g = new GridPos(p.x(), p.y(), p.z());
                boolean machine = machinesAt.contains(g);
                blocks.add(new BlockView(p, machine ? "test:port" : "minecraft:air", machine ? "m0" : "air",
                        true, !machine, false, false, false, false, Set.of(),
                        new Observation(1L, revision, "test", Confidence.OBSERVED)));
            }
            List<MachineView> machines = List.of(new MachineView(new WorldPos(0, new BlockPos(0,1,0)),
                    "test:port", 1, TriState.YES, TriState.NO, TriState.YES,
                    new Observation(1L, revision, "test", Confidence.OBSERVED)));
            return new WorldSnapshot(revision, 0, 1L, new Observation(1L, revision, "test", Confidence.OBSERVED),
                    new PlayerView(new WorldPos(0, new BlockPos(1,2,0)), new WorldPos(0, new BlockPos(1,1,0)),
                            BlockFace.EAST, true, false, 0L), blocks, machines);
        }
        public long revision() { return revision; }
    }
    static final class FakeContext implements TaskContext {
        final TaskSpec spec;
        long tick = 1L;
        int idCounter;
        final List<Instruction> submitted = new ArrayList<>();
        Instruction last;
        boolean accept = true, completed;
        TaskFailure failure;
        String awaitReason;
        FakeContext(TaskSpec spec) { this.spec = spec; }
        public TaskId taskId() { return TASK; }
        public TaskSpec spec() { return spec; }
        public TaskView view() { return null; }
        public long tick() { return tick; }
        public RtsServices services() {
            return new RtsServices() {
                public <T> Optional<T> find(Class<T> type) { return Optional.empty(); }
                public <T> T require(Class<T> type) { throw new IllegalStateException(type.getName()); }
                public boolean has(Class<?> type) { return false; }
            };
        }
        public InstructionId newInstructionId() { return InstructionId.of(new UUID(0, ++idCounter)); }
        public boolean requestInstruction(Instruction instruction) {
            if (!accept) return false;
            submitted.add(instruction); last = instruction; return true;
        }
        public void reportProgress(TaskProgress p) { }
        public void await(String reasonKey, long wakeAtTick) { awaitReason = reasonKey; }
        public void wake() { }
        public void complete() { completed = true; }
        public void fail(TaskFailure f) { failure = f; }
    }
    static final class Scenario {
        final WireTypeCatalog catalog = catalog();
        final FakeProtection protection = new FakeProtection();
        final FakeMaterial material = new FakeMaterial();
        final FakeQuery query = new FakeQuery();
        final Map<GridPos, WireObservedCell> wires = new LinkedHashMap<>();
        final WireLoadVerifier loads;
        final WiringRouter router;
        final WiringTaskDriver driver;
        final FakeContext ctx;
        Scenario() { this(WireLoadVerifier.none()); }
        Scenario(WireLoadVerifier loads) {
            this.loads = loads;
            this.router = new WireRouter(catalog);
            WiringSpec spec = WireExecTest.spec(true, false);
            Map<String, String> params = WireSpecCodec.encode(spec, List.of(), "source-1");
            this.ctx = new FakeContext(new TaskSpec(WiringTaskKinds.TASK_KIND, "rts.architect.wire.title", null,
                    params));
            this.driver = new WiringTaskDriver(router, catalog, query, protection, material, loads,
                    pos -> Optional.ofNullable(wires.get(pos)));
        }
        void start() { driver.onStart(ctx); }
        Instruction issue() {
            int before = ctx.submitted.size();
            driver.onTick(ctx);
            assertTrue(ctx.submitted.size() == before + 1, "expected one new instruction, failure=" + ctx.failure
                    + " receipt=" + driver.executor(TASK).flatMap(WiringExecutor::receipt));
            return ctx.last;
        }
        void applyInstruction(Instruction ins) {
            Map<String, String> a = ins.args();
            Face face = Face.valueOf(a.get("face"));
            GridPos delta = WireConnections.delta(face);
            GridPos target = new GridPos(Integer.parseInt(a.get("x")) + delta.x(),
                    Integer.parseInt(a.get("y")) + delta.y(), Integer.parseInt(a.get("z")) + delta.z());
            int mask = Integer.parseInt(a.get("expectedStateKey").substring("wire-mask:".length()));
            wires.put(target, new WireObservedCell(target, a.get("expectedBlockId"), 0, CABLE, mask,
                    Integer.bitCount(mask) > 2, true));
        }
        void deliver(Instruction ins, InstructionStatus status, String code) {
            Map<String, String> ev = new LinkedHashMap<>();
            ev.put("test", "wire");
            InstructionResult r = InstructionResult.terminal(ins.id(), status, code, "rts.test.wire", ev, ctx.tick);
            driver.onInstructionResult(ctx, r);
        }
        WireExecReceipt receipt() {
            return driver.executor(TASK).orElseThrow().receipt().orElseThrow();
        }
    }

    @Test
    void normalTwoEndpointRoutePlacesInSupportOrderReadbackCompletesWithLoadUnverified026() {
        Scenario s = new Scenario();
        s.start();
        assertNull(s.ctx.failure, String.valueOf(s.ctx.failure));
        assertTrue(s.driver.executor(TASK).orElseThrow().route().isPresent());
        assertEquals(1, s.material.prepareCalls);
        assertEquals(Map.of(ITEM, 2), s.material.lastRequired);
        Instruction first = s.issue();
        assertEquals("automation.place", first.kind());
        assertEquals("0", first.args().get("x"));
        assertEquals("1", first.args().get("y"));
        assertEquals("0", first.args().get("z"));
        assertEquals("EAST", first.args().get("face"));
        assertEquals(ITEM.canonical(), first.args().get("itemToken"));
        assertEquals("false", first.args().get("sneak"));
        assertEquals(1, s.ctx.submitted.size(), "single in-flight");
        s.driver.onTick(s.ctx);
        assertEquals(1, s.ctx.submitted.size(), "no second instruction before result");
        s.applyInstruction(first);
        s.deliver(first, InstructionStatus.COMPLETED, "");
        assertNull(WireExecTest.receiptOrNull(s), "COMPLETED alone is not a receipt before final readback");
        Instruction second = s.issue();
        assertNotEquals(first.id(), second.id());
        assertEquals("1", second.args().get("x"));
        assertEquals("0", second.args().get("z"));
        assertEquals("EAST", second.args().get("face"));
        s.applyInstruction(second);
        s.deliver(second, InstructionStatus.COMPLETED, "");
        s.driver.onTick(s.ctx);
        WireExecReceipt r = s.receipt();
        assertEquals(WireExecOutcome.COMPLETED.name(), r.evidence().get("outcome"), r.toString());
        assertTrue(s.ctx.completed);
        assertNull(s.ctx.failure);
        assertEquals(List.of(A, B), r.placedCells());
        assertEquals(List.of(A, B), r.verifiedCells());
        assertEquals(2, r.materialsUsed().get(ITEM));
        assertTrue(r.leftover().isEmpty(), "all withdrawn materials consumed; no leftover return needed");
        assertEquals(LoadState.UNVERIFIED, r.loadStates().get(A));
        assertEquals(LoadState.UNVERIFIED, r.loadStates().get(B));
        assertFalse(r.loadVerified());
        assertEquals(WireExecCodes.LOAD_UNVERIFIED, r.evidence().get("diagnosticCode"));
        assertEquals(WireExecMessages.LOAD_UNVERIFIED, r.evidence().get("messageKey"));
        assertEquals(0, s.material.returnCalls);
        int submitted = s.ctx.submitted.size();
        s.driver.onTick(s.ctx);
        assertEquals(submitted, s.ctx.submitted.size(), "terminal task never emits more instructions");
        assertEquals(4, s.protection.calls, "preflight once per placement plus fresh recheck before each send");
        assertEquals("PLACE", s.protection.lastAction);
    }

    private static WireExecReceipt receiptOrNull(Scenario s) {
        return s.driver.executor(TASK).flatMap(WiringExecutor::receipt).orElse(null);
    }

    @Test
    void routeFailureZeroPlacementZeroMaterialAndInvalidParamsFail024() {
        Scenario failedRoute = new Scenario();
        WiringTaskDriver failing = new WiringTaskDriver((spec, view, cancel) ->
                new WireResult(Optional.empty(), WireExecCodes.NO_ROUTE, A, "route-blocked"), catalog(),
                failedRoute.query, failedRoute.protection, failedRoute.material, WireLoadVerifier.none(),
                pos -> Optional.empty());
        failing.onStart(failedRoute.ctx);
        WireExecReceipt r = failing.executor(TASK).orElseThrow().receipt().orElseThrow();
        assertEquals(WireExecOutcome.FAILED.name(), r.evidence().get("outcome"));
        assertEquals(WireExecCodes.NO_ROUTE, r.failureCode());
        assertEquals(A, r.failureAt());
        assertEquals("route-blocked", r.detail());
        assertTrue(r.placedCells().isEmpty());
        assertEquals(0, failedRoute.material.prepareCalls, "routing failure happens before supply");
        assertEquals(0, failedRoute.ctx.submitted.size());
        assertEquals(WireExecCodes.NO_ROUTE, failedRoute.ctx.failure.code());

        WiringSpec valid = spec(true, false);
        Map<String, String> bad = new LinkedHashMap<>(WireSpecCodec.encode(valid, List.of(), "source-1"));
        bad.put("unknownKey", "1");
        FakeContext badCtx = new FakeContext(new TaskSpec(WiringTaskKinds.TASK_KIND, "rts.architect.wire.title",
                null, bad));
        Scenario s = new Scenario();
        s.driver.onStart(badCtx);
        assertNotNull(badCtx.failure);
        assertEquals(WireExecCodes.INVALID, badCtx.failure.code());
        assertTrue(badCtx.submitted.isEmpty());
        assertEquals(0, s.material.prepareCalls);
        assertEquals(0, s.protection.calls);
        assertThrows(WireSpecCodec.Invalid.class, () -> WireSpecCodec.decode(
                new LinkedHashMap<>(bad), 0L));
        assertThrows(WireSpecCodec.Invalid.class, () -> WireSpecCodec.decode(Map.of("dimension", "0"), 0L));

        Scenario unsupported = new Scenario();
        WiringTaskDriver emptyCatalog = new WiringTaskDriver(unsupported.router, WireTypeCatalog.EMPTY,
                unsupported.query, unsupported.protection, unsupported.material, WireLoadVerifier.none(),
                pos -> Optional.empty());
        emptyCatalog.onStart(unsupported.ctx);
        assertEquals(WireExecCodes.UNSUPPORTED, unsupported.ctx.failure.code());
        assertEquals(0, unsupported.material.prepareCalls);
        assertEquals(0, unsupported.ctx.submitted.size());
    }

    @Test
    void protectionDenyUnknownOrMaterialShortageFailsBeforeAnyPlacementOrHand() {
        for (ProtectionDecision d : new ProtectionDecision[]{ProtectionDecision.DENY, ProtectionDecision.UNKNOWN}) {
            Scenario s = new Scenario();
            s.protection.decision = d;
            s.start();
            assertEquals(d == ProtectionDecision.DENY ? WireExecCodes.PROTECTION_DENY
                    : WireExecCodes.PROTECTION_UNKNOWN, s.receipt().failureCode());
            assertTrue(s.receipt().placedCells().isEmpty());
            assertEquals(0, s.material.prepareCalls, "zero partial sourcing after protection failure");
            assertEquals(0, s.material.handCalls);
            assertEquals(0, s.ctx.submitted.size());
            assertEquals(d == ProtectionDecision.DENY ? WireExecCodes.PROTECTION_DENY
                    : WireExecCodes.PROTECTION_UNKNOWN, s.ctx.failure.code());
        }
        Scenario shortage = new Scenario();
        shortage.material.prepareReady = false;
        shortage.material.shortage = 2;
        shortage.start();
        WireExecReceipt r = shortage.receipt();
        assertEquals(WireExecCodes.SHORTAGE, r.failureCode());
        assertTrue(r.placedCells().isEmpty());
        assertEquals(1, shortage.material.prepareCalls);
        assertEquals(0, shortage.material.handCalls);
        assertEquals(0, shortage.ctx.submitted.size());
        assertEquals(WireExecCodes.SHORTAGE, shortage.ctx.failure.code());
    }

    @Test
    void handUnavailableIsExplicitBlockedNeedSharedChangeNoSyntheticFallbackOrPlacement() {
        Scenario s = new Scenario();
        s.material.handReady = false;
        s.start();
        s.driver.onTick(s.ctx);
        WireExecReceipt r = s.receipt();
        assertEquals(WireExecCodes.BLOCKED, r.failureCode());
        assertTrue(r.detail().contains("NEED_SHARED_CHANGE"));
        assertTrue(r.placedCells().isEmpty());
        assertEquals(0, s.ctx.submitted.size(), "no instruction when P034/P042 hand selection unavailable");
        assertEquals(1, s.material.handCalls);
        assertEquals("2", r.evidence().values().get("leftoverDeclared"));
        assertTrue(r.leftover().isEmpty(), "unused prepared materials explicitly returned via receipt");
        assertEquals(Map.of(ITEM, 2), s.material.lastReturned);
        assertEquals(1, s.material.returnCalls);
        assertTrue(s.ctx.failure.args().get("detail").contains("NEED_SHARED_CHANGE"));
    }

    @Test
    void failedInstructionRetriesNewIdAtMostTwiceWith20TickBackoffThen034() {
        Scenario s = new Scenario();
        s.start();
        Instruction one = s.issue();
        s.deliver(one, InstructionStatus.FAILED, "RTS-ACT-005");
        s.ctx.tick = 20;
        s.driver.onTick(s.ctx);
        assertEquals(1, s.ctx.submitted.size(), "backoff 20 ticks blocks tick 20 after failure at tick 1");
        s.ctx.tick = 21;
        Instruction two = s.issue();
        assertNotEquals(one.id(), two.id());
        s.deliver(two, InstructionStatus.FAILED, "RTS-ACT-005");
        s.ctx.tick += 20;
        Instruction three = s.issue();
        assertNotEquals(two.id(), three.id());
        s.deliver(three, InstructionStatus.FAILED, "RTS-ACT-005");
        WireExecReceipt r = s.receipt();
        assertEquals(WireExecOutcome.FAILED.name(), r.evidence().get("outcome"));
        assertEquals(WireExecCodes.RETRIES_EXHAUSTED, r.failureCode());
        assertTrue(r.failureAt().equals(A));
        assertTrue(r.detail().contains("RTS-ACT-005"));
        assertTrue(r.placedCells().isEmpty());
        assertEquals(3, s.ctx.submitted.size(), "initial + two retries, never more");
        assertEquals(3, s.material.handCalls);
        assertEquals(WireExecCodes.RETRIES_EXHAUSTED, s.ctx.failure.code());
        s.ctx.tick += 100;
        s.driver.onTick(s.ctx);
        assertEquals(3, s.ctx.submitted.size());
    }

    @Test
    void partialAndUncertainAndCompletedWithoutReadbackStopWithoutReplay() {
        Scenario partial = new Scenario();
        partial.start();
        Instruction p1 = partial.issue();
        partial.applyInstruction(p1);
        partial.deliver(p1, InstructionStatus.COMPLETED, "");
        partial.ctx.tick += 1;
        Instruction p2 = partial.issue();
        partial.deliver(p2, InstructionStatus.PARTIAL, "RTS-ACT-006");
        WireExecReceipt pr = partial.receipt();
        assertEquals(WireExecOutcome.PARTIAL.name(), pr.evidence().get("outcome"));
        assertEquals("RTS-ACT-006", pr.failureCode());
        assertEquals(List.of(A), pr.placedCells());
        assertEquals(1, pr.materialsUsed().get(ITEM));
        assertEquals(1, partial.material.lastReturned.get(ITEM));
        assertEquals(2, partial.ctx.submitted.size());
        partial.ctx.tick += 100;
        partial.driver.onTick(partial.ctx);
        assertEquals(2, partial.ctx.submitted.size(), "PARTIAL never auto-continues");

        Scenario uncertain = new Scenario();
        uncertain.start();
        Instruction u = uncertain.issue();
        uncertain.deliver(u, InstructionStatus.UNCERTAIN, "RTS-ACT-007");
        WireExecReceipt ur = uncertain.receipt();
        assertEquals(WireExecOutcome.UNCERTAIN.name(), ur.evidence().get("outcome"));
        assertEquals("RTS-ACT-007", ur.failureCode());
        assertTrue(ur.placedCells().isEmpty());
        assertEquals("true", uncertain.ctx.failure.args().get("needsAttention"));
        uncertain.ctx.tick += 50;
        uncertain.driver.onTick(uncertain.ctx);
        assertEquals(1, uncertain.ctx.submitted.size(), "UNCERTAIN never replayed");

        Scenario liar = new Scenario();
        liar.start();
        Instruction c = liar.issue();
        liar.deliver(c, InstructionStatus.COMPLETED, "");
        WireExecReceipt lr = liar.receipt();
        assertEquals(WireExecOutcome.FAILED.name(), lr.evidence().get("outcome"));
        assertEquals(WireExecCodes.NO_ROUTE, lr.failureCode());
        assertTrue(lr.placedCells().isEmpty(), "COMPLETED without fresh readback is not counted");
        assertEquals(0, lr.materialsUsed().size());
        assertEquals(1, liar.ctx.submitted.size());
    }

    @Test
    void pauseResumeCancelAndLateOrDuplicateResultsNeverReplayOrRollback() {
        Scenario s = new Scenario();
        s.start();
        Instruction first = s.issue();
        s.driver.onPause(s.ctx);
        s.applyInstruction(first);
        s.deliver(first, InstructionStatus.COMPLETED, "");
        s.driver.onTick(s.ctx);
        assertEquals(1, s.ctx.submitted.size(), "paused task issues no next instruction");
        assertTrue(s.driver.executor(TASK).orElseThrow().receipt().isEmpty(), "no premature terminal receipt");
        s.deliver(first, InstructionStatus.UNCERTAIN, "RTS-ACT-007");
        assertEquals(1, s.ctx.submitted.size(), "late/duplicate result for completed id ignored");
        s.driver.onResume(s.ctx);
        Instruction second = s.issue();
        assertNotEquals(first.id(), second.id());
        s.driver.onCancel(s.ctx);
        WireExecReceipt cancelled = s.receipt();
        assertEquals(WireExecOutcome.CANCELLED.name(), cancelled.evidence().get("outcome"));
        assertEquals(List.of(A), cancelled.placedCells());
        assertEquals(1, cancelled.materialsUsed().get(ITEM));
        assertNull(cancelled.failureCode());
        assertEquals(1, s.material.lastReturned.get(ITEM), "unused material returned, confirmed placement kept");
        s.ctx.tick += 100;
        s.driver.onTick(s.ctx);
        assertEquals(2, s.ctx.submitted.size());
        assertFalse(s.ctx.completed);
    }

    @Test
    void recoverIsReadOnlyFullPartialOrUncertainNeverSuppliesOrReplays() {
        Scenario full = new Scenario();
        full.wires.put(A, new WireObservedCell(A, "test:wire", 0, CABLE,
                WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST), false, true));
        full.wires.put(B, new WireObservedCell(B, "test:wire", 0, CABLE,
                WireConnections.bit(Face.EAST) | WireConnections.bit(Face.WEST), false, true));
        full.driver.onRecover(full.ctx, new RecoveryReport(1L, List.of(), List.of(), List.of(), List.of()));
        WireExecReceipt fr = full.receipt();
        assertEquals(WireExecOutcome.COMPLETED.name(), fr.evidence().get("outcome"));
        assertEquals("read_only", fr.evidence().get("recovery"));
        assertEquals(List.of(A, B), fr.verifiedCells());
        assertTrue(fr.placedCells().isEmpty());
        assertEquals(0, full.material.prepareCalls);
        assertEquals(0, full.material.handCalls);
        assertEquals(0, full.ctx.submitted.size());
        assertTrue(full.ctx.completed);

        Scenario partial = new Scenario();
        partial.wires.put(A, new WireObservedCell(A, "test:wire", 0, CABLE,
                WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST), false, true));
        partial.driver.onRecover(partial.ctx, new RecoveryReport(1L, List.of(), List.of(), List.of(), List.of()));
        WireExecReceipt pr = partial.receipt();
        assertEquals(WireExecOutcome.PARTIAL.name(), pr.evidence().get("outcome"));
        assertEquals(0, partial.material.prepareCalls);
        assertEquals(0, partial.ctx.submitted.size());
        assertFalse(partial.ctx.completed);

        Scenario empty = new Scenario();
        empty.driver.onRecover(empty.ctx, new RecoveryReport(1L, List.of(), List.of(), List.of(), List.of()));
        WireExecReceipt ur = empty.receipt();
        assertEquals(WireExecOutcome.UNCERTAIN.name(), ur.evidence().get("outcome"));
        assertEquals("read_only", ur.evidence().get("recovery"));
        assertEquals(0, empty.material.prepareCalls);
        assertEquals(0, empty.ctx.submitted.size());
        assertEquals(WireExecCodes.NO_ROUTE, ur.failureCode());
    }

    @Test
    void codecRoundTripsAllParametersAndRejectsMalformedValues024() {
        WiringSpec spec = spec(true, false);
        List<GridPos> via = List.of(new GridPos(4, 2, -3));
        Map<String, String> encoded = WireSpecCodec.encode(spec, via, "src");
        WireExecRequest decoded = WireSpecCodec.decode(encoded, 9L);
        assertEquals(spec, decoded.spec());
        assertEquals(via, decoded.via());
        assertEquals("src", decoded.materialSource());
        assertEquals(9L, decoded.expectedRevision());
        for (String key : List.of(WiringTaskKinds.DIMENSION, WiringTaskKinds.FAMILY, WiringTaskKinds.CABLE_ID,
                WiringTaskKinds.ENDPOINTS, WiringTaskKinds.CONSTRAINTS, WiringTaskKinds.JUNCTION_ALLOWED,
                WiringTaskKinds.REUSE_EXISTING)) {
            Map<String, String> broken = new LinkedHashMap<>(encoded);
            broken.remove(key);
            assertThrows(WireSpecCodec.Invalid.class, () -> WireSpecCodec.decode(broken, 0L), key);
        }
        for (String bad : List.of("junk", "true ", "1")) {
            Map<String, String> broken = new LinkedHashMap<>(encoded);
            broken.put(WiringTaskKinds.JUNCTION_ALLOWED, bad);
            assertThrows(WireSpecCodec.Invalid.class, () -> WireSpecCodec.decode(broken, 0L), bad);
        }
        Map<String, String> badEndpoint = new LinkedHashMap<>(encoded);
        badEndpoint.put(WiringTaskKinds.ENDPOINTS, "not-a-valid-endpoint");
        assertThrows(WireSpecCodec.Invalid.class, () -> WireSpecCodec.decode(badEndpoint, 0L));
        WireExecEvidence ev = WireExecEvidence.of("a", 1, "b", "two");
        assertTrue(ev.encode().contains("a=1;b=two"));
        assertFalse(ev.encode().contains("player"));
    }
}
