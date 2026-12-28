package com.gtnhrts.rts.addons.bees.driver;

import com.gtnhrts.rts.addons.bees.driver.BeeHiveInspector.Conclusion;
import com.gtnhrts.rts.addons.bees.driver.BeeHiveInspector.HiveInspection;
import com.gtnhrts.rts.addons.bees.driver.BeeHiveInspector.Issue;
import com.gtnhrts.rts.addons.bees.driver.data.BeeInspectionStore;
import com.gtnhrts.rts.addons.bees.driver.data.BeeRunRecord;
import com.gtnhrts.rts.addons.bees.model.BeeCatalog;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.SourceStatus;
import com.gtnhrts.rts.addons.bees.model.BeeHiveKind;
import com.gtnhrts.rts.addons.bees.model.BeeHiveModel;
import com.gtnhrts.rts.addons.bees.model.BeeRoute;
import com.gtnhrts.rts.addons.bees.model.BeeRoutePlanner;
import com.gtnhrts.rts.addons.bees.model.BeeRouteStep;
import com.gtnhrts.rts.addons.bees.model.BeeSourceGuard;
import com.gtnhrts.rts.addons.bees.model.BeeSourcePolicy;
import com.gtnhrts.rts.addons.bees.model.BeeSpeciesId;
import com.gtnhrts.rts.addons.bees.model.BeeStock;
import com.gtnhrts.rts.addons.bees.model.BeeUnit;
import com.gtnhrts.rts.addons.bees.model.BeeUnitKind;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * TaskDriver for kind {@code bees.run}. It only schedules actions through the injected neutral
 * world/action ports; no UI, chunk loading, container, inventory, network, clock or static state
 * exists here. Receipts plus a fresh P125 observation are required after every action; an
 * uncertain action halts the task and is never replayed automatically.
 */
public final class BeeTaskDriver implements TaskDriver {
    private static final TaskKind TASK_KIND = TaskKind.of(BeeTaskKinds.KIND);
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_.:-]{1,96}");

    @FunctionalInterface
    public interface WorldReader {
        WorldSnapshot read(long tick);
    }

    public record HiveRead(BeeHiveModel model, boolean occupied) {
        public HiveRead { Objects.requireNonNull(model, "model"); }
    }

    public record WorldSnapshot(long tick, BeeCatalog catalog, BeeStock stock, Map<String, HiveRead> hives) {
        public WorldSnapshot {
            if (tick < 0L) throw new IllegalArgumentException("tick must be >= 0");
            Objects.requireNonNull(catalog, "catalog");
            Objects.requireNonNull(stock, "stock");
            TreeMap<String, HiveRead> sorted = new TreeMap<>();
            for (Map.Entry<String, HiveRead> entry : Objects.requireNonNull(hives, "hives").entrySet()) {
                String key = Objects.requireNonNull(entry.getKey(), "hive id");
                if (!TOKEN.matcher(key).matches()) throw new IllegalArgumentException("invalid hive id in snapshot");
                sorted.put(key, Objects.requireNonNull(entry.getValue(), "hive observation"));
            }
            hives = Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
        }
    }

    public enum ActionKind { PROVISION_BEE, COLLECT_PRODUCT }

    public record Action(ActionKind kind, String hiveId, WorldPos hivePos, BeeUnit unit, String productKey,
            int amount) {
        public Action {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(hiveId, "hiveId");
            Objects.requireNonNull(hivePos, "hivePos");
            if (!TOKEN.matcher(hiveId).matches()) throw new IllegalArgumentException("invalid action hive id");
            if (kind == ActionKind.PROVISION_BEE) {
                if (unit == null || productKey != null || amount != 1)
                    throw new IllegalArgumentException("provision needs exactly one bee unit");
            } else {
                if (unit != null || productKey == null || productKey.isEmpty() || productKey.length() > 512
                        || amount <= 0 || productKey.chars().anyMatch(Character::isISOControl))
                    throw new IllegalArgumentException("collect needs an observed product and positive amount");
            }
        }

        public static Action provision(String hiveId, WorldPos pos, BeeUnit unit) {
            return new Action(ActionKind.PROVISION_BEE, hiveId, pos, Objects.requireNonNull(unit, "unit"), null, 1);
        }

        public static Action collect(String hiveId, WorldPos pos, String productKey, int amount) {
            return new Action(ActionKind.COLLECT_PRODUCT, hiveId, pos, null, productKey, amount);
        }
    }

    public enum ReceiptStatus { APPLIED, PARTIAL, UNCERTAIN, FAILED, UNAVAILABLE }

    public record ActionReceipt(ReceiptStatus status, int confirmedAmount, String evidenceToken) {
        public ActionReceipt {
            Objects.requireNonNull(status, "status");
            if (confirmedAmount < 0) throw new IllegalArgumentException("confirmed amount must be >= 0");
            evidenceToken = evidenceToken == null ? "" : evidenceToken;
            if (!evidenceToken.isEmpty() && !TOKEN.matcher(evidenceToken).matches())
                throw new IllegalArgumentException("evidence token must be stable");
        }
    }

    @FunctionalInterface
    public interface ActionPort {
        ActionReceipt perform(Action action, long tick);
        default ActionReceipt perform(Action action) { return perform(action, 0L); }
    }

    private final WorldReader world;
    private final ActionPort actions;
    private final BeeInspectionStore store;
    private final BeeReplanPolicy replanPolicy;
    private BeeDriverParams params;
    private BeeRunState state;
    private boolean recordEstablished;

    public BeeTaskDriver(WorldReader world, ActionPort actions, BeeInspectionStore store) {
        this(world, actions, store, BeeReplanPolicy.standard());
    }

    public BeeTaskDriver(WorldReader world, ActionPort actions, BeeInspectionStore store,
            BeeReplanPolicy replanPolicy) {
        this.world = Objects.requireNonNull(world, "world");
        this.actions = Objects.requireNonNull(actions, "actions");
        this.store = Objects.requireNonNull(store, "store");
        this.replanPolicy = Objects.requireNonNull(replanPolicy, "replanPolicy");
    }

    @Override public TaskKind kind() { return TASK_KIND; }
    public BeeRunState state() { return state; }

    @Override public void onStart(TaskContext context) {
        Objects.requireNonNull(context, "context");
        params = null;
        state = null;
        recordEstablished = false;
        try {
            BeeDriverParams parsed;
            try { parsed = BeeDriverParams.parse(context.spec()); }
            catch (RuntimeException invalid) { fail(context, BeeDriverDiagnostics.PARAMS_INVALID, "paramsInvalid"); return; }
            String runKey = context.taskId().canonical();
            BeeRunState fresh = new BeeRunState(parsed, runKey);
            BeeInspectionStore.LoadResult loaded;
            try { loaded = store.load(runKey); }
            catch (RuntimeException unavailable) { fail(context, BeeDriverDiagnostics.RECORD_INVALID, "recordLoad"); return; }
            if (loaded.status() == BeeInspectionStore.LoadStatus.CORRUPT
                    || loaded.status() == BeeInspectionStore.LoadStatus.TOO_NEW
                    || loaded.status() == BeeInspectionStore.LoadStatus.FAILED) {
                fail(context, BeeDriverDiagnostics.RECORD_INVALID, loaded.status() == BeeInspectionStore.LoadStatus.CORRUPT
                        ? "recordCorrupt" : loaded.status() == BeeInspectionStore.LoadStatus.TOO_NEW
                        ? "recordTooNew" : "recordUnreadable");
                return;
            }
            if (loaded.status() == BeeInspectionStore.LoadStatus.OK) {
                BeeRunRecord prior = loaded.record();
                if (prior.mode() != parsed.mode() || !prior.runKey().equals(runKey)) {
                    fail(context, BeeDriverDiagnostics.RECORD_INVALID, "recordMismatch");
                    return;
                }
                fresh.rounds = prior.rounds();
                fresh.replans = prior.replans();
                fresh.collected = prior.collected();
                recordEstablished = true;
            }
            params = parsed;
            state = fresh;
            state.lastTick = context.tick();
            state.phase = BeeRunState.Phase.ACTIVE;
            if (!refresh(context, BeeDriverDiagnostics.HIVE_UNAVAILABLE, "startRead")) return;
            if (!anyKnown()) { fail(context, BeeDriverDiagnostics.HIVE_UNAVAILABLE, "hivesUnavailable"); return; }
            if (params.mode() == BeeTaskKinds.Mode.CHECK) { complete(context); return; }
            if (!persist(context)) return;
            progress(context);
        } catch (RuntimeException unexpected) {
            fail(context, BeeDriverDiagnostics.FIELD_CONFLICT, "startFailure");
        }
    }

    @Override public void onTick(TaskContext context) {
        Objects.requireNonNull(context, "context");
        try {
            if (state == null || params == null) { fail(context, BeeDriverDiagnostics.PARAMS_INVALID, "notStarted"); return; }
            if (state.phase == BeeRunState.Phase.COMPLETE || state.phase == BeeRunState.Phase.CANCELLED
                    || state.phase == BeeRunState.Phase.FAILED || state.phase == BeeRunState.Phase.PAUSED
                    || state.phase == BeeRunState.Phase.RECOVERED) return;
            long tick = context.tick();
            state.lastTick = tick;
            if (state.phase == BeeRunState.Phase.WAITING) {
                if (tick < state.wakeAtTick) return;
                long elapsed = Math.max(0L, tick - state.waitStartedTick);
                state.totalWaitedTicks = state.totalWaitedTicks > Long.MAX_VALUE - elapsed
                        ? Long.MAX_VALUE : state.totalWaitedTicks + elapsed;
                state.wakeAtTick = -1L;
                state.phase = BeeRunState.Phase.ACTIVE;
            }
            if (!refresh(context, BeeDriverDiagnostics.HIVE_UNAVAILABLE, "tickRead")) return;
            if (!anyKnown()) { fail(context, BeeDriverDiagnostics.HIVE_UNAVAILABLE, "hivesUnavailable"); return; }
            switch (params.mode()) {
                case CHECK -> complete(context);
                case COLLECT -> tickCollect(context);
                case BREED -> tickBreed(context);
            }
        } catch (RuntimeException unexpected) {
            fail(context, BeeDriverDiagnostics.FIELD_CONFLICT, "tickFailure");
        }
    }

    private void tickCollect(TaskContext context) {
        int remaining = params.count() - state.collected;
        if (remaining <= 0) { complete(context); return; }
        HiveInspection source = null;
        long observed = 0L;
        for (HiveInspection inspection : state.inspections) {
            if (inspection.conclusion() != Conclusion.READY_COLLECT) continue;
            long amount = inspection.productAmount(params.productKey());
            if (amount > 0L) { source = inspection; observed = amount; break; }
        }
        if (source == null) {
            boolean anyWait = false, anyOccupied = false, anyProductBlocked = false;
            for (HiveInspection inspection : state.inspections) {
                if (inspection.has(Issue.OCCUPIED)) anyOccupied = true;
                if (inspection.has(Issue.SLOT_FULL) || inspection.has(Issue.CONDITION_BLOCKED)) anyProductBlocked = true;
                if (inspection.conclusion() == Conclusion.WAIT && !inspection.has(Issue.OCCUPIED)) anyWait = true;
            }
            if (anyOccupied && !anyWait) { fail(context, BeeDriverDiagnostics.FIELD_CONFLICT, "hiveOccupied"); return; }
            if (anyProductBlocked && !anyWait) { fail(context, BeeDriverDiagnostics.COLLECT_FAILED, "productBlocked"); return; }
            if (!anyWait) { fail(context, BeeDriverDiagnostics.NO_ROUTE, "noProductSource"); return; }
            scheduleWait(context, "rts.bees.driver.wait.product"); return;
        }
        int requested = (int) Math.min(remaining, Math.min(observed, Integer.MAX_VALUE));
        Action action = Action.collect(source.hiveId(), source.pos(), params.productKey(), requested);
        ActionReceipt receipt = invoke(context, action);
        if (receipt == null) return;
        if (receipt.status() == ReceiptStatus.UNCERTAIN) { fail(context, BeeDriverDiagnostics.RESUMED_UNCERTAIN, "receiptUncertain"); return; }
        if (receipt.status() == ReceiptStatus.FAILED) { fail(context, BeeDriverDiagnostics.COLLECT_FAILED, "receiptFailed"); return; }
        if (receipt.status() == ReceiptStatus.UNAVAILABLE) { fail(context, BeeDriverDiagnostics.COLLECT_FAILED, "receiptUnavailable"); return; }
        int confirmed = receipt.confirmedAmount();
        if (confirmed <= 0) { fail(context, BeeDriverDiagnostics.COLLECT_FAILED, "nothingConfirmed"); return; }
        if (confirmed > requested) { fail(context, BeeDriverDiagnostics.FIELD_CONFLICT, "overConfirmed"); return; }
        if (!refresh(context, BeeDriverDiagnostics.RESUMED_UNCERTAIN, "collectReadback")) return;
        HiveInspection after = inspection(source.hiveId());
        if (after == null || after.conclusion() == Conclusion.UNKNOWN) {
            fail(context, BeeDriverDiagnostics.RESUMED_UNCERTAIN, "readbackUnavailable"); return;
        }
        long afterAmount = after.productAmount(params.productKey());
        long expectedCeiling = Math.max(0L, observed - confirmed);
        if (afterAmount > expectedCeiling) { fail(context, BeeDriverDiagnostics.FIELD_CONFLICT, "readbackMismatch"); return; }
        state.collected += confirmed;
        progress(context);
        if (state.collected >= params.count()) { complete(context); return; }
        if (!persist(context)) return;
    }

    private void tickBreed(TaskContext context) {
        if (state.phase == BeeRunState.Phase.PLACED_PRINCESS) { continuePendingPair(context); return; }
        if (goalObserved()) { complete(context); return; }
        BeeCatalog catalog = state.lastCatalog;
        if (catalog == null || !catalog.usable()) { fail(context, BeeDriverDiagnostics.HIVE_UNAVAILABLE, "catalogUnavailable"); return; }
        BeeSourcePolicy policy = params.sourcePolicy();
        BeeStock combined = combinedStock();
        BeeRoute route = BeeRoutePlanner.plan(catalog, combined, params.targetSpecies(), policy);
        if (!route.found()) { fail(context, BeeDriverDiagnostics.NO_ROUTE, "routeNotFound"); return; }
        BeeSourceGuard.GuardResult guard = BeeSourceGuard.check(route, combined, policy, params.allowUseLastSource());
        boolean permitted = guard.executable() && (params.allowUseLastSource()
                || guard.decision() == BeeSourceGuard.Decision.ALLOW);
        if (!permitted) { fail(context, BeeDriverDiagnostics.LAST_SOURCE_PROTECTED, "lastSourceGuard"); return; }
        if (route.alreadyInStock() || route.steps().isEmpty()) {
            fail(context, BeeDriverDiagnostics.NO_ROUTE, "targetKindNotAvailable"); return;
        }
        BeeRouteStep step = route.steps().get(0);
        Pair pair = choosePair(step);
        if (pair == null) { fail(context, BeeDriverDiagnostics.SOURCE_MISSING, "parentsMissing"); return; }
        HiveInspection target = null;
        for (HiveInspection inspection : state.inspections) {
            if (inspection.conclusion() == Conclusion.READY_BREED) { target = inspection; break; }
        }
        if (target == null) {
            boolean anyWaiting = false, anyOccupied = false;
            for (HiveInspection inspection : state.inspections) {
                if (inspection.conclusion() == Conclusion.WAIT) anyWaiting = true;
                if (inspection.has(Issue.OCCUPIED)) anyOccupied = true;
            }
            if (anyWaiting) { scheduleWait(context, "rts.bees.driver.wait.breed"); return; }
            if (anyOccupied) { fail(context, BeeDriverDiagnostics.FIELD_CONFLICT, "hiveOccupied"); return; }
            fail(context, BeeDriverDiagnostics.NO_ROUTE, "noBreedingHive"); return;
        }
        state.pendingPrincess = pair.princess();
        state.pendingDrone = pair.drone();
        state.pendingHiveId = target.hiveId();
        state.cursor = state.cursor == null ? BeePlanCursor.start(route) : state.cursor;
        if (!provision(context, target, pair.princess())) return;
        state.phase = BeeRunState.Phase.PLACED_PRINCESS;
        progress(context);
        if (!persist(context)) return;
    }

    private void continuePendingPair(TaskContext context) {
        if (state.pendingPrincess == null || state.pendingDrone == null || state.pendingHiveId.isEmpty()) {
            state.phase = BeeRunState.Phase.ACTIVE;
            fail(context, BeeDriverDiagnostics.RESUMED_UNCERTAIN, "pendingIncomplete"); return;
        }
        HiveInspection inspection = inspection(state.pendingHiveId);
        BeeHiveModel model = state.lastModels.get(state.pendingHiveId);
        if (inspection == null || inspection.conclusion() == Conclusion.UNKNOWN || model == null
                || !containsUnit(model, state.pendingPrincess)) {
            if (noteReplan(context, "placedPrincessMissing")) {
                state.pendingPrincess = null; state.pendingDrone = null; state.pendingHiveId = "";
                state.phase = BeeRunState.Phase.ACTIVE; state.cursor = null;
                progress(context);
            }
            return;
        }
        if (containsUnit(model, state.pendingDrone)) {
            state.pendingPrincess = null; state.pendingDrone = null; state.pendingHiveId = "";
            state.phase = BeeRunState.Phase.ACTIVE;
            scheduleWait(context, "rts.bees.driver.wait.breed"); return;
        }
        if (inspection.has(Issue.OCCUPIED) || inspection.has(Issue.CONDITION_BLOCKED)
                || inspection.has(Issue.SLOT_FULL)) {
            if (noteReplan(context, "hiveChanged")) {
                state.pendingPrincess = null; state.pendingDrone = null; state.pendingHiveId = "";
                state.phase = BeeRunState.Phase.ACTIVE;
            }
            return;
        }
        if (state.cursor != null) {
            BeeSourceGuard.GuardResult guard = BeeSourceGuard.check(state.cursor.route(), combinedStock(),
                    params.sourcePolicy(), params.allowUseLastSource());
            boolean permitted = guard.executable() && (params.allowUseLastSource()
                    || guard.decision() == BeeSourceGuard.Decision.ALLOW);
            if (!permitted) {
                fail(context, BeeDriverDiagnostics.LAST_SOURCE_PROTECTED, "lastSourceGuard");
                return;
            }
        }
        if (!provision(context, inspection, state.pendingDrone)) return;
        state.pendingPrincess = null; state.pendingDrone = null; state.pendingHiveId = "";
        state.phase = BeeRunState.Phase.ACTIVE;
        progress(context);
        if (!persist(context)) return;
        scheduleWait(context, "rts.bees.driver.wait.breed");
    }

    private boolean provision(TaskContext context, HiveInspection target, BeeUnit unit) {
        Action action = Action.provision(target.hiveId(), target.pos(), unit);
        ActionReceipt receipt = invoke(context, action);
        if (receipt == null) return false;
        if (receipt.status() == ReceiptStatus.UNCERTAIN) {
            fail(context, BeeDriverDiagnostics.RESUMED_UNCERTAIN, "provisionUncertain"); return false;
        }
        if (receipt.status() == ReceiptStatus.FAILED) {
            fail(context, BeeDriverDiagnostics.SOURCE_MISSING, "provisionFailed"); return false;
        }
        if (receipt.status() == ReceiptStatus.UNAVAILABLE) {
            fail(context, BeeDriverDiagnostics.SOURCE_MISSING, "provisionUnavailable"); return false;
        }
        if (receipt.confirmedAmount() != 1) {
            fail(context, receipt.confirmedAmount() > 1 ? BeeDriverDiagnostics.FIELD_CONFLICT
                    : BeeDriverDiagnostics.RESUMED_UNCERTAIN,
                    receipt.confirmedAmount() > 1 ? "overConfirmed" : "provisionUnconfirmed");
            return false;
        }
        if (!refresh(context, BeeDriverDiagnostics.RESUMED_UNCERTAIN, "provisionReadback")) return false;
        HiveInspection after = inspection(target.hiveId());
        BeeHiveModel model = state.lastModels.get(target.hiveId());
        if (after == null || after.conclusion() == Conclusion.UNKNOWN || model == null || !containsUnit(model, unit)) {
            fail(context, BeeDriverDiagnostics.FIELD_CONFLICT, "provisionNotVisible"); return false;
        }
        return true;
    }

    private ActionReceipt invoke(TaskContext context, Action action) {
        try {
            return actions.perform(action, context.tick());
        } catch (RuntimeException unavailable) {
            fail(context, action.kind() == ActionKind.COLLECT_PRODUCT
                    ? BeeDriverDiagnostics.COLLECT_FAILED : BeeDriverDiagnostics.SOURCE_MISSING, "actionException");
            return null;
        }
    }

    private boolean noteReplan(TaskContext context, String detail) {
        if (!replanPolicy.canReplan(state.replans)) {
            fail(context, BeeDriverDiagnostics.NO_ROUTE, detail); return false;
        }
        state.replans++;
        return true;
    }

    private void scheduleWait(TaskContext context, String reasonKey) {
        if (state.rounds >= params.maxRounds()) { fail(context, BeeDriverDiagnostics.WAIT_EXHAUSTED, "roundsExhausted"); return; }
        long remaining = params.maxWaitTicks() - state.totalWaitedTicks;
        if (remaining <= 0L) { fail(context, BeeDriverDiagnostics.WAIT_EXHAUSTED, "waitBudgetExhausted"); return; }
        int waitLimit = (int) Math.min(Integer.MAX_VALUE, remaining);
        BeeWaitPolicy policy = BeeWaitPolicy.forDriver(waitLimit);
        long now = context.tick();
        long wake = policy.wakeAt(now, now);
        state.rounds++;
        state.phase = BeeRunState.Phase.WAITING;
        state.waitStartedTick = now;
        state.wakeAtTick = wake;
        if (!persist(context)) return;
        context.await(reasonKey, wake);
    }

    private boolean refresh(TaskContext context, String failureCode, String failureDetail) {
        BeeTaskDriver.WorldSnapshot snapshot;
        try { snapshot = world.read(context.tick()); }
        catch (RuntimeException unavailable) { snapshot = null; }
        if (snapshot == null || snapshot.tick() != context.tick()) {
            fail(context, failureCode, failureDetail); return false;
        }
        long tick = context.tick();
        Map<String, BeeHiveModel> models = new LinkedHashMap<>();
        Map<String, Boolean> occupied = new LinkedHashMap<>();
        for (BeeDriverParams.HiveTarget target : params.hives()) {
            HiveRead read = snapshot.hives().get(target.id());
            BeeHiveModel model;
            boolean busy = false;
            if (read == null || read.model() == null) {
                model = BeeHiveModel.unloaded(target.pos(), BeeHiveKind.UNKNOWN, tick,
                        SourceStatus.UNAVAILABLE, List.of());
            } else {
                model = read.model(); busy = read.occupied();
            }
            models.put(target.id(), model);
            occupied.put(target.id(), busy);
        }
        BeeStock combined = snapshot.stock();
        for (BeeHiveModel model : models.values()) if (model.actionable()) combined = combined.plusHive(model);
        List<HiveInspection> inspections = new ArrayList<>();
        for (BeeDriverParams.HiveTarget target : params.hives()) {
            BeeHiveModel model = models.get(target.id());
            boolean busy = Boolean.TRUE.equals(occupied.get(target.id()));
            inspections.add(params.mode() == BeeTaskKinds.Mode.COLLECT
                    ? BeeHiveInspector.inspect(target.id(), model, busy)
                    : BeeHiveInspector.inspect(target.id(), model, busy, combined, params.sourcePolicy()));
        }
        state.lastCatalog = snapshot.catalog();
        state.lastStock = snapshot.stock();
        state.lastModels = Collections.unmodifiableMap(models);
        state.inspections = List.copyOf(inspections);
        state.lastTick = tick;
        return true;
    }

    private boolean anyKnown() {
        for (HiveInspection inspection : state.inspections) if (inspection.conclusion() != Conclusion.UNKNOWN) return true;
        return false;
    }

    private HiveInspection inspection(String hiveId) {
        for (HiveInspection inspection : state.inspections) if (inspection.hiveId().equals(hiveId)) return inspection;
        return null;
    }

    private BeeStock combinedStock() {
        BeeStock combined = state.lastStock;
        for (BeeHiveModel model : state.lastModels.values()) if (model.actionable()) combined = combined.plusHive(model);
        return combined;
    }

    private boolean goalObserved() {
        for (BeeUnit unit : state.lastStock.actionableUnits()) if (isTarget(unit)) return true;
        for (BeeHiveModel model : state.lastModels.values()) if (model.actionable())
            for (BeeUnit unit : model.units()) if (unit.actionable() && isTarget(unit)) return true;
        return false;
    }

    private boolean isTarget(BeeUnit unit) {
        return unit.identityKnown() && params.targetSpecies().equals(unit.species()) && unit.kind() == params.targetKind();
    }

    private record Pair(BeeUnit princess, BeeUnit drone) { }

    private Pair choosePair(BeeRouteStep step) {
        BeeUnit firstPrincess = findUnit(step.parentA(), BeeUnitKind.PRINCESS);
        BeeUnit secondDrone = findUnit(step.parentB(), BeeUnitKind.DRONE);
        if (firstPrincess != null && secondDrone != null) return new Pair(firstPrincess, secondDrone);
        BeeUnit reversePrincess = findUnit(step.parentB(), BeeUnitKind.PRINCESS);
        BeeUnit reverseDrone = findUnit(step.parentA(), BeeUnitKind.DRONE);
        if (reversePrincess != null && reverseDrone != null) return new Pair(reversePrincess, reverseDrone);
        return null;
    }

    private BeeUnit findUnit(BeeSpeciesId species, BeeUnitKind kind) {
        for (BeeUnit unit : state.lastStock.actionableUnits()) {
            if (unit.identityKnown() && unit.actionable() && unit.species().equals(species) && unit.kind() == kind)
                return unit;
        }
        return null;
    }

    private static boolean containsUnit(BeeHiveModel model, BeeUnit expected) {
        if (model == null || !model.actionable() || expected == null || !expected.identityKnown()) return false;
        for (BeeUnit unit : model.units()) {
            if (unit.actionable() && unit.identityKnown() && unit.itemKey().equals(expected.itemKey())
                    && unit.kind() == expected.kind() && expected.species().equals(unit.species())) return true;
        }
        return false;
    }

    private void progress(TaskContext context) {
        switch (params.mode()) {
            case CHECK -> context.reportProgress(new TaskProgress(params.hives().size(), params.hives().size(),
                    "rts.bees.driver.progress.check"));
            case COLLECT -> context.reportProgress(new TaskProgress(Math.min(state.collected, params.count()),
                    params.count(), "rts.bees.driver.progress.collect"));
            case BREED -> context.reportProgress(new TaskProgress(
                    state.pendingPrincess == null && state.phase != BeeRunState.Phase.PLACED_PRINCESS ? 0 : 1,
                    -1, "rts.bees.driver.progress.breed"));
        }
    }

    private void complete(TaskContext context) {
        state.phase = BeeRunState.Phase.COMPLETE;
        state.lastCode = "";
        state.wakeAtTick = -1L;
        state.pendingPrincess = null;
        state.pendingDrone = null;
        state.pendingHiveId = "";
        state.lastTick = context.tick();
        if (!persist(context)) return;
        context.reportProgress(new TaskProgress(1, 1, "rts.bees.driver.progress.complete"));
        context.complete();
    }

    private boolean persist(TaskContext context) {
        if (state == null || params == null) return true;
        List<BeeRunRecord.Check> checks = new ArrayList<>();
        for (HiveInspection inspection : state.inspections) checks.add(BeeRunRecord.Check.from(inspection));
        BeeRunRecord record = new BeeRunRecord(BeeRunRecord.CURRENT_SCHEMA, state.runKey, params.mode(),
                state.rounds, state.replans, state.collected, state.phase.name(), state.lastCode, context.tick(), checks);
        BeeInspectionStore.SaveStatus saved;
        try { saved = store.save(record); }
        catch (RuntimeException unavailable) { saved = BeeInspectionStore.SaveStatus.FAILED; }
        if (saved == BeeInspectionStore.SaveStatus.SAVED) { recordEstablished = true; return true; }
        fail(context, BeeDriverDiagnostics.RECORD_INVALID, saved == BeeInspectionStore.SaveStatus.BLOCKED
                ? "recordReadOnly" : saved == BeeInspectionStore.SaveStatus.CONFLICT ? "recordConflict" : "recordSave");
        return false;
    }

    private void saveQuietly(TaskContext context) {
        if (state == null || params == null) return;
        try {
            List<BeeRunRecord.Check> checks = new ArrayList<>();
            for (HiveInspection inspection : state.inspections) checks.add(BeeRunRecord.Check.from(inspection));
            store.save(new BeeRunRecord(BeeRunRecord.CURRENT_SCHEMA, state.runKey, params.mode(), state.rounds,
                    state.replans, state.collected, state.phase.name(), state.lastCode, context.tick(), checks));
        } catch (RuntimeException ignored) { }
    }

    private void fail(TaskContext context, String code, String detail) {
        if (state != null) {
            state.phase = BeeRunState.Phase.FAILED;
            state.lastCode = code;
            state.wakeAtTick = -1L;
            state.lastTick = context.tick();
        }
        if (recordEstablished && state != null && params != null) saveQuietly(context);
        try { context.fail(BeeDriverDiagnostics.failure(code, detail)); }
        catch (RuntimeException boundary) { /* task service boundary owns terminal reporting */ }
    }

    @Override public void onInstructionResult(TaskContext context, InstructionResult result) {
        Objects.requireNonNull(context, "context");
        if (state == null || result == null || state.phase == BeeRunState.Phase.COMPLETE
                || state.phase == BeeRunState.Phase.CANCELLED || state.phase == BeeRunState.Phase.FAILED) return;
        if (result.status() == com.gtnhrts.rts.api.core.InstructionStatus.UNCERTAIN) state.lastCode = BeeDriverDiagnostics.RESUMED_UNCERTAIN;
    }

    @Override public void onPause(TaskContext context) {
        Objects.requireNonNull(context, "context");
        if (state == null || terminal()) return;
        state.phase = BeeRunState.Phase.PAUSED;
        state.wakeAtTick = -1L;
        clearPending();
        saveQuietly(context);
    }

    @Override public void onResume(TaskContext context) {
        Objects.requireNonNull(context, "context");
        if (state == null || params == null) { fail(context, BeeDriverDiagnostics.PARAMS_INVALID, "resumeNotStarted"); return; }
        if (state.phase == BeeRunState.Phase.COMPLETE || state.phase == BeeRunState.Phase.CANCELLED
                || state.phase == BeeRunState.Phase.FAILED) return;
        clearPending();
        state.wakeAtTick = -1L;
        state.phase = BeeRunState.Phase.ACTIVE;
        state.cursor = null;
        if (!refresh(context, BeeDriverDiagnostics.RESUMED_UNCERTAIN, "resumeRead")) return;
        if (!anyKnown()) { fail(context, BeeDriverDiagnostics.HIVE_UNAVAILABLE, "resumeHivesUnavailable"); return; }
        progress(context);
        if (!persist(context)) return;
    }

    @Override public void onCancel(TaskContext context) {
        Objects.requireNonNull(context, "context");
        if (state == null || terminal()) return;
        state.phase = BeeRunState.Phase.CANCELLED;
        state.wakeAtTick = -1L;
        clearPending();
        saveQuietly(context);
    }

    @Override public void onRecover(TaskContext context, RecoveryReport report) {
        Objects.requireNonNull(context, "context");
        try {
            if (state == null) {
                BeeDriverParams parsed;
                try { parsed = BeeDriverParams.parse(context.spec()); }
                catch (RuntimeException invalid) { fail(context, BeeDriverDiagnostics.PARAMS_INVALID, "paramsInvalid"); return; }
                String runKey = context.taskId().canonical();
                BeeInspectionStore.LoadResult loaded;
                try { loaded = store.load(runKey); }
                catch (RuntimeException unavailable) { fail(context, BeeDriverDiagnostics.RECORD_INVALID, "recordLoad"); return; }
                if (loaded.status() != BeeInspectionStore.LoadStatus.OK && loaded.status() != BeeInspectionStore.LoadStatus.ABSENT) {
                    fail(context, BeeDriverDiagnostics.RECORD_INVALID, "recordUnusable"); return;
                }
                params = parsed;
                state = new BeeRunState(parsed, runKey);
                if (loaded.status() == BeeInspectionStore.LoadStatus.OK) {
                    BeeRunRecord prior = loaded.record();
                    if (prior.mode() != parsed.mode() || !prior.runKey().equals(runKey)) {
                        fail(context, BeeDriverDiagnostics.RECORD_INVALID, "recordMismatch"); return;
                    }
                    state.rounds = prior.rounds(); state.replans = prior.replans(); state.collected = prior.collected();
                    recordEstablished = true;
                }
            }
            clearPending();
            state.phase = BeeRunState.Phase.RECOVERED;
            state.wakeAtTick = -1L;
            state.cursor = null;
            state.lastCode = report != null && !report.unconfirmedInstructions().isEmpty()
                    ? BeeDriverDiagnostics.RESUMED_UNCERTAIN : "";
            if (!refresh(context, BeeDriverDiagnostics.HIVE_UNAVAILABLE, "recoverRead")) return;
            if (!anyKnown()) { fail(context, BeeDriverDiagnostics.HIVE_UNAVAILABLE, "recoverHivesUnavailable"); return; }
            persist(context);
        } catch (RuntimeException unexpected) {
            fail(context, BeeDriverDiagnostics.FIELD_CONFLICT, "recoverFailure");
        }
    }

    private void clearPending() {
        if (state == null) return;
        state.pendingPrincess = null;
        state.pendingDrone = null;
        state.pendingHiveId = "";
    }

    private boolean terminal() {
        return state.phase == BeeRunState.Phase.COMPLETE || state.phase == BeeRunState.Phase.CANCELLED
                || state.phase == BeeRunState.Phase.FAILED;
    }
}
