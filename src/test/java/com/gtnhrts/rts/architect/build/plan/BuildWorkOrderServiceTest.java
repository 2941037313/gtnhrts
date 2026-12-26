package com.gtnhrts.rts.architect.build.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.ledger.ClaimState;
import com.gtnhrts.rts.api.ledger.SupplyClaim;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.RtsContext;
import com.gtnhrts.rts.api.module.ServiceRegistry;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.build.plan.*;
import com.gtnhrts.rts.archcore.projection.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class P089TestFixtures {
    static final ItemKey IRON = ItemKey.of("test:iron", 0, "");
    static final GridPos ORIGIN = new GridPos(0, 0, 0);
    static final Pivot PIVOT = new Pivot(ORIGIN);
    static final Transform TRANSFORM = new Transform(Face.EAST, Face.UP, 0);
    static final ArraySpec ARRAY = new ArraySpec(1, 1, 1, new GridPos(1, 0, 0), false);
    static final TaskId PARENT = new TaskId(new UUID(0, 900));

    static PlacementCell cell(int x) {
        return new PlacementCell(new GridPos(x, 0, 0), ORIGIN, 0, CellAction.PLACE, "test:block", 0,
                Map.of(), StructureRole.CASING, "g" + (x / 16));
    }

    static BuildStep step(int index, Set<Integer> deps, int cells, Map<ItemKey, Integer> cost) {
        List<PlacementCell> list = new ArrayList<>();
        for (int i = 0; i < cells; i++) list.add(cell(index * 16 + i));
        return new BuildStep(index, BuildStepKind.PLACE, list, deps, false, cost);
    }

    static BuildPlan plan(String id, long rev, List<BuildStep> steps) {
        return new BuildPlan(id, "source-" + id, 0, ORIGIN, PIVOT, TRANSFORM, ARRAY, steps,
                Map.of(IRON, 1), List.of(), "planhash-" + id, rev);
    }

    static BuildPlan singlePlan(String id, long rev, int ironCost) {
        return plan(id, rev, List.of(step(0, Set.of(), 1, Map.of(IRON, ironCost))));
    }

    static BuildSite site(BuildPlan plan) {
        return new BuildSite("site-1", plan.dimension(), plan.anchorCell(), plan.anchorCell(), plan.anchorCell(),
                plan.worldRevision(), plan.worldRevision(), true);
    }

    static Blueprint blueprint() {
        return new Blueprint("bp-1", "test blueprint", new BlueprintMeta("test", BlueprintFormat.values()[0], 1,
                "source-blueprint", 0, 0, List.of()), new GridPos(1, 1, 1), Map.of(),
                new BlueprintAnchor(PIVOT, Optional.empty()), List.of());
    }

    static BuildWorkOrderContext context(String orderId, BuildPlan plan, StagePolicy policy) {
        return new BuildWorkOrderContext(orderId, blueprint(), site(plan), policy, PARENT, CancelToken.none());
    }
}

class FakeRuntime implements WorkOrderRuntime {
    final com.gtnhrts.rts.api.build.BuildPlan plan;
    com.gtnhrts.rts.api.build.BuildPlan replanPlan;
    com.gtnhrts.rts.api.build.BuildPlan recoveryPlan;
    Map<ItemKey, Integer> stock = new LinkedHashMap<>();
    boolean known = true;
    long tick = 50L;
    int planCalls, projectionCalls, replanCalls, recoveryCalls;
    ProjectionModel lastModel;

    FakeRuntime(com.gtnhrts.rts.api.build.BuildPlan plan) { this.plan = plan; }

    @Override public com.gtnhrts.rts.api.build.BuildPlan plan(Blueprint blueprint, BuildSite site, CancelToken cancel) {
        planCalls++;
        return plan;
    }

    @Override public ProjectionRequest projection(String orderId, com.gtnhrts.rts.api.build.BuildPlan plan,
            BuildSite site, long tick) {
        projectionCalls++;
        ProjectionWorld world = new ProjectionWorld() {
            @Override public int dimension() { return plan.dimension(); }
            @Override public long worldRevision() { return plan.worldRevision(); }
            @Override public boolean chunkLoaded(GridPos pos) { return true; }
            @Override public BlockIdentity blockAt(GridPos pos) { return new BlockIdentity("minecraft:air", 0, null); }
            @Override public boolean isReplaceable(GridPos pos) { return true; }
            @Override public boolean configObservable(GridPos pos) { return true; }
            @Override public Map<String, String> configAt(GridPos pos) { return Map.of(); }
        };
        ProtectionPolicy protection = (pos, action, revision) ->
                new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, "allow");
        return new ProjectionRequest(plan, site, world, protection, ProjectionOccupancy.none(),
                new ProjectionStock(stock, known, tick), new ProjectionConfig(P089TestFixtures.ORIGIN, -1, ""));
    }

    @Override public com.gtnhrts.rts.api.build.BuildPlan replan(WorkOrder order, long tick) {
        replanCalls++;
        return replanPlan;
    }

    @Override public com.gtnhrts.rts.api.build.BuildPlan planForRecovery(String orderId,
            Map<String, String> taskParams, long tick) {
        recoveryCalls++;
        return recoveryPlan;
    }

    @Override public long tick() { return tick; }
}

final class FakeTasks implements TaskService {
    static final class Rec {
        TaskSpec spec;
        TaskState state = TaskState.DRAFT;
        long revision = 1L;
        TaskId id;
        Rec(TaskId id, TaskSpec spec) { this.id = id; this.spec = spec; }
    }
    final LinkedHashMap<TaskId, Rec> records = new LinkedHashMap<>();
    long seq;
    int createCalls, applyCalls, cancelCalls, startCalls;
    boolean failNextCreate, failNextStart, failNextCancel;
    TaskId lastCreated;

    @Override public TaskOutcome create(TaskSpec spec) {
        createCalls++;
        if (failNextCreate) {
            failNextCreate = false;
            return rejected(TaskAction.CREATE, TaskState.DRAFT, 0L);
        }
        TaskId id = new TaskId(new UUID(0, ++seq));
        Rec rec = new Rec(id, spec);
        records.put(id, rec);
        lastCreated = id;
        return new TaskOutcome(true, id, TaskAction.CREATE, TaskState.DRAFT, 1L, null);
    }

    @Override public TaskOutcome apply(TaskId id, TaskAction action, long expectedRevision) {
        applyCalls++;
        Rec rec = records.get(id);
        if (rec == null || rec.revision != expectedRevision) return rejected(action, TaskState.DRAFT, 0L);
        if (action == TaskAction.START) {
            startCalls++;
            if (failNextStart) {
                failNextStart = false;
                return rejected(action, rec.state, expectedRevision);
            }
            if (rec.state != TaskState.DRAFT && rec.state != TaskState.READY)
                return rejected(action, rec.state, expectedRevision);
            rec.state = TaskState.READY;
            rec.revision++;
            return new TaskOutcome(true, id, action, rec.state, rec.revision, null);
        }
        if (action == TaskAction.CANCEL) {
            cancelCalls++;
            if (failNextCancel) {
                failNextCancel = false;
                return rejected(action, rec.state, expectedRevision);
            }
            if (rec.state.isTerminal()) return rejected(action, rec.state, expectedRevision);
            rec.state = TaskState.CANCELLED;
            rec.revision++;
            return new TaskOutcome(true, id, action, rec.state, rec.revision, null);
        }
        return rejected(action, rec.state, expectedRevision);
    }

    private static TaskOutcome rejected(TaskAction action, TaskState state, long revision) {
        return new TaskOutcome(false, null, action, state, revision,
                new TaskFailure("RTS-CORE-003", "rts.core.task.illegal-transition", Map.of("reason", "test"), false));
    }

    @Override public Optional<TaskView> find(TaskId id) {
        Rec rec = records.get(id);
        if (rec == null) return Optional.empty();
        return Optional.of(new TaskView(id, rec.spec, rec.state, new TaskProgress(0, 1, "test.progress"),
                rec.revision, null, List.of(), null));
    }

    @Override public List<TaskView> list(TaskFilter filter) {
        List<TaskView> out = new ArrayList<>();
        for (TaskId id : records.keySet()) {
            TaskView view = find(id).orElseThrow();
            if (filter.kind() != null && !filter.kind().equals(view.spec().kind())) continue;
            if (!filter.states().isEmpty() && !filter.states().contains(view.state())) continue;
            if (filter.parent() != null && !filter.parent().equals(view.spec().parent())) continue;
            out.add(view);
        }
        return out;
    }

    void failTask(TaskId id) {
        Rec rec = records.get(id);
        rec.state = TaskState.FAILED;
        rec.revision++;
    }

    @Override public TaskOutcome reorder(TaskId parentOrNull, List<TaskId> orderedChildren, long expectedRevision) {
        throw new UnsupportedOperationException("not used");
    }
    @Override public TaskGroup rootGroup() { throw new UnsupportedOperationException("not used"); }
    @Override public TaskGroup group(TaskId parentId) { throw new UnsupportedOperationException("not used"); }
}

final class FakeClaimsLedger implements com.gtnhrts.rts.api.ledger.ReservationLedger {
    final LinkedHashMap<com.gtnhrts.rts.api.ledger.ReservationId, com.gtnhrts.rts.api.ledger.SupplyClaim> claims =
            new LinkedHashMap<>();
    long seq;
    int createClaimCalls, consumeClaimCalls, releaseClaimCalls, deliverClaimCalls;
    boolean failNextCreateClaim, failNextConsume, failNextRelease;
    static final com.gtnhrts.rts.api.storage.StorageId STORAGE =
            new com.gtnhrts.rts.api.storage.StorageId("test:storage");

    @Override public com.gtnhrts.rts.api.ledger.SupplyClaim createClaim(TaskId parent, TaskId child,
            com.gtnhrts.rts.api.resource.ResourceKey key, long amount, long tick) {
        createClaimCalls++;
        if (failNextCreateClaim) {
            failNextCreateClaim = false;
            throw new com.gtnhrts.rts.api.ledger.ReservationDeniedException("RTS-RES-014", "test.claim-denied");
        }
        com.gtnhrts.rts.api.ledger.ReservationId id = new com.gtnhrts.rts.api.ledger.ReservationId(new UUID(0, ++seq));
        com.gtnhrts.rts.api.ledger.SupplyClaim claim = new com.gtnhrts.rts.api.ledger.SupplyClaim(id, parent, child,
                key, amount, 0L, 0L, com.gtnhrts.rts.api.ledger.ClaimState.PENDING, null, tick);
        claims.put(id, claim);
        return claim;
    }

    @Override public com.gtnhrts.rts.api.ledger.SupplyClaim deliverClaim(
            com.gtnhrts.rts.api.ledger.ReservationId id, long amount,
            com.gtnhrts.rts.api.storage.StorageId storageId, long tick) {
        deliverClaimCalls++;
        com.gtnhrts.rts.api.ledger.SupplyClaim c = claims.get(id);
        long delivered = c.deliveredAmount() + amount;
        com.gtnhrts.rts.api.ledger.SupplyClaim next = new com.gtnhrts.rts.api.ledger.SupplyClaim(id,
                c.parentTaskId(), c.childTaskId(), c.key(), c.amount(), delivered, c.consumedAmount(),
                com.gtnhrts.rts.api.ledger.ClaimState.AVAILABLE, storageId, tick);
        claims.put(id, next);
        return next;
    }

    @Override public com.gtnhrts.rts.api.ledger.SupplyClaim consumeClaim(
            com.gtnhrts.rts.api.ledger.ReservationId id, long amount, long tick) {
        consumeClaimCalls++;
        if (failNextConsume) {
            failNextConsume = false;
            throw new com.gtnhrts.rts.api.ledger.ReservationDeniedException("RTS-RES-014", "test.consume-denied");
        }
        com.gtnhrts.rts.api.ledger.SupplyClaim c = claims.get(id);
        long delivered = c.deliveredAmount() - amount;
        long consumed = c.consumedAmount() + amount;
        com.gtnhrts.rts.api.ledger.ClaimState state = consumed == c.amount()
                ? com.gtnhrts.rts.api.ledger.ClaimState.CONSUMED
                : com.gtnhrts.rts.api.ledger.ClaimState.AVAILABLE;
        com.gtnhrts.rts.api.ledger.SupplyClaim next = new com.gtnhrts.rts.api.ledger.SupplyClaim(id,
                c.parentTaskId(), c.childTaskId(), c.key(), c.amount(), delivered, consumed, state,
                c.deliveryStorage(), tick);
        claims.put(id, next);
        return next;
    }

    @Override public com.gtnhrts.rts.api.ledger.SupplyClaim releaseClaim(
            com.gtnhrts.rts.api.ledger.ReservationId id, long amount, String reasonKey, long tick) {
        releaseClaimCalls++;
        if (failNextRelease) {
            failNextRelease = false;
            throw new com.gtnhrts.rts.api.ledger.ReservationDeniedException("RTS-RES-014", "test.release-denied");
        }
        com.gtnhrts.rts.api.ledger.SupplyClaim c = claims.get(id);
        com.gtnhrts.rts.api.ledger.SupplyClaim next = new com.gtnhrts.rts.api.ledger.SupplyClaim(id,
                c.parentTaskId(), c.childTaskId(), c.key(), c.amount(), c.deliveredAmount(), c.consumedAmount(),
                com.gtnhrts.rts.api.ledger.ClaimState.RELEASED, c.deliveryStorage(), tick);
        claims.put(id, next);
        return next;
    }

    @Override public com.gtnhrts.rts.api.ledger.SupplyClaim loseClaim(
            com.gtnhrts.rts.api.ledger.ReservationId id, long amount, String reasonKey, long tick) {
        com.gtnhrts.rts.api.ledger.SupplyClaim c = claims.get(id);
        com.gtnhrts.rts.api.ledger.SupplyClaim next = new com.gtnhrts.rts.api.ledger.SupplyClaim(id,
                c.parentTaskId(), c.childTaskId(), c.key(), c.amount(), c.deliveredAmount(), c.consumedAmount(),
                com.gtnhrts.rts.api.ledger.ClaimState.LOST, c.deliveryStorage(), tick);
        claims.put(id, next);
        return next;
    }

    @Override public Optional<com.gtnhrts.rts.api.ledger.SupplyClaim> findClaim(
            com.gtnhrts.rts.api.ledger.ReservationId id) {
        return Optional.ofNullable(claims.get(id));
    }

    @Override public List<com.gtnhrts.rts.api.ledger.SupplyClaim> claimsOfParent(TaskId parent) {
        List<com.gtnhrts.rts.api.ledger.SupplyClaim> out = new ArrayList<>();
        for (com.gtnhrts.rts.api.ledger.SupplyClaim c : claims.values())
            if (parent.equals(c.parentTaskId())) out.add(c);
        return out;
    }

    @Override public void rebuild(long tick) { throw new UnsupportedOperationException("not used"); }
    @Override public void observe(com.gtnhrts.rts.api.storage.StorageSnapshot snapshot) { throw new UnsupportedOperationException("not used"); }
    @Override public com.gtnhrts.rts.api.ledger.Reservation reserve(
            com.gtnhrts.rts.api.ledger.ReservationRequest request, long tick) { throw new UnsupportedOperationException("not used"); }
    @Override public com.gtnhrts.rts.api.ledger.Reservation markLoaded(
            com.gtnhrts.rts.api.ledger.ReservationId id, long amount, long tick) { throw new UnsupportedOperationException("not used"); }
    @Override public com.gtnhrts.rts.api.ledger.Reservation confirm(
            com.gtnhrts.rts.api.ledger.ReservationId id, long amount, long tick) { throw new UnsupportedOperationException("not used"); }
    @Override public com.gtnhrts.rts.api.ledger.Reservation release(
            com.gtnhrts.rts.api.ledger.ReservationId id, long amount, String reasonKey, long tick) { throw new UnsupportedOperationException("not used"); }
    @Override public com.gtnhrts.rts.api.ledger.Reservation markLost(
            com.gtnhrts.rts.api.ledger.ReservationId id, long amount, String reasonKey, long tick) { throw new UnsupportedOperationException("not used"); }
    @Override public long available(com.gtnhrts.rts.api.resource.ResourceKey key,
            com.gtnhrts.rts.api.resource.MatchMode match, long tick) { throw new UnsupportedOperationException("not used"); }
    @Override public Optional<com.gtnhrts.rts.api.ledger.Reservation> findReservation(
            com.gtnhrts.rts.api.ledger.ReservationId id) { return Optional.empty(); }
    @Override public List<com.gtnhrts.rts.api.ledger.Reservation> reservations(TaskId taskId) { return List.of(); }
    @Override public void noteInFlight(InstructionId id, com.gtnhrts.rts.api.resource.ResourceKey key,
            long amount, long tick) { throw new UnsupportedOperationException("not used"); }
    @Override public void clearInFlight(InstructionId id, long tick) { throw new UnsupportedOperationException("not used"); }
}

final class TestProductionBinding implements MaterialProductionBinding {
    final Map<String, String> extra = new LinkedHashMap<>();
    int calls;
    TestProductionBinding() { extra.put("recipe", "test:recipe"); }
    @Override public TaskKind taskKind() { return TaskKind.of("test.production"); }
    @Override public String titleKey() { return "rts.test.production.title"; }
    @Override public Map<String, String> params(ProductionNeed need, String orderId) {
        calls++;
        return extra;
    }
}

final class BuildWorkOrderServiceTest {
    @Test
    void createBuildsDraftTaskWithFrozenParamsAndIsIdempotent() {
        BuildPlan plan = P089TestFixtures.singlePlan("p1", 7L, 1);
        FakeRuntime runtime = new FakeRuntime(plan);
        runtime.stock.put(P089TestFixtures.IRON, 5);
        FakeTasks tasks = new FakeTasks();
        FakeClaimsLedger ledger = new FakeClaimsLedger();
        BuildWorkOrderService service = new BuildWorkOrderService(runtime, tasks, ledger);
        WorkOrder order = service.create(P089TestFixtures.context("order-1", plan, StagePolicy.defaults()));
        assertEquals(1, tasks.createCalls);
        assertEquals(1, tasks.records.size());
        FakeTasks.Rec build = tasks.records.get(order.taskId());
        assertNotNull(build);
        assertEquals(BuildTaskKinds.BUILD, build.spec.kind());
        assertEquals(BuildTaskKinds.TITLE_KEY, build.spec.titleKey());
        assertEquals(P089TestFixtures.PARENT, build.spec.parent());
        assertTrue(build.spec.titleKey().startsWith("rts."));
        assertEquals(TaskState.DRAFT, build.state);
        assertEquals(Map.of("orderId", "order-1", "blueprintId", "source-p1", "siteId", "site-1",
                        "dimension", "0", "anchor", "0,0,0", "sourceHash", "source-p1"), new LinkedHashMap<>(build.spec.params()));
        assertEquals("order-1", order.orderId());
        assertEquals(plan.planId(), order.planId());
        assertEquals(plan.planHash(), order.planHash());
        assertEquals("source-p1", order.blueprintId());
        assertEquals("source-p1", order.sourceHash());
        assertEquals(0, order.dimension());
        assertEquals(P089TestFixtures.ORIGIN, order.anchorCell());
        assertEquals(7L, order.worldRevision());
        assertFalse(order.stale());
        assertEquals(1, order.stages().size());
        assertTrue(order.deferredSteps().isEmpty());
        assertTrue(order.productionNeeds().isEmpty());
        assertTrue(order.orderHash().matches("[0-9a-f]{64}"));
        assertTrue(service.find("order-1").isPresent());
        assertEquals(order, service.findByPlan("p1").orElseThrow());
        assertTrue(service.currentModel().isPresent());
        assertEquals(1, runtime.planCalls);
        assertTrue(service.claimsOf("order-1").isEmpty());
        assertEquals(0, tasks.startCalls);
        assertEquals(0, ledger.createClaimCalls);

        WorkOrder duplicate = service.create(P089TestFixtures.context("order-1", plan, StagePolicy.defaults()));
        assertEquals(order, duplicate);
        assertEquals(1, tasks.createCalls);
        assertEquals(1, tasks.records.size());

        // Use a runtime that changes its plan answer for the same orderId.
        WorkOrderConflictAssert.assertConflict(() -> {
            FakeRuntime mutable = new FakeRuntime(plan) {
                int calls;
                @Override public BuildPlan plan(Blueprint blueprint, BuildSite site, CancelToken cancel) {
                    calls++;
                    return calls == 1 ? plan : P089TestFixtures.singlePlan("p2", 7L, 1);
                }
            };
            mutable.stock.put(P089TestFixtures.IRON, 5);
            BuildWorkOrderService svc = new BuildWorkOrderService(mutable, tasks, ledger);
            svc.create(P089TestFixtures.context("order-conflict", plan, StagePolicy.defaults()));
            svc.create(P089TestFixtures.context("order-conflict", plan, StagePolicy.defaults()));
        });
    }

    @Test
    void reevaluateRecomputesSamePlanFromFreshProjectionWithoutNewTask() {
        BuildPlan plan = P089TestFixtures.singlePlan("p-re", 7L, 4);
        FakeRuntime runtime = new FakeRuntime(plan);
        runtime.stock.put(P089TestFixtures.IRON, 6);
        FakeTasks tasks = new FakeTasks();
        FakeClaimsLedger ledger = new FakeClaimsLedger();
        BuildWorkOrderService service = new BuildWorkOrderService(runtime, tasks, ledger);
        WorkOrder initial = service.create(P089TestFixtures.context("order-re", plan, StagePolicy.defaults()));
        assertTrue(initial.productionNeeds().isEmpty());
        ProjectionModel firstModel = service.currentModel().orElseThrow();
        assertEquals(1, tasks.createCalls);

        runtime.stock.put(P089TestFixtures.IRON, 1);
        WorkOrder reevaluated = service.reevaluate("order-re");
        assertEquals(plan.planId(), reevaluated.planId());
        assertEquals(plan.planHash(), reevaluated.planHash());
        assertEquals(initial.taskId(), reevaluated.taskId());
        assertEquals(initial.taskId(), service.find("order-re").orElseThrow().taskId());
        assertEquals(1, tasks.createCalls, "reevaluate does not create another build task");
        assertEquals(1, runtime.planCalls, "reevaluate does not call runtime.plan/BuildPlanner");
        assertEquals(2, runtime.projectionCalls);
        assertNotEquals(firstModel, service.currentModel().orElseThrow());
        assertEquals(3, reevaluated.productionNeeds().get(0).amount());
        assertNotEquals(initial.orderHash(), reevaluated.orderHash());
        assertFalse(initial.productionNeeds().size() > 0, "previous immutable order is unchanged");

        runtime.known = false;
        WorkOrder unknown = service.reevaluate("order-re");
        assertFalse(unknown.materialKnown());
        assertTrue(unknown.productionNeeds().isEmpty());
        assertTrue(unknown.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-033")
                && i.detail().equals("stock-unknown")));
        assertEquals(1, tasks.createCalls);
    }

    @Test
    void replanCreatesNewIdentityAndMarksSupersededPlanStale035() {
        BuildPlan oldPlan = P089TestFixtures.singlePlan("p-old", 7L, 2);
        BuildPlan newPlan = P089TestFixtures.singlePlan("p-new", 9L, 4);
        FakeRuntime runtime = new FakeRuntime(oldPlan);
        runtime.replanPlan = newPlan;
        runtime.stock.put(P089TestFixtures.IRON, 0);
        FakeTasks tasks = new FakeTasks();
        FakeClaimsLedger ledger = new FakeClaimsLedger();
        TestProductionBinding binding = new TestProductionBinding();
        BuildWorkOrderService service = new BuildWorkOrderService(runtime, tasks, ledger, binding);
        WorkOrder old = service.create(P089TestFixtures.context("order-replan", oldPlan, StagePolicy.defaults()));
        assertEquals(1, old.productionNeeds().size());
        List<SupplyClaim> claims = service.ensureProduction("order-replan");
        assertEquals(1, claims.size());
        assertEquals(ClaimState.PENDING, claims.get(0).state());
        TaskId oldChild = claims.get(0).childTaskId();
        assertEquals(TaskState.READY, tasks.find(oldChild).orElseThrow().state());
        runtime.replanPlan = newPlan;
        runtime.tick = 60L;
        runtime.stock.put(P089TestFixtures.IRON, 0);
        WorkOrder replanned = service.replan("order-replan");
        assertEquals(old.orderId(), replanned.orderId());
        assertEquals(old.taskId(), replanned.taskId());
        assertNotEquals(old.planId(), replanned.planId());
        assertNotEquals(old.planHash(), replanned.planHash());
        assertNotEquals(old.orderHash(), replanned.orderHash());
        assertEquals(9L, replanned.worldRevision());
        assertEquals(1, runtime.replanCalls);
        assertEquals(old.orderId(), service.find("order-replan").orElseThrow().orderId());
        WorkOrder superseded = service.findByPlan("p-old").orElseThrow();
        assertTrue(superseded.stale());
        assertTrue(superseded.stages().isEmpty());
        assertTrue(superseded.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-035")
                && i.detail().equals("superseded-by:p-new")));
        assertEquals(replanned, service.findByPlan("p-new").orElseThrow());
        assertEquals(TaskState.CANCELLED, tasks.find(oldChild).orElseThrow().state());
        List<SupplyClaim> after = service.claimsOf("order-replan");
        assertEquals(2, after.size());
        assertTrue(after.stream().anyMatch(c -> c.claimId().equals(claims.get(0).claimId())
                && c.state() == ClaimState.RELEASED));
        SupplyClaim replacement = after.stream().filter(c -> c.state() == ClaimState.PENDING).findFirst().orElseThrow();
        assertEquals(4L, replacement.amount());
        assertNotEquals(claims.get(0).claimId(), replacement.claimId());
        assertEquals(TaskState.READY, tasks.find(replacement.childTaskId()).orElseThrow().state());
        assertThrows(IllegalStateException.class, () -> {
            runtime.replanPlan = oldPlan;
            service.replan("order-replan");
        });
        assertEquals(60L, runtime.tick());
        assertTrue(service.currentModel().isPresent());
    }

    @Test
    void restoreUsesFreshRecoveryPlanAndDiscardOnlyClearsMemory() {
        BuildPlan original = P089TestFixtures.singlePlan("p-first", 7L, 2);
        FakeRuntime runtime = new FakeRuntime(original);
        runtime.tick = 70L;
        FakeTasks tasks = new FakeTasks();
        FakeClaimsLedger ledger = new FakeClaimsLedger();
        TestProductionBinding binding = new TestProductionBinding();
        BuildWorkOrderService first = new BuildWorkOrderService(runtime, tasks, ledger, binding);
        WorkOrder created = first.create(P089TestFixtures.context("order-restore", original,
                StagePolicy.defaults()));
        List<SupplyClaim> claims = first.ensureProduction("order-restore");
        assertEquals(1, claims.size());
        Map<String, String> params = new LinkedHashMap<>(tasks.records.get(created.taskId()).spec.params());
        first.discard("order-restore");
        assertTrue(first.find("order-restore").isEmpty());
        assertTrue(first.currentModel().isEmpty());
        assertEquals("order-restore", tasks.records.get(created.taskId()).spec.params().get("orderId"));
        assertEquals(1, ledger.claims.size(), "discard never deletes tasks/claims");

        BuildPlan recoveryPlan = P089TestFixtures.singlePlan("p-recovered", 11L, 2);
        runtime.recoveryPlan = recoveryPlan;
        runtime.tick = 80L;
        BuildWorkOrderService second = new BuildWorkOrderService(runtime, tasks, ledger, binding);
        WorkOrder restored = second.restore("order-restore", params);
        assertEquals("order-restore", restored.orderId());
        assertEquals(created.taskId(), restored.taskId());
        assertEquals("p-recovered", restored.planId());
        assertEquals("planhash-p-recovered", restored.planHash());
        assertEquals("source-p-recovered", restored.sourceHash());
        assertEquals(11L, restored.worldRevision());
        assertNotEquals(created.orderHash(), restored.orderHash());
        assertEquals(1, runtime.recoveryCalls);
        assertEquals(2, tasks.createCalls, "restore finds existing build task and creates no new ones (build+child only)");
        assertEquals(2, tasks.records.size(), "old child task remains; no replay created");
        assertEquals(1, ledger.claims.size(), "restore does not alter claims");
        assertTrue(second.findByPlan("p-first").isEmpty());
        assertEquals(restored, second.findByPlan("p-recovered").orElseThrow());
        assertTrue(second.currentModel().isPresent());
        second.discard("order-restore");
        assertTrue(second.find("order-restore").isEmpty());
        assertTrue(second.currentModel().isEmpty());
        assertEquals(2, tasks.records.size());
        assertEquals(1, ledger.claims.size());
        assertTrue(tasks.find(created.taskId()).isPresent());
        assertThrows(IllegalArgumentException.class,
                () -> second.restore("other-order", params));
        runtime.recoveryPlan = null;
        assertThrows(BuildWorkOrderService.WorkOrderConflictException.class,
                () -> second.restore("order-missing-task", paramsFor("order-missing-task")));
    }

    private static Map<String, String> paramsFor(String orderId) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("orderId", orderId);
        params.put("blueprintId", "source");
        params.put("siteId", "site-1");
        params.put("dimension", "0");
        params.put("anchor", "0,0,0");
        params.put("sourceHash", "source");
        return params;
    }

    @Test
    void registrarInstallsInMemoryServiceAndDelegatesToFrozenRegistryApi() {
        BuildPlan plan = P089TestFixtures.singlePlan("p-ro", 1L, 1);
        FakeRuntime runtime = new FakeRuntime(plan);
        FakeTasks tasks = new FakeTasks();
        FakeClaimsLedger ledger = new FakeClaimsLedger();
        final Map<Class<?>, Object> registered = new LinkedHashMap<>();
        ServiceRegistry registry = new ServiceRegistry() {
            @Override public <T> void register(Class<T> type, T impl, ModuleId owner) {
                registered.put(type, impl);
            }
            @Override public <T> Optional<T> find(Class<T> type) {
                if (type == TaskService.class) return Optional.of(type.cast(tasks));
                if (type == com.gtnhrts.rts.api.ledger.ReservationLedger.class) return Optional.of(type.cast(ledger));
                return Optional.ofNullable(registered.get(type)).map(type::cast);
            }
            @Override public <T> T require(Class<T> type) { return find(type).orElseThrow(); }
            @Override public Set<ModuleId> ownersOf(Class<?> type) { return Set.of(); }
        };
        ModuleId module = new ModuleId("test.module");
        RtsContext context = new RtsContext() {
            @Override public ModuleId moduleId() { return module; }
            @Override public ServiceRegistry services() { return registry; }
            @Override public com.gtnhrts.rts.api.config.ConfigService config() { return null; }
            @Override public com.gtnhrts.rts.api.diag.DiagnosticSink diagnostics() { return null; }
            @Override public com.gtnhrts.rts.api.ext.ExtensionRegistry extensions() { return null; }
        };
        BuildWorkOrderService service = new BuildWorkOrderRegistrar(runtime, new TestProductionBinding()).install(context);
        assertNotNull(service);
        assertTrue(registered.containsKey(BuildWorkOrderService.class));
        assertTrue(registered.containsKey(WorkOrderRuntime.class));
        assertTrue(registered.containsKey(MaterialProductionBinding.class));
        assertTrue(registered.containsKey(com.gtnhrts.rts.architect.projection.ProjectionRenderSource.class));
        assertSame(service, registered.get(BuildWorkOrderService.class));
        assertTrue(service.currentModel().isEmpty());
    }
}

final class WorkOrderConflictAssert {
    static void assertConflict(Runnable action) {
        BuildWorkOrderService.WorkOrderConflictException failure = assertThrows(
                BuildWorkOrderService.WorkOrderConflictException.class, action::run);
        assertEquals("RTS-BLD-035", failure.code());
    }
}
