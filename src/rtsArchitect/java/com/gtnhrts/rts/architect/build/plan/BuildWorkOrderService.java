package com.gtnhrts.rts.architect.build.plan;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildSite;
import com.gtnhrts.rts.api.build.StructureSpec;
import com.gtnhrts.rts.api.core.TaskFilter;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskOutcome;
import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.ledger.ReservationLedger;
import com.gtnhrts.rts.api.ledger.SupplyClaim;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.build.plan.BuildStage;
import com.gtnhrts.rts.archcore.build.plan.BuildTaskKinds;
import com.gtnhrts.rts.archcore.build.plan.StagePolicy;
import com.gtnhrts.rts.archcore.build.plan.WorkOrder;
import com.gtnhrts.rts.archcore.build.plan.WorkOrderHash;
import com.gtnhrts.rts.archcore.build.plan.WorkOrderIssue;
import com.gtnhrts.rts.archcore.build.plan.WorkOrderPlanner;
import com.gtnhrts.rts.archcore.build.plan.WorkOrderRequest;
import com.gtnhrts.rts.archcore.projection.ProjectionDeriver;
import com.gtnhrts.rts.archcore.projection.ProjectionModel;
import com.gtnhrts.rts.archcore.projection.ProjectionRequest;
import com.gtnhrts.rts.archcore.projection.ProjectionRules;
import com.gtnhrts.rts.architect.projection.ProjectionRenderSource;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * P089 in-memory build work-order service. It is the only P089 adapter orchestrating P081/P086/
 * P087 runtime reads, pure work-order planning, P018 build/production task records, P017 SupplyClaim
 * links and P088 current-model exposure. It never writes world/inventory/NBT, never executes build
 * or production, never calls P064 PlanService/BuildPlanner itself, never calls deliverClaim or
 * markLoaded/confirm and never persists plan/progress/claims.
 */
public final class BuildWorkOrderService implements ProjectionRenderSource {
    public static final String CODE_BLOCKED = "RTS-BLD-032";
    public static final String CODE_STALE = "RTS-BLD-035";

    public static final class WorkOrderConflictException extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        private final String code;
        private final String detail;
        public WorkOrderConflictException(String code, String detail) {
            super(code + ":" + detail);
            this.code = Objects.requireNonNull(code, "code");
            this.detail = Objects.requireNonNull(detail, "detail");
        }
        public String code() { return code; }
        public String detail() { return detail; }
    }

    private static final class Entry {
        WorkOrder order;
        BuildPlan plan;
        ProjectionModel model;
        Blueprint blueprint;
        BuildSite site;
        StagePolicy policy;
        long sequence;
    }

    private record Computed(WorkOrder order, BuildPlan plan, ProjectionModel model) { }

    private final WorkOrderRuntime runtime;
    private final TaskService tasks;
    private final ReservationLedger ledger;
    private final MaterialProductionBinding binding;
    private final MaterialProductionLinker linker;
    private final WorkOrderPlanner planner = new WorkOrderPlanner();
    private final ProjectionDeriver deriver = new ProjectionDeriver();
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
    private final LinkedHashMap<String, WorkOrder> supersededByPlan = new LinkedHashMap<>();
    private ProjectionModel latestModel;
    private String latestOrderId;
    private long sequence;

    public BuildWorkOrderService(WorkOrderRuntime runtime, TaskService tasks, ReservationLedger ledger) {
        this(runtime, tasks, ledger, null);
    }

    public BuildWorkOrderService(WorkOrderRuntime runtime, TaskService tasks, ReservationLedger ledger,
            MaterialProductionBinding binding) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.binding = binding;
        this.linker = new MaterialProductionLinker(tasks, ledger);
    }

    public synchronized WorkOrder create(BuildWorkOrderContext context) {
        Objects.requireNonNull(context, "context");
        long tick = tick();
        String orderId = context.orderId();
        Entry existing = entries.get(orderId);
        TaskId provisional = existing != null ? existing.order.taskId() : new TaskId(new UUID(0L, 0L));
        Computed computed = compute(orderId, provisional, context.blueprint(), context.site(),
                context.stagePolicy(), context.cancel(), tick);
        if (existing != null) {
            if (!computed.order.planHash().equals(existing.order.planHash())
                    || !computed.order.orderHash().equals(existing.order.orderHash()))
                throw conflict(CODE_STALE, "order-plan-mismatch");
            return existing.order;
        }
        WorkOrder candidate = computed.order;
        if (candidate.blueprintId().isBlank() || candidate.sourceHash().isBlank()
                || candidate.planId().isBlank() || candidate.planHash().isBlank())
            throw conflict(CODE_STALE, "plan-identity-missing");
        Map<String, String> params = taskParams(orderId, context.site().siteId(), candidate);
        TaskSpec spec;
        try {
            spec = new TaskSpec(BuildTaskKinds.BUILD, BuildTaskKinds.TITLE_KEY, context.parentTaskId(), params);
        } catch (RuntimeException invalid) {
            throw conflict(CODE_BLOCKED, "build-task-spec-invalid");
        }
        TaskOutcome created;
        try { created = tasks.create(spec); }
        catch (RuntimeException failure) { throw conflict(CODE_BLOCKED, "build-task-create-failed"); }
        if (created == null || !created.accepted() || created.taskId() == null)
            throw conflict(CODE_BLOCKED, "build-task-create-rejected");
        WorkOrder order = withTaskId(candidate, created.taskId());
        Entry entry = new Entry();
        entry.order = order;
        entry.plan = computed.plan;
        entry.model = computed.model;
        entry.blueprint = context.blueprint();
        entry.site = context.site();
        entry.policy = context.stagePolicy();
        entry.sequence = ++sequence;
        entries.put(orderId, entry);
        latestModel = entry.model;
        latestOrderId = orderId;
        return order;
    }

    public synchronized Optional<WorkOrder> find(String orderId) {
        if (orderId == null) return Optional.empty();
        Entry entry = entries.get(orderId);
        return entry == null ? Optional.empty() : Optional.of(entry.order);
    }

    public synchronized Optional<WorkOrder> findByPlan(String planId) {
        if (planId == null) return Optional.empty();
        List<Entry> matches = new ArrayList<>();
        for (Entry entry : entries.values())
            if (planId.equals(entry.order.planId())) matches.add(entry);
        matches.sort(Comparator.comparing(entry -> entry.order.orderId()));
        if (!matches.isEmpty()) return Optional.of(matches.get(0).order);
        return Optional.ofNullable(supersededByPlan.get(planId));
    }

    /** Same plan, fresh read-only projection and deterministic recomputation; no PlanService call. */
    public synchronized WorkOrder reevaluate(String orderId) {
        Entry entry = requireEntry(orderId);
        long tick = tick();
        ProjectionRequest projection = runtime.projection(orderId, entry.plan, entry.site, tick);
        if (projection == null) throw new IllegalStateException("runtime returned null projection request");
        ProjectionModel model = derive(projection);
        WorkOrder updated = planner.plan(orderId, entry.order.taskId(), new WorkOrderRequest(entry.plan,
                entry.site, model, entry.policy, entry.order.structures(), tick));
        entry.order = updated;
        entry.model = model;
        entry.sequence = ++sequence;
        latestModel = model;
        latestOrderId = orderId;
        return updated;
    }

    /** Replan always allocates a new plan/order identity; the previous plan is recorded stale 035. */
    public synchronized WorkOrder replan(String orderId) {
        return replan(requireEntry(orderId).order);
    }

    public synchronized WorkOrder replan(WorkOrder previous) {
        Objects.requireNonNull(previous, "previous");
        long tick = tick();
        BuildPlan fresh;
        try { fresh = runtime.replan(previous, tick); }
        catch (RuntimeException failure) { throw new IllegalStateException("replan-runtime-failed"); }
        if (fresh == null) throw new IllegalStateException("replan returned null plan");
        if (fresh.planId().equals(previous.planId()) && fresh.planHash().equals(previous.planHash()))
            throw new IllegalStateException("replan returned same plan identity");
        if (supersededByPlan.containsKey(fresh.planId()))
            throw new IllegalStateException("replan returned a superseded plan identity");
        Entry existing = entries.get(previous.orderId());
        BuildSite oldSite = existing != null ? existing.site : syntheticSite(previous, tick, previous.worldRevision());
        BuildSite site = rebaseSite(oldSite, fresh, tick);
        ProjectionRequest projection = runtime.projection(previous.orderId(), fresh, site, tick);
        if (projection == null) throw new IllegalStateException("runtime returned null projection request");
        ProjectionModel model = derive(projection);
        StagePolicy policy = existing != null ? existing.policy : StagePolicy.defaults();
        WorkOrder moved = planner.plan(previous.orderId(), previous.taskId(), new WorkOrderRequest(fresh, site,
                model, policy, previous.structures(), tick));
        BuildPlan oldPlan = existing != null ? existing.plan : null;
        supersededByPlan.put(previous.planId(), markStale(previous, oldPlan,
                "superseded-by:" + fresh.planId()));
        Entry entry = existing != null ? existing : new Entry();
        entry.order = moved;
        entry.plan = fresh;
        entry.model = model;
        entry.site = site;
        entry.policy = policy;
        entry.sequence = ++sequence;
        entries.put(previous.orderId(), entry);
        latestModel = model;
        latestOrderId = previous.orderId();
        if (binding != null) linker.ensureProduction(moved, binding, tick);
        return moved;
    }

    public synchronized List<SupplyClaim> ensureProduction(String orderId) {
        Entry entry = requireEntry(orderId);
        return linker.ensureProduction(entry.order, binding, tick());
    }

    public synchronized List<SupplyClaim> consumeClaims(String orderId, Collection<ItemKey> keys) {
        Entry entry = requireEntry(orderId);
        return linker.consumeClaims(entry.order, keys, tick());
    }

    public synchronized List<SupplyClaim> releaseClaims(String orderId, String reasonKey) {
        Entry entry = requireEntry(orderId);
        return linker.releaseClaims(entry.order, reasonKey, tick());
    }

    public synchronized List<SupplyClaim> claimsOf(String orderId) {
        Entry entry = entries.get(orderId);
        return entry == null ? List.of() : linker.claimsOf(entry.order);
    }

    /**
     * Rebuilds an in-memory order only when absent, using a fresh planForRecovery plan and the
     * existing build task found by kind+orderId. It never persists plans, models or receipts and
     * never reuses a plan id/hash. The recovered order is a new read-only generation.
     */
    public synchronized WorkOrder restore(String orderId, Map<String, String> taskParams) {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(taskParams, "taskParams");
        BuildWorkOrderRecovery.Recovered recovered = BuildWorkOrderRecovery.parse(orderId, taskParams);
        Entry alive = entries.get(orderId);
        if (alive != null) return alive.order;
        long tick = tick();
        BuildPlan plan;
        try { plan = runtime.planForRecovery(orderId, taskParams, tick); }
        catch (RuntimeException failure) { throw conflict(CODE_STALE, "recovery-runtime-failed"); }
        if (plan == null) throw conflict(CODE_STALE, "recovery-plan-missing");
        TaskId buildTaskId = findBuildTask(orderId);
        BuildSite site = new BuildSite(recovered.siteId(), recovered.dimension(), recovered.anchorCell(),
                recovered.anchorCell(), recovered.anchorCell(), plan.worldRevision(), tick, true);
        ProjectionRequest projection = runtime.projection(orderId, plan, site, tick);
        if (projection == null) throw conflict(CODE_STALE, "recovery-projection-missing");
        ProjectionModel model = derive(projection);
        WorkOrder order = planner.plan(orderId, buildTaskId, new WorkOrderRequest(plan, site, model,
                StagePolicy.defaults(), List.of(), tick));
        Entry entry = new Entry();
        entry.order = order;
        entry.plan = plan;
        entry.model = model;
        entry.blueprint = null;
        entry.site = site;
        entry.policy = StagePolicy.defaults();
        entry.sequence = ++sequence;
        entries.put(orderId, entry);
        latestModel = model;
        latestOrderId = orderId;
        return order;
    }

    /** Clears only in-memory service registration; tasks, claims and world remain untouched. */
    public synchronized void discard(String orderId) {
        if (orderId == null) return;
        Entry removed = entries.remove(orderId);
        supersededByPlan.entrySet().removeIf(entry -> orderId.equals(entry.getValue().orderId()));
        if (removed == null) return;
        if (orderId.equals(latestOrderId)) {
            latestOrderId = null;
            latestModel = null;
            Entry newest = null;
            for (Entry entry : entries.values())
                if (newest == null || entry.sequence > newest.sequence) newest = entry;
            if (newest != null) {
                latestOrderId = newest.order.orderId();
                latestModel = newest.model;
            }
        }
        removed.order = null;
        removed.model = null;
        removed.plan = null;
    }

    @Override public synchronized Optional<ProjectionModel> currentModel() {
        if (entries.isEmpty()) return Optional.empty();
        if (latestModel != null) return Optional.of(latestModel);
        Entry newest = null;
        for (Entry entry : entries.values())
            if (newest == null || entry.sequence > newest.sequence) newest = entry;
        if (newest == null) return Optional.empty();
        latestOrderId = newest.order.orderId();
        latestModel = newest.model;
        return Optional.of(latestModel);
    }

    private Computed compute(String orderId, TaskId taskId, Blueprint blueprint, BuildSite site,
            StagePolicy policy, com.gtnhrts.rts.api.core.CancelToken cancel, long tick) {
        BuildPlan plan;
        try { plan = runtime.plan(blueprint, site, cancel); }
        catch (RuntimeException failure) { throw new IllegalStateException("runtime-plan-failed"); }
        if (plan == null) throw new IllegalStateException("runtime returned null plan");
        ProjectionRequest projection;
        try { projection = runtime.projection(orderId, plan, site, tick); }
        catch (RuntimeException failure) { throw new IllegalStateException("runtime-projection-failed"); }
        if (projection == null) throw new IllegalStateException("runtime returned null projection request");
        ProjectionModel model = derive(projection);
        WorkOrder order = planner.plan(orderId, taskId,
                new WorkOrderRequest(plan, site, model, policy, List.of(), tick));
        return new Computed(order, plan, model);
    }

    private WorkOrder withTaskId(WorkOrder source, TaskId actualTaskId) {
        WorkOrder draft = new WorkOrder(source.orderId(), actualTaskId, source.blueprintId(), source.sourceHash(),
                source.planId(), source.planHash(), source.orderHash(), source.dimension(), source.anchorCell(),
                source.worldRevision(), source.observedAtTick(), source.stages(), source.deferredSteps(),
                source.required(), source.available(), source.missing(), source.materialKnown(), source.gaps(),
                source.productionNeeds(), source.issues(), source.structures(), source.stale());
        return new WorkOrder(draft.orderId(), draft.taskId(), draft.blueprintId(), draft.sourceHash(),
                draft.planId(), draft.planHash(), WorkOrderHash.orderHash(draft), draft.dimension(),
                draft.anchorCell(), draft.worldRevision(), draft.observedAtTick(), draft.stages(),
                draft.deferredSteps(), draft.required(), draft.available(), draft.missing(),
                draft.materialKnown(), draft.gaps(), draft.productionNeeds(), draft.issues(), draft.structures(),
                draft.stale());
    }

    private WorkOrder markStale(WorkOrder old, BuildPlan oldPlan, String detail) {
        LinkedHashSet<Integer> all = new LinkedHashSet<>(old.deferredSteps());
        for (BuildStage stage : old.stages()) all.addAll(stage.stepIndexes());
        if (oldPlan != null) for (com.gtnhrts.rts.api.build.BuildStep step : oldPlan.steps()) all.add(step.index());
        List<Integer> sorted = new ArrayList<>(all);
        sorted.sort(Integer::compareTo);
        List<WorkOrderIssue> issues = new ArrayList<>(old.issues());
        issues.add(new WorkOrderIssue(ProjectionRules.CODE_PLAN_STALE, -1, Optional.empty(), detail));
        issues.sort(Comparator.comparing(WorkOrderIssue::code).thenComparingInt(WorkOrderIssue::stageIndex)
                .thenComparing((WorkOrderIssue issue) -> issue.target()
                        .map(p -> p.x() + "," + p.y() + "," + p.z()).orElse(""))
                .thenComparing(WorkOrderIssue::detail));
        WorkOrder draft = new WorkOrder(old.orderId(), old.taskId(), old.blueprintId(), old.sourceHash(),
                old.planId(), old.planHash(), "pending", old.dimension(), old.anchorCell(), old.worldRevision(),
                old.observedAtTick(), List.of(), sorted, old.required(), old.available(), old.missing(),
                old.materialKnown(), old.gaps(), old.productionNeeds(), issues, old.structures(), true);
        return new WorkOrder(draft.orderId(), draft.taskId(), draft.blueprintId(), draft.sourceHash(),
                draft.planId(), draft.planHash(), WorkOrderHash.orderHash(draft), draft.dimension(),
                draft.anchorCell(), draft.worldRevision(), draft.observedAtTick(), draft.stages(),
                draft.deferredSteps(), draft.required(), draft.available(), draft.missing(),
                draft.materialKnown(), draft.gaps(), draft.productionNeeds(), draft.issues(), draft.structures(),
                true);
    }

    private TaskId findBuildTask(String orderId) {
        List<TaskView> views;
        try {
            views = tasks.list(new TaskFilter(Set.of(), BuildTaskKinds.BUILD, null, false));
        } catch (RuntimeException failure) {
            throw conflict(CODE_STALE, "build-task-lookup-failed");
        }
        if (views == null) throw conflict(CODE_STALE, "build-task-missing");
        List<TaskView> matches = new ArrayList<>();
        for (TaskView view : views) {
            if (view == null || view.spec() == null || view.spec().kind() == null
                    || !BuildTaskKinds.BUILD.equals(view.spec().kind())) continue;
            if (orderId.equals(view.spec().params().get(BuildTaskKinds.PARAM_ORDER_ID))) matches.add(view);
        }
        matches.sort(Comparator.comparing(view -> view.id().canonical()));
        if (matches.isEmpty()) throw conflict(CODE_STALE, "build-task-missing");
        return matches.get(0).id();
    }

    private static Map<String, String> taskParams(String orderId, String siteId, WorkOrder order) {
        LinkedHashMap<String, String> params = new LinkedHashMap<>();
        params.put(BuildTaskKinds.PARAM_ORDER_ID, orderId);
        params.put(BuildTaskKinds.PARAM_BLUEPRINT_ID, order.blueprintId());
        params.put(BuildTaskKinds.PARAM_SITE_ID, siteId == null || siteId.isEmpty() ? "adhoc" : siteId);
        params.put(BuildTaskKinds.PARAM_DIMENSION, Integer.toString(order.dimension()));
        params.put(BuildTaskKinds.PARAM_ANCHOR, BuildTaskKinds.encodeAnchor(order.anchorCell()));
        params.put(BuildTaskKinds.PARAM_SOURCE_HASH, order.sourceHash());
        return params;
    }

    private static BuildSite syntheticSite(WorkOrder order, long tick, long worldRevision) {
        return new BuildSite("recovery-" + order.orderId(), order.dimension(), order.anchorCell(),
                order.anchorCell(), order.anchorCell(), worldRevision, tick, true);
    }

    private static BuildSite rebaseSite(BuildSite site, BuildPlan plan, long tick) {
        return new BuildSite(site.siteId(), plan.dimension(), plan.anchorCell(), site.targetMin(),
                site.targetMax(), plan.worldRevision(), tick, site.chunksLoaded());
    }

    private ProjectionModel derive(ProjectionRequest projection) {
        ProjectionModel model;
        try { model = deriver.derive(projection); }
        catch (RuntimeException failure) { throw new IllegalStateException("projection-derive-failed"); }
        if (model == null) throw new IllegalStateException("projection-derive-null");
        return model;
    }

    private long tick() {
        long tick = runtime.tick();
        if (tick < 0L) throw new IllegalStateException("runtime tick must be >= 0");
        return tick;
    }

    private Entry requireEntry(String orderId) {
        if (orderId == null) throw new IllegalArgumentException("orderId required");
        Entry entry = entries.get(orderId);
        if (entry == null) throw new IllegalArgumentException("unknown build orderId");
        return entry;
    }

    private static WorkOrderConflictException conflict(String code, String detail) {
        return new WorkOrderConflictException(code, detail);
    }
}
