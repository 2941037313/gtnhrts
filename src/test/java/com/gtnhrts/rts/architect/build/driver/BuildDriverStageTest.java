package com.gtnhrts.rts.architect.build.driver;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ledger.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.build.plan.*;
import com.gtnhrts.rts.archcore.projection.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class P090Fixtures {
    static final ItemKey IRON = ItemKey.of("test:iron", 0, "");
    static final GridPos ORIGIN = new GridPos(0, 0, 0);
    static final Pivot PIVOT = new Pivot(ORIGIN);
    static final Transform TRANSFORM = new Transform(Face.EAST, Face.UP, 0);
    static final ArraySpec ARRAY = new ArraySpec(1, 1, 1, new GridPos(1, 0, 0), false);

    static PlacementCell cell(int x) {
        return new PlacementCell(new GridPos(x, 0, 0), ORIGIN, 0, CellAction.PLACE, "test:block", 0,
                Map.of(), StructureRole.CASING, "g");
    }
    static BuildStep step(int index, BuildStepKind kind, int cells, Set<Integer> deps, Map<ItemKey, Integer> cost) {
        List<PlacementCell> list = new ArrayList<>();
        for (int i = 0; i < cells; i++) list.add(cell(index * 16 + i));
        return new BuildStep(index, kind, list, deps, false, cost);
    }
    static BuildPlan plan(String id, List<BuildStep> steps) {
        return plan(id, steps, 7L);
    }
    static BuildPlan plan(String id, List<BuildStep> steps, long revision) {
        return new BuildPlan(id, "src-" + id, 0, ORIGIN, PIVOT, TRANSFORM, ARRAY, steps, Map.of(),
                List.of(), "ph-" + id, revision);
    }
    static BuildSite site(BuildPlan plan) {
        return new BuildSite("site-1", plan.dimension(), plan.anchorCell(), plan.anchorCell(), plan.anchorCell(),
                plan.worldRevision(), 7L, true);
    }
    static ProjectionCell pc(PlacementCell cell, int stepIndex, BuildStepKind kind, ProjectionStatus status,
            ProjectionReason reason, String code, String detail) {
        return new ProjectionCell(cell.target(), cell.sourceLocal(), cell.copyIndex(), stepIndex, kind,
                cell.action(), cell.expectedBlockId(), cell.expectedMeta(), cell.expectedConfig(), cell.role(),
                cell.group(), status, reason, code == null ? "" : code, detail == null ? "" : detail);
    }
    static ProjectionModel model(BuildPlan plan, ProjectionStatus status, Map<ItemKey, Integer> required,
            Map<ItemKey, Integer> available, boolean known) {
        LinkedHashMap<GridPos, ProjectionCell> cells = new LinkedHashMap<>();
        for (BuildStep step : plan.steps()) for (PlacementCell cell : step.cells()) {
            ProjectionReason reason = status == ProjectionStatus.MISSING_MATERIAL ? ProjectionReason.MISSING_MATERIAL
                    : status == ProjectionStatus.BLOCKED ? ProjectionReason.PROTECTION_DENIED
                    : status == ProjectionStatus.OUT_OF_RANGE ? ProjectionReason.OUT_OF_RANGE
                    : ProjectionReason.ACTIONABLE;
            String code = status == ProjectionStatus.MISSING_MATERIAL ? "RTS-BLD-033"
                    : status == ProjectionStatus.BLOCKED ? "RTS-BLD-017"
                    : status == ProjectionStatus.OUT_OF_RANGE ? "" : "";
            cells.put(cell.target(), pc(cell, step.index(), step.kind(), status, reason, code,
                    status == ProjectionStatus.BLOCKED ? "protection-denied" : "test"));
        }
        Map<ItemKey, Integer> missing = new TreeMap<>(Comparator.comparing(ItemKey::canonical));
        for (Map.Entry<ItemKey, Integer> e : required.entrySet()) {
            int gap = Math.max(0, e.getValue() - available.getOrDefault(e.getKey(), 0));
            if (gap > 0) missing.put(e.getKey(), gap);
        }
        List<GridPos> blocked = new ArrayList<>();
        for (Map.Entry<GridPos, ProjectionCell> e : cells.entrySet())
            if (e.getValue().status() == ProjectionStatus.BLOCKED) blocked.add(e.getKey());
        return new ProjectionModel(plan.planId(), plan.planHash(), plan.worldRevision(), plan.dimension(), cells,
                required, available, missing, blocked, false, known, List.of(),
                ProjectionSummary.of(cells.values(), false, known), "mh-" + plan.planId());
    }
    static WorkOrder order(String orderId, BuildPlan plan, ProjectionModel model) {
        return order(orderId, plan, model, List.of());
    }
    static WorkOrder order(String orderId, BuildPlan plan, ProjectionModel model, List<StructureSpec> structures) {
        return new WorkOrderPlanner().plan(orderId, new TaskId(new UUID(0, 100)), new WorkOrderRequest(plan,
                site(plan), model, StagePolicy.defaults(), structures, 7L));
    }
    static SupplyClaim claim(ItemKey key, ClaimState state, int amount) {
        return new SupplyClaim(new ReservationId(new UUID(0, 500)), new TaskId(new UUID(0, 100)),
                new TaskId(new UUID(0, 101)), key, amount, state == ClaimState.AVAILABLE ? amount : 0,
                state == ClaimState.CONSUMED ? amount : 0, state, null, 7L);
    }
}

final class FakeOrders implements BuildDriverEngine.OrderPort {
    WorkOrder order;
    ProjectionModel model;
    List<SupplyClaim> claims = new ArrayList<>();
    WorkOrder replanned;
    ProjectionModel replannedModel;
    int ensureCalls, consumeCalls, replanCalls, reevaluateCalls, releaseCalls;
    FakeOrders(WorkOrder order, ProjectionModel model) { this.order = order; this.model = model; }
    @Override public Optional<WorkOrder> find(String orderId) {
        return order != null && order.orderId().equals(orderId) ? Optional.of(order) : Optional.empty();
    }
    @Override public Optional<WorkOrder> findByPlan(String planId) {
        return order != null && order.planId().equals(planId) ? Optional.of(order) : Optional.empty();
    }
    @Override public WorkOrder restore(String orderId, Map<String, String> params) { return order; }
    @Override public WorkOrder reevaluate(String orderId) { reevaluateCalls++; return order; }
    @Override public WorkOrder replan(String orderId) {
        replanCalls++;
        if (replanned != null) { order = replanned; if (replannedModel != null) model = replannedModel; }
        return order;
    }
    @Override public List<SupplyClaim> ensureProduction(String orderId) { ensureCalls++; return claims; }
    @Override public List<SupplyClaim> consumeClaims(String orderId, Collection<ItemKey> keys) {
        consumeCalls++;
        List<SupplyClaim> next = new ArrayList<>();
        for (SupplyClaim c : claims) {
            if (keys.contains(c.key()) && c.state() == ClaimState.AVAILABLE) {
                next.add(new SupplyClaim(c.claimId(), c.parentTaskId(), c.childTaskId(), c.key(), c.amount(),
                        0L, c.amount(), ClaimState.CONSUMED, c.deliveryStorage(), 7L));
            } else next.add(c);
        }
        claims = next;
        return claims;
    }
    @Override public List<SupplyClaim> releaseClaims(String orderId, String reasonKey) { releaseCalls++; return claims; }
    @Override public List<SupplyClaim> claimsOf(String orderId) { return claims; }
    @Override public ProjectionModel currentModel() { return model; }
}

final class FakePlanSource implements BuildDriverEngine.PlanSource {
    BuildPlan plan;
    BuildSite site;
    FakePlanSource(BuildPlan plan) { this.plan = plan; this.site = P090Fixtures.site(plan); }
    @Override public BuildPlan plan(WorkOrder order) { return plan; }
    @Override public BuildSite site(WorkOrder order) { return site; }
}

final class FakeWorld implements BuildWorldView {
    long revision = 7L;
    final Map<GridPos, BlockIdentity> blocks = new HashMap<>();
    final Set<GridPos> unloaded = new HashSet<>();
    final Map<GridPos, String> cables = new HashMap<>();
    final Map<GridPos, Integer> connections = new HashMap<>();
    @Override public boolean chunkLoaded(GridPos pos) { return !unloaded.contains(pos); }
    @Override public BlockIdentity blockAt(GridPos pos) {
        return blocks.getOrDefault(pos, new BlockIdentity("minecraft:air", 0, null));
    }
    @Override public boolean isReplaceable(GridPos pos) { return true; }
    @Override public String cableIdAt(GridPos pos) { return cables.getOrDefault(pos, ""); }
    @Override public int connectionsAt(GridPos pos) { return connections.getOrDefault(pos, 0); }
    @Override public long revision() { return revision; }
}

final class FakeFormation implements FormationVerifier {
    FormationState state = FormationState.FORMED;
    int calls;
    @Override public FormationResult verify(StructureSpec spec, BuildSite site, int copyIndex, BuildWorldView view) {
        calls++;
        List<FormationIssue> issues = state == FormationState.FORMED ? List.of()
                : List.of(new FormationIssue("RTS-BLD-012", site.anchorCell(), "missing"));
        return new FormationResult(state, site.anchorCell(), issues, "fake-formation");
    }
}

final class FakeContext implements TaskContext {
    final TaskId id = new TaskId(new UUID(0, 200));
    final TaskSpec spec;
    long tick;
    final List<Instruction> requested = new ArrayList<>();
    final List<TaskProgress> progress = new ArrayList<>();
    final List<String> awaits = new ArrayList<>();
    boolean complete, acceptRequests = true;
    TaskFailure failure;
    long seq;
    FakeContext(String orderId) {
        spec = new TaskSpec(BuildTaskKinds.BUILD, BuildTaskKinds.TITLE_KEY, null, Map.of("orderId", orderId));
    }
    @Override public TaskId taskId() { return id; }
    @Override public TaskSpec spec() { return spec; }
    @Override public TaskView view() {
        return new TaskView(id, spec, TaskState.RUNNING, new TaskProgress(0, 0, "test"), 1L, null, List.of(), null);
    }
    @Override public long tick() { return tick; }
    @Override public RtsServices services() { return null; }
    @Override public InstructionId newInstructionId() { return new InstructionId(new UUID(0, ++seq)); }
    @Override public boolean requestInstruction(Instruction instruction) {
        if (!acceptRequests) return false;
        requested.add(instruction);
        return true;
    }
    @Override public void reportProgress(TaskProgress p) { progress.add(p); }
    @Override public void await(String reasonKey, long wakeAtTick) { awaits.add(reasonKey); }
    @Override public void wake() { }
    @Override public void complete() { complete = true; }
    @Override public void fail(TaskFailure f) { failure = f; }
}

final class FakeDiagnostics implements DiagnosticSink {
    final List<DiagnosticEvent> events = new ArrayList<>();
    @Override public void emit(DiagnosticEvent event) { events.add(event); }
}

final class BuildDriverStageTest {
    private static BuildDriverEngine engine(FakeOrders orders, FakePlanSource plans, FakeWorld world,
            FakeFormation formation) {
        return new BuildDriverEngine(orders, plans, world, formation, BuildDriverDiagnostics.noop());
    }
    private static InstructionResult completed(FakeContext ctx) {
        Instruction instruction = ctx.requested.get(ctx.requested.size() - 1);
        return InstructionResult.terminal(instruction.id(), InstructionStatus.COMPLETED, "",
                "rts.architect.build.driver.test.completed", instruction.args(), ctx.tick);
    }
    private static void fillWorld(FakeWorld world, BuildPlan plan) {
        for (BuildStep step : plan.steps()) for (PlacementCell cell : step.cells())
            world.blocks.put(cell.target(), new BlockIdentity(cell.expectedBlockId(), cell.expectedMeta(), null));
    }

    @Test
    void multiStageDispatchesOneInstructionAtATimeAndCompletesAfterReadback() {
        BuildPlan plan = P090Fixtures.plan("p-stage", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 1, Set.of(), Map.of()),
                P090Fixtures.step(1, BuildStepKind.PLACE, 1, Set.of(0), Map.of())));
        ProjectionModel model = P090Fixtures.model(plan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        WorkOrder order = P090Fixtures.order("o-stage", plan, model);
        FakeOrders orders = new FakeOrders(order, model);
        FakePlanSource plans = new FakePlanSource(plan);
        FakeWorld world = new FakeWorld(); fillWorld(world, plan);
        FakeFormation formation = new FakeFormation();
        BuildDriverEngine engine = engine(orders, plans, world, formation);
        FakeContext ctx = new FakeContext("o-stage");
        engine.onStart(ctx);
        assertEquals(1, orders.ensureCalls);
        ctx.tick = 1L; engine.onTick(ctx);
        assertEquals(1, ctx.requested.size());
        Instruction first = ctx.requested.get(0);
        assertEquals(BuildInstructionKinds.PLACE, first.kind());
        assertEquals(8, first.args().size());
        assertEquals(0, engine.state(ctx.id).orElseThrow().stageIndex);
        assertEquals(0, engine.state(ctx.id).orElseThrow().stepIndex);
        ctx.tick = 1L; engine.onTick(ctx);
        assertEquals(1, ctx.requested.size(), "same tick is deduplicated");
        engine.onInstructionResult(ctx, completed(ctx));
        assertFalse(ctx.complete);
        assertEquals(1, engine.state(ctx.id).orElseThrow().stageIndex);
        ctx.tick = 2L; engine.onTick(ctx);
        assertEquals(2, ctx.requested.size());
        engine.onInstructionResult(ctx, completed(ctx));
        assertTrue(ctx.complete);
        assertEquals(0, formation.calls, "no structures means no formation verifier call");
        assertEquals(2, ctx.progress.get(ctx.progress.size() - 1).done());
        assertEquals(2, ctx.progress.get(ctx.progress.size() - 1).total());
        assertNull(ctx.failure);
    }

    @Test
    void materialGateWaitsPendingConsumesAvailableBlocksLostAndUnknown() {
        BuildPlan plan = P090Fixtures.plan("p-mat", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 1, Set.of(), Map.of(P090Fixtures.IRON, 2))));
        ProjectionModel model = P090Fixtures.model(plan, ProjectionStatus.MISSING_MATERIAL,
                Map.of(P090Fixtures.IRON, 2), Map.of(), true);
        WorkOrder order = P090Fixtures.order("o-mat", plan, model);
        BuildMaterialGate gate = new BuildMaterialGate();
        BuildMaterialGate.Decision pending = gate.evaluate(order,
                List.of(P090Fixtures.claim(P090Fixtures.IRON, ClaimState.PENDING, 2)));
        assertTrue(pending.waitRequired());
        assertFalse(pending.ready());
        assertFalse(pending.blocked());
        BuildMaterialGate.Decision available = gate.evaluate(order,
                List.of(P090Fixtures.claim(P090Fixtures.IRON, ClaimState.AVAILABLE, 2)));
        assertTrue(available.ready());
        assertEquals(List.of(P090Fixtures.IRON), available.consumeKeys());
        BuildMaterialGate.Decision lost = gate.evaluate(order,
                List.of(P090Fixtures.claim(P090Fixtures.IRON, ClaimState.LOST, 2)));
        assertTrue(lost.blocked());
        assertEquals("RTS-BLD-033", lost.code());
        BuildMaterialGate.Decision consumed = gate.evaluate(order,
                List.of(P090Fixtures.claim(P090Fixtures.IRON, ClaimState.CONSUMED, 2)));
        assertTrue(consumed.ready());
        assertTrue(consumed.consumeKeys().isEmpty());
        ProjectionModel unknown = P090Fixtures.model(plan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), false);
        WorkOrder unknownOrder = P090Fixtures.order("o-unknown", plan, unknown);
        BuildMaterialGate.Decision unknownDecision = gate.evaluate(unknownOrder, List.of());
        assertTrue(unknownDecision.waitRequired());
        assertEquals("RTS-BLD-033", unknownDecision.code());
    }

    @Test
    void stepGateChecksProtectionDimensionRevisionAndUnloadedChunks() {
        BuildPlan plan = P090Fixtures.plan("p-gate", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 1, Set.of(), Map.of())));
        WorkOrder order = P090Fixtures.order("o-gate", plan,
                P090Fixtures.model(plan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true));
        BuildStep step = plan.steps().get(0);
        BuildStage stage = order.stages().get(0);
        BuildStepGate gate = new BuildStepGate();
        FakeWorld world = new FakeWorld();
        ProjectionModel blocked = P090Fixtures.model(plan, ProjectionStatus.BLOCKED, Map.of(), Map.of(), true);
        BuildStepGate.Decision denied = gate.evaluate(order, stage, step, blocked, world, 1L);
        assertFalse(denied.allowed());
        assertEquals("RTS-BLD-017", denied.code());
        ProjectionModel out = P090Fixtures.model(plan, ProjectionStatus.OUT_OF_RANGE, Map.of(), Map.of(), true);
        assertEquals("RTS-BLD-032", gate.evaluate(order, stage, step, out, world, 1L).code());
        ProjectionModel dim = P090Fixtures.model(plan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        // A projection with a different dimension is rejected before any world read.
        ProjectionModel wrongDim = new ProjectionModel(dim.planId(), dim.planHash(), dim.worldRevision(), 1,
                dim.cells(), dim.required(), dim.available(), dim.missing(), dim.blocked(), dim.stale(),
                dim.materialKnown(), dim.issues(), dim.summary(), dim.modelHash());
        assertEquals("RTS-BLD-015", gate.evaluate(order, stage, step, wrongDim, world, 1L).code());
        world.unloaded.add(step.cells().get(0).target());
        BuildStepGate.Decision unloaded = gate.evaluate(order, stage, step, dim, world, 1L);
        assertTrue(unloaded.waitRequired());
        assertEquals("RTS-BLD-016", unloaded.code());
        world.unloaded.clear(); world.revision = 8L;
        assertEquals("RTS-BLD-035", gate.evaluate(order, stage, step, dim, world, 1L).code());
    }

    @Test
    void stageMachineRejectsIllegalTransitionsAndPolicyBoundsTimeout() {
        BuildStageMachine machine = new BuildStageMachine();
        assertEquals(BuildStageMachine.State.IDLE, machine.state());
        assertTrue(machine.transition(BuildStageMachine.State.DISPATCHING));
        assertFalse(machine.transition(BuildStageMachine.State.IDLE));
        assertTrue(machine.transition(BuildStageMachine.State.AWAITING_RESULT));
        assertTrue(machine.transition(BuildStageMachine.State.VERIFYING));
        assertTrue(machine.transition(BuildStageMachine.State.STAGE_DONE));
        assertTrue(machine.transition(BuildStageMachine.State.ACCEPTED));
        assertTrue(machine.isTerminal());
        assertFalse(machine.transition(BuildStageMachine.State.DISPATCHING));
        BuildStep one = P090Fixtures.step(0, BuildStepKind.PLACE, 1, Set.of(), Map.of());
        assertEquals(120, BuildDriverPolicy.timeoutTicks(one));
        BuildStep many = P090Fixtures.step(0, BuildStepKind.PLACE, 200, Set.of(), Map.of());
        assertEquals(2400, BuildDriverPolicy.timeoutTicks(many));
        assertEquals(2, BuildDriverPolicy.MAX_STEP_RETRIES);
        assertEquals(20, BuildDriverPolicy.STEP_RETRY_BACKOFF_TICKS);
    }
}
