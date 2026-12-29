package com.gtnhrts.rts.automation.step1.order;

import com.gtnhrts.rts.api.core.TaskAction;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskFilter;
import com.gtnhrts.rts.api.core.TaskGroup;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskOutcome;
import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.interact.ClickKind;
import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickReceipt;
import com.gtnhrts.rts.api.interact.ClickStatus;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.CloseReceipt;
import com.gtnhrts.rts.api.interact.CloseStatus;
import com.gtnhrts.rts.api.interact.CursorView;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.interact.WindowSlot;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.NavigationService;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.PlayerControlState;
import com.gtnhrts.rts.automation.step1.contract.Step1OrderIntake;
import com.gtnhrts.rts.automation.step1.contract.Step1RecipeSource;
import com.gtnhrts.rts.automation.step1.contract.Step1StationSource;
import com.gtnhrts.rts.automation.step1.contract.Step1StockSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * World-scoped order queue for {@code step1.craft_order} tasks.
 *
 * <p>Responsibilities:
 * <ul>
 *   <li>{@link Step1OrderIntake}: accepts a validated order as a DRAFT task (idempotent by planId),
 *       refuses new orders while a legacy RECOVERING order exists;</li>
 *   <li>queue coordinator ({@link #tick(long)}): at most one active order, promotes the earliest
 *       eligible DRAFT or explicitly-continued PAUSED order, never auto-wakes a paused order, never
 *       promotes while RECOVERING orders or an unsafe parked workbench scene exist;</li>
 *   <li>pause/resume/cancel/acknowledge actions with strict revision CAS and deferred safety:
 *       a pause/cancel that would touch an open workbench window is first drained to a safe
 *       checkpoint (grid/result/cursor empty, window closed) while the auto lease is still held,
 *       because closing or replacing a 1.7.10 crafting table window with items in the grid drops
 *       them on the ground;</li>
 *   <li>minimal safe recovery: RECOVERING orders are never started/resumed; only cancel is
 *       allowed, and after cancel they no longer block the queue;</li>
 *   <li>world-scoped in-memory state (runs, resume requests) cleared by {@link #shutdown(String)}.
 * </ul>
 *
 * <p>{@link #tick(long)} must be called once per client tick <em>before</em>
 * {@code TaskScheduler.tick}; the driver registered once for {@code step1.craft_order} reads its
 * per-task state from the current runtime through a supplier.
 */
public final class OrderQueueRuntime implements Step1OrderIntake {

    public static final TaskKind TASK_KIND = TaskKind.of(OrderCodes.TASK_KIND_ID);

    public static final String BLOCK_RECOVERING = "recovering";
    public static final String BLOCK_ACTIVE = "active";
    public static final String BLOCK_DRAINING = "scene_draining";
    public static final String BLOCK_PARKED = "scene_parked";
    /** A storage check/transfer task is active; window-owning work is serialized. */
    public static final String BLOCK_STORAGE = "storage_active";
    public static final String BLOCK_NOT_AUTO = "not_auto";
    public static final String BLOCK_GATE = "gate_closed";

    enum QuiesceOutcome {
        IN_PROGRESS,
        SAFE,
        UNSAFE
    }

    private final TaskService tasks;
    private final PlayerControl control;
    private final BooleanSupplier autoGate;
    private final Step1StationSource stations;
    private final Step1StockSource stock;
    private final Step1RecipeSource recipes;
    private final NavigationService navigation;
    private final CraftWorkbenchPort workbench;
    private final OrderFetchSync fetchSync;

    private final Map<TaskId, CraftRun> runs = new LinkedHashMap<>();
    private final Set<TaskId> resumePending = new LinkedHashSet<>();
    private long tick;
    private boolean shutdown;

    /** World-scoped queue runtime. {@code navigation} may be null in headless tests only. */
    public OrderQueueRuntime(TaskService tasks, PlayerControl control, BooleanSupplier autoGate,
            Step1StationSource stations, Step1StockSource stock, Step1RecipeSource recipes,
            NavigationService navigation, CraftWorkbenchPort workbench) {
        this(tasks, control, autoGate, stations, stock, recipes, navigation, workbench, null);
    }

    /** W7 overload with the W3 stock-sync callback used after an order's fetch instruction. */
    public OrderQueueRuntime(TaskService tasks, PlayerControl control, BooleanSupplier autoGate,
            Step1StationSource stations, Step1StockSource stock, Step1RecipeSource recipes,
            NavigationService navigation, CraftWorkbenchPort workbench, OrderFetchSync fetchSync) {
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.control = Objects.requireNonNull(control, "control");
        this.autoGate = autoGate == null ? () -> true : autoGate;
        this.stations = Objects.requireNonNull(stations, "stations");
        this.stock = Objects.requireNonNull(stock, "stock");
        this.recipes = Objects.requireNonNull(recipes, "recipes");
        this.navigation = navigation;
        this.workbench = Objects.requireNonNull(workbench, "workbench");
        this.fetchSync = fetchSync;
    }

    // ------------------------------------------------------------------
    // Accessors used by CraftOrderDriver.

    TaskService tasks() {
        return tasks;
    }

    /** W5 driver hook: refresh/invalidate the stock source after one fetch terminal. */
    void syncAfterFetch(TaskId taskId, com.gtnhrts.rts.api.core.InstructionStatus status, long tick) {
        if (fetchSync == null || taskId == null || status == null) return;
        try {
            fetchSync.afterFetch(taskId, status, tick);
        } catch (RuntimeException ignored) {
            // The stock source keeps its previous value; the next ensure/revalidation fails closed.
        }
    }

    PlayerControl control() {
        return control;
    }

    Step1StationSource stations() {
        return stations;
    }

    Step1StockSource stock() {
        return stock;
    }

    Step1RecipeSource recipes() {
        return recipes;
    }

    NavigationService navigation() {
        return navigation;
    }

    CraftWorkbenchPort workbench() {
        return workbench;
    }

    boolean canAutoRun() {
        return control.canAutoRun() && autoGate.getAsBoolean();
    }

    long tick() {
        return tick;
    }

    CraftRun run(TaskId taskId) {
        return runs.get(taskId);
    }

    CraftRun beginRun(TaskId taskId, Map<String, String> params, long tick) {
        CraftRun existing = runs.get(taskId);
        if (existing != null) return existing;
        CraftRun run = new CraftRun(taskId, CraftOrderParams.parse(params), tick);
        if (!run.paramsValid) {
            run.pendingFailure = fail(OrderCodes.CODE_INVALID_ORDER, OrderCodes.MSG_INVALID,
                    "reason", "params");
            run.phase = CraftRun.Phase.FAIL_WAIT;
        }
        runs.put(taskId, run);
        return run;
    }

    int progressTotal(CraftRun run) {
        return run.progressTotal;
    }

    TaskState taskState(TaskId id) {
        return tasks.find(id).map(TaskView::state).orElse(null);
    }

    long taskRevision(TaskId id) {
        return tasks.find(id).map(TaskView::revision).orElse(0L);
    }

    /** Applies PAUSED to a RUNNING/READY/WAITING order with revision CAS; clears continue request. */
    boolean applyPause(CraftRun run) {
        resumePending.remove(run.taskId);
        TaskView view = tasks.find(run.taskId).orElse(null);
        if (view == null) return false;
        if (view.state() == TaskState.PAUSED) return true;
        TaskOutcome outcome = tasks.apply(run.taskId, TaskAction.PAUSE, view.revision());
        return outcome.accepted();
    }

    /** Applies CANCELLED to a non-terminal order with revision CAS; clears continue request. */
    boolean applyCancel(CraftRun run) {
        resumePending.remove(run.taskId);
        TaskView view = tasks.find(run.taskId).orElse(null);
        if (view == null) return false;
        if (view.state() == TaskState.CANCELLED) return true;
        if (view.state().isTerminal()) return false;
        TaskOutcome outcome = tasks.apply(run.taskId, TaskAction.CANCEL, view.revision());
        return outcome.accepted();
    }

    static TaskFailure fail(String code, String messageKey, String... keyValues) {
        LinkedHashMap<String, String> args = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            String key = keyValues[i];
            String value = keyValues[i + 1];
            if (key != null && !key.isEmpty() && value != null && !value.isEmpty()) {
                args.put(key, value.length() > 96 ? value.substring(0, 96) : value);
            }
        }
        return new TaskFailure(code, messageKey, args, false);
    }

    // ------------------------------------------------------------------
    // Step1OrderIntake.

    @Override
    public Result accept(Request request, long tick) {
        if (shutdown) {
            return Result.rejected(OrderCodes.CODE_BAD_STATE, OrderCodes.MSG_NOT_AVAILABLE, 0L);
        }
        if (request == null) {
            return Result.rejected(OrderCodes.CODE_INVALID_ORDER, OrderCodes.MSG_INVALID, 0L);
        }
        if (request.quantity() < OrderCodes.MIN_QUANTITY
                || request.quantity() > OrderCodes.MAX_QUANTITY) {
            return Result.rejected(OrderCodes.CODE_QUANTITY, OrderCodes.MSG_QUANTITY,
                    queueRevision());
        }
        List<TaskView> orders = queueOrder();
        // Idempotent retry: the same accepted planId always returns the existing order, even when
        // it is already terminal or RECOVERING (the caller should then reconcile/cancel it).
        for (TaskView view : orders) {
            CraftOrderParams parsed = CraftOrderParams.parse(view.spec().params());
            if (parsed != null && parsed.planId().equals(request.planId().value())) {
                return Result.ok(view.id().canonical(), view.revision());
            }
        }
        for (TaskView view : orders) {
            if (view.state() == TaskState.RECOVERING) {
                return Result.rejected(OrderCodes.CODE_INTAKE_RECOVERING,
                        OrderCodes.MSG_INTAKE_RECOVERING, view.revision());
            }
        }
        Map<String, String> params;
        try {
            params = CraftOrderParams.encode(request.recipeId(), request.goalKey(),
                    request.quantity(), request.stationId(), request.storageId(),
                    request.planId().value());
        } catch (RuntimeException invalid) {
            return Result.rejected(OrderCodes.CODE_INVALID_ORDER, OrderCodes.MSG_INVALID,
                    queueRevision());
        }
        TaskOutcome outcome = tasks.create(new com.gtnhrts.rts.api.core.TaskSpec(TASK_KIND,
                OrderCodes.TITLE_KEY, null, params));
        if (!outcome.accepted()) {
            String code = outcome.failure() == null ? OrderCodes.CODE_BAD_STATE
                    : outcome.failure().code();
            String key = outcome.failure() == null ? OrderCodes.MSG_BAD_STATE
                    : outcome.failure().messageKey();
            return Result.rejected(code, key, outcome.revision());
        }
        return Result.ok(outcome.taskId().canonical(), outcome.revision());
    }

    // ------------------------------------------------------------------
    // User actions for craft orders (W7 routes task.pause/resume/cancel here).

    public OrderQueueResult action(long tick, String taskIdText, OrderQueueAction action) {
        TaskId id;
        try {
            id = TaskId.parse(taskIdText);
        } catch (RuntimeException invalid) {
            return OrderQueueResult.rejected("", OrderCodes.CODE_INVALID_ORDER,
                    OrderCodes.MSG_INVALID, TaskState.DRAFT, 0L);
        }
        return action(tick, id, action);
    }

    public OrderQueueResult action(long tick, TaskId id, OrderQueueAction action) {
        this.tick = Math.max(this.tick, tick);
        if (shutdown) {
            return OrderQueueResult.rejected(id.canonical(), OrderCodes.CODE_BAD_STATE,
                    OrderCodes.MSG_NOT_AVAILABLE, TaskState.DRAFT, 0L);
        }
        TaskView view = tasks.find(id).orElse(null);
        if (view == null) {
            return OrderQueueResult.rejected(id.canonical(), OrderCodes.CODE_TASK_NOT_FOUND,
                    OrderCodes.MSG_NOT_FOUND, TaskState.DRAFT, 0L);
        }
        if (!TASK_KIND.equals(view.spec().kind())) {
            return OrderQueueResult.rejected(id.canonical(), OrderCodes.CODE_BAD_STATE,
                    OrderCodes.MSG_BAD_STATE, view.state(), view.revision());
        }
        CraftRun run = runs.get(id);
        return switch (action) {
            case PAUSE -> pause(view, run);
            case RESUME -> resume(view, run);
            case CANCEL -> cancel(view, run);
            case ACKNOWLEDGE -> acknowledge(view, run);
        };
    }

    private OrderQueueResult pause(TaskView view, CraftRun run) {
        TaskId id = view.id();
        TaskState state = view.state();
        resumePending.remove(id);
        if (state == TaskState.PAUSED) {
            return OrderQueueResult.ok(id.canonical(), state, view.revision(), OrderCodes.MSG_OK,
                    false, false);
        }
        if (state != TaskState.READY && state != TaskState.RUNNING && state != TaskState.WAITING) {
            return OrderQueueResult.rejected(id.canonical(), OrderCodes.CODE_BAD_STATE,
                    OrderCodes.MSG_BAD_STATE, state, view.revision());
        }
        if (run != null && run.windowOpen() && state == TaskState.RUNNING) {
            // The driver holds the auto lease and drains the workbench scene to a safe checkpoint
            // before applying PAUSED. Task stays RUNNING briefly (visible as pauseRequested).
            run.pauseRequested = true;
            return OrderQueueResult.ok(id.canonical(), state, view.revision(),
                    OrderCodes.MSG_PAUSE_REQUESTED, false, true);
        }
        TaskOutcome outcome = tasks.apply(id, TaskAction.PAUSE, view.revision());
        if (!outcome.accepted()) return OrderQueueResult.fromOutcome(outcome);
        if (run != null) {
            run.pauseRequested = false;
            run.cancelNav();
            if (run.phase == CraftRun.Phase.MOVE_WAIT) run.phase = CraftRun.Phase.MOVE_START;
        }
        return OrderQueueResult.ok(id.canonical(), outcome.state(), outcome.revision(),
                OrderCodes.MSG_OK, false, false);
    }

    private OrderQueueResult resume(TaskView view, CraftRun run) {
        TaskId id = view.id();
        TaskState state = view.state();
        if (state == TaskState.RECOVERING) {
            return OrderQueueResult.rejected(id.canonical(), OrderCodes.CODE_RECOVERING_BLOCKS,
                    OrderCodes.MSG_RECOVERING_BLOCKS, state, view.revision());
        }
        if (state != TaskState.PAUSED) {
            return OrderQueueResult.rejected(id.canonical(), OrderCodes.CODE_BAD_STATE,
                    OrderCodes.MSG_BAD_STATE, state, view.revision());
        }
        if (run != null && run.parked) {
            return OrderQueueResult.rejected(id.canonical(), OrderCodes.CODE_SCENE_PARKED,
                    OrderCodes.MSG_SCENE_PARKED, state, view.revision());
        }
        List<TaskView> orders = queueOrder();
        boolean otherActive = false;
        boolean anyRecovering = false;
        for (TaskView other : orders) {
            if (other.id().equals(id)) continue;
            if (other.state() == TaskState.READY || other.state() == TaskState.RUNNING
                    || other.state() == TaskState.WAITING) {
                otherActive = true;
            }
            if (other.state() == TaskState.RECOVERING) anyRecovering = true;
        }
        boolean sceneBusy = false;
        for (CraftRun other : runs.values()) {
            if (other.windowOpen()) sceneBusy = true;
        }
        if (otherActive || anyRecovering || sceneBusy || !control.canAutoRun()
                || !autoGate.getAsBoolean()) {
            // Explicit "continue" is remembered, but the task deliberately stays PAUSED: it never
            // preempts an active order and is re-queued by the coordinator when the slot is free.
            resumePending.add(id);
            return OrderQueueResult.ok(id.canonical(), state, view.revision(),
                    OrderCodes.MSG_RESUME_REQUESTED, true, true);
        }
        TaskOutcome outcome = tasks.apply(id, TaskAction.RESUME, view.revision());
        if (!outcome.accepted()) return OrderQueueResult.fromOutcome(outcome);
        resumePending.remove(id);
        return OrderQueueResult.ok(id.canonical(), outcome.state(), outcome.revision(),
                OrderCodes.MSG_OK, false, false);
    }

    private OrderQueueResult cancel(TaskView view, CraftRun run) {
        TaskId id = view.id();
        TaskState state = view.state();
        resumePending.remove(id);
        if (state.isTerminal()) {
            return OrderQueueResult.fromOutcome(tasks.apply(id, TaskAction.CANCEL, view.revision()));
        }
        if (run != null) run.pauseRequested = false;
        boolean deferred = false;
        if (run != null && run.windowOpen() && run.cleanable) {
            if (state == TaskState.RUNNING) {
                deferred = true;
            } else if ((state == TaskState.PAUSED || state == TaskState.READY
                    || state == TaskState.WAITING) && control.canAutoRun()
                    && autoGate.getAsBoolean()) {
                // Safening pass drains the parked window with a temporary auto lease, then cancels.
                deferred = true;
            }
        }
        if (deferred) {
            run.cancelRequested = true;
            return OrderQueueResult.ok(id.canonical(), state, view.revision(),
                    OrderCodes.MSG_CANCEL_REQUESTED, false, true);
        }
        TaskOutcome outcome = tasks.apply(id, TaskAction.CANCEL, view.revision());
        if (!outcome.accepted()) return OrderQueueResult.fromOutcome(outcome);
        if (run != null) {
            run.cancelRequested = false;
            run.pauseRequested = false;
            run.cancelNav();
        }
        return OrderQueueResult.ok(id.canonical(), outcome.state(), outcome.revision(),
                OrderCodes.MSG_OK, false, false);
    }

    private OrderQueueResult acknowledge(TaskView view, CraftRun run) {
        TaskId id = view.id();
        if (view.state() != TaskState.NEEDS_ATTENTION) {
            return OrderQueueResult.rejected(id.canonical(), OrderCodes.CODE_BAD_STATE,
                    OrderCodes.MSG_BAD_STATE, view.state(), view.revision());
        }
        resumePending.remove(id);
        TaskOutcome outcome = tasks.apply(id, TaskAction.ACKNOWLEDGE, view.revision());
        if (!outcome.accepted()) return OrderQueueResult.fromOutcome(outcome);
        if (run != null) {
            run.pauseRequested = false;
            run.cancelRequested = false;
        }
        return OrderQueueResult.ok(id.canonical(), outcome.state(), outcome.revision(),
                OrderCodes.MSG_OK, false, false);
    }

    // ------------------------------------------------------------------
    // Coordinator tick: drain unsafe scenes, then promote at most one order.

    /** Runs before {@code TaskScheduler.tick} on the client main thread. */
    public void tick(long tick) {
        this.tick = Math.max(0L, tick);
        if (shutdown) return;
        safeWindowPass(this.tick);
        promote(this.tick);
        pruneResumePending();
    }

    private void promote(long tick) {
        List<TaskView> orders = queueOrder();
        String block = blockReason(orders);
        if (!block.isEmpty()) return;
        for (TaskView view : orders) {
            TaskState state = view.state();
            if (state == TaskState.DRAFT) {
                TaskOutcome outcome = tasks.apply(view.id(), TaskAction.START, view.revision());
                if (outcome.accepted()) return;
            } else if (state == TaskState.PAUSED && resumePending.contains(view.id())) {
                CraftRun run = runs.get(view.id());
                if (run != null && run.parked) continue;
                TaskOutcome outcome = tasks.apply(view.id(), TaskAction.RESUME, view.revision());
                if (outcome.accepted()) {
                    resumePending.remove(view.id());
                    return;
                }
            }
        }
    }

    /**
     * Cleans up workbench windows that belong to orders which are no longer RUNNING (scheduler
     * pause/stop, player takeover, cancel after pause, failed parked scenes). A temporary auto
     * lease is taken when the scheduler is not holding one, because {@code WindowExecutor} only
     * allows clicks/close while control is AUTO with a lease.
     */
    private void safeWindowPass(long tick) {
        if (!control.canAutoRun()) return;
        for (CraftRun run : new ArrayList<>(runs.values())) {
            TaskView view = tasks.find(run.taskId).orElse(null);
            if (view == null) continue;
            if (!run.windowOpen()) {
                if (run.parked) {
                    run.parked = false;
                    run.parkReason = "";
                }
                continue;
            }
            if (view.state() == TaskState.RUNNING) continue; // driver drains with its own lease
            ControlLease lease = currentLease();
            if (lease != null && !lease.taskId().equals(run.taskId)) continue;
            boolean temporary = false;
            if (lease == null) {
                lease = control.acquireAuto(run.taskId, tick);
                temporary = lease != null;
            }
            if (lease == null) continue;
            try {
                if (run.cleanable) {
                    QuiesceOutcome outcome = quiesceStep(run, tick);
                    if (outcome == QuiesceOutcome.SAFE) {
                        run.parked = false;
                        run.parkReason = "";
                        if (view.state() == TaskState.PAUSED) {
                            run.phase = CraftRun.Phase.SAFE_CHECKPOINT;
                            run.pauseRequested = false;
                        } else if (view.state() == TaskState.NEEDS_ATTENTION) {
                            run.phase = CraftRun.Phase.SAFE_CHECKPOINT;
                        } else if (view.state().isTerminal()) {
                            run.phase = CraftRun.Phase.DONE;
                            run.cancelRequested = false;
                            run.pauseRequested = false;
                        }
                        if (view.state() == TaskState.PAUSED && run.cancelRequested) {
                            applyCancel(run);
                            run.phase = CraftRun.Phase.DONE;
                            run.cancelRequested = false;
                        }
                    } else if (outcome == QuiesceOutcome.UNSAFE) {
                        park(run);
                        run.pauseRequested = false;
                        if (view.state() == TaskState.PAUSED && run.cancelRequested) {
                            applyCancel(run);
                            run.phase = CraftRun.Phase.DONE;
                            run.cancelRequested = false;
                        }
                    }
                } else {
                    // Parked scene with foreign/uncertain contents: observe only; unblock once the
                    // window is gone (closed by the player or lost).
                    workbench.poll(tick);
                    CraftWorkbenchPort.State state = workbench.state();
                    if (state != CraftWorkbenchPort.State.OPENING
                            && state != CraftWorkbenchPort.State.CONFIRMED) {
                        run.windowActive = false;
                        run.parked = false;
                        run.parkReason = "";
                        if (view.state().isTerminal()) run.phase = CraftRun.Phase.DONE;
                    }
                }
            } finally {
                ControlLease current = currentLease();
                if (temporary && current != null && current.taskId().equals(run.taskId)) {
                    control.releaseAuto(current, tick);
                }
            }
        }
    }

    private void pruneResumePending() {
        resumePending.removeIf(id -> {
            TaskView view = tasks.find(id).orElse(null);
            return view == null || view.state() != TaskState.PAUSED;
        });
    }

    private List<TaskView> queueOrder() {
        List<TaskView> out = new ArrayList<>();
        TaskGroup root;
        try {
            root = tasks.rootGroup();
        } catch (RuntimeException unavailable) {
            return out;
        }
        for (TaskId id : root.orderedChildren()) {
            TaskView view = tasks.find(id).orElse(null);
            if (view != null && TASK_KIND.equals(view.spec().kind())) out.add(view);
        }
        return out;
    }

    private String blockReason(List<TaskView> orders) {
        for (TaskView view : orders) {
            if (view.state() == TaskState.RECOVERING) return BLOCK_RECOVERING;
        }
        for (TaskView view : orders) {
            TaskState state = view.state();
            if (state == TaskState.READY || state == TaskState.RUNNING
                    || state == TaskState.WAITING) {
                return BLOCK_ACTIVE;
            }
        }
        CraftRun scene = unsafeScene();
        if (scene != null) return scene.parked ? BLOCK_PARKED : BLOCK_DRAINING;
        if (storageTaskBusy()) return BLOCK_STORAGE;
        if (!control.canAutoRun()) return BLOCK_NOT_AUTO;
        if (!autoGate.getAsBoolean()) return BLOCK_GATE;
        return "";
    }

    /**
     * Generic-task serialization: a legacy RECOVERING task of any kind blocks auto execution (the
     * scheduler already refuses to run), and an active W3 storage task holds the single window
     * executor, so no order is promoted until it becomes terminal.
     */
    private boolean storageTaskBusy() {
        try {
            for (TaskView view : tasks.list(com.gtnhrts.rts.api.core.TaskFilter.all())) {
                if (TASK_KIND.equals(view.spec().kind())) continue;
                TaskState state = view.state();
                if (state == TaskState.RECOVERING) return true;
                String kind = view.spec().kind().id();
                if (("step1.inventory_check".equals(kind) || "step1.storage_transfer".equals(kind))
                        && (state == TaskState.READY || state == TaskState.RUNNING
                        || state == TaskState.WAITING)) {
                    return true;
                }
            }
        } catch (RuntimeException unavailable) {
            return true;
        }
        return false;
    }

    private CraftRun unsafeScene() {
        for (CraftRun run : runs.values()) {
            if (run.windowOpen()) return run;
        }
        return null;
    }

    private String blockTaskId() {
        for (CraftRun run : runs.values()) {
            if (run.windowOpen()) return run.taskId.canonical();
        }
        return "";
    }

    private long queueRevision() {
        try {
            return tasks.rootGroup().revision();
        } catch (RuntimeException unavailable) {
            return 0L;
        }
    }

    /** Lease currently held by whoever owns AUTO control, or null (PlayerControl has no getter). */
    private ControlLease currentLease() {
        PlayerControlState state = control.state();
        return state == null ? null : state.lease();
    }

    // ------------------------------------------------------------------
    // Snapshot-driven safe checkpoint (quiesce) engine.

    /**
     * Advances one quiesce step: settles any pending click, then returns cursor stack to the
     * player inventory, shift-moves grid stacks back to the inventory, and closes the window only
     * when cursor/grid/result are all empty. Never replays an unconfirmed click; a partially
     * confirmed / timed-out / uncertain click or foreign scene content yields UNSAFE and leaves
     * the scene open for the user.
     */
    QuiesceOutcome quiesceStep(CraftRun run, long tick) {
        if (!run.windowOpen()) return QuiesceOutcome.SAFE;

        if (run.verifyOp != null) {
            WindowSnapshot snapshot = readSafe();
            if (snapshot == null) return QuiesceOutcome.IN_PROGRESS;
            if (!verifyQuiesceOp(run, snapshot, run.verifyOp)) {
                run.parkReason = OrderCodes.CODE_READBACK_MISMATCH;
                return QuiesceOutcome.UNSAFE;
            }
            run.verifyOp = null;
        }

        if (run.pending != null) {
            CraftRun.PendingOp op = run.pending;
            workbench.poll(tick);
            ClickReceipt receipt = workbench.finalReceipt(op.opId());
            if (receipt == null) return QuiesceOutcome.IN_PROGRESS;
            run.pending = null;
            run.lastClickStatus = receipt.status().name();
            if (receipt.status() == ClickStatus.NOT_SENT || receipt.status() == ClickStatus.REJECTED) {
                if (op.type() == CraftRun.OpType.UNWIND || op.type() == CraftRun.OpType.CURSOR_CLEAR) {
                    run.parkReason = OrderCodes.CODE_CLICK_NOT_ACCEPTED;
                    return QuiesceOutcome.UNSAFE;
                }
                // A rejected/unsent forward click changed nothing; the snapshot loop below decides.
            } else if (receipt.status() == ClickStatus.ACCEPTED) {
                run.clicksAccepted = run.clicksSent;
                if (op.type() == CraftRun.OpType.UNWIND || op.type() == CraftRun.OpType.CURSOR_CLEAR
                        || op.type() == CraftRun.OpType.CRAFT) {
                    WindowSnapshot after = readSafe();
                    if (after == null) {
                        run.verifyOp = op;
                        return QuiesceOutcome.IN_PROGRESS;
                    }
                    if (!verifyQuiesceOp(run, after, op)) {
                        run.parkReason = OrderCodes.CODE_READBACK_MISMATCH;
                        return QuiesceOutcome.UNSAFE;
                    }
                }
            } else {
                // Partial / timeout / unknown / uncertain: never continue on an uncertain scene.
                run.parkReason = OrderCodes.CODE_CLICK_NOT_ACCEPTED;
                return QuiesceOutcome.UNSAFE;
            }
        }

        CraftWorkbenchPort.State state = workbench.state();
        if (state == CraftWorkbenchPort.State.OPENING) return QuiesceOutcome.IN_PROGRESS;
        if (state == CraftWorkbenchPort.State.CLOSED) {
            markWindowClosed(run);
            return QuiesceOutcome.SAFE;
        }
        if (state == CraftWorkbenchPort.State.FAILED || state == CraftWorkbenchPort.State.YIELDED
                || state == CraftWorkbenchPort.State.LOST || state == CraftWorkbenchPort.State.NONE) {
            if (run.gridTouched.isEmpty() && !run.cursorTouched) {
                markWindowClosed(run);
                return QuiesceOutcome.SAFE;
            }
            run.parkReason = OrderCodes.CODE_CONTEXT_LOST;
            return QuiesceOutcome.UNSAFE;
        }
        if (state != CraftWorkbenchPort.State.CONFIRMED) return QuiesceOutcome.IN_PROGRESS;
        WindowSnapshot snapshot = readSafe();
        if (snapshot == null || snapshot.slots().size() != OrderCodes.CRAFTING_TABLE_SLOTS) {
            return QuiesceOutcome.IN_PROGRESS;
        }
        WindowIdentity identity = workbench.identity();
        if (identity == null) {
            run.parkReason = OrderCodes.CODE_CONTEXT_LOST;
            return QuiesceOutcome.UNSAFE;
        }

        // 1. Cursor stack back to the player inventory.
        CursorView cursor = snapshot.cursor();
        if (cursor.count() > 0) {
            if (run.gridTouched.isEmpty() && !run.cursorTouched) {
                run.parkReason = OrderCodes.CODE_SCENE_NOT_EMPTY;
                return QuiesceOutcome.UNSAFE;
            }
            String cursorToken = cursor.itemToken() == null ? "" : cursor.itemToken();
            int emptySlot = -1;
            for (WindowSlot slot : snapshot.slots()) {
                if (slot.index() >= OrderCodes.PLAYER_SLOT_FIRST
                        && slot.index() <= OrderCodes.PLAYER_SLOT_LAST && slot.count() == 0) {
                    emptySlot = slot.index();
                    break;
                }
            }
            int targetSlot;
            int targetCountBefore;
            int targetCountAfter;
            int remaining;
            if (emptySlot >= 0) {
                targetSlot = emptySlot;
                targetCountBefore = 0;
                targetCountAfter = cursor.count();
                remaining = 0;
            } else {
                int bestRoom = 0;
                int bestSlot = -1;
                int bestCount = 0;
                for (WindowSlot slot : snapshot.slots()) {
                    if (slot.index() < OrderCodes.PLAYER_SLOT_FIRST
                            || slot.index() > OrderCodes.PLAYER_SLOT_LAST) continue;
                    if (slot.count() <= 0 || slot.count() >= 64) continue;
                    if (!cursorToken.equals(slot.itemToken())) continue;
                    int room = 64 - slot.count();
                    if (room > bestRoom) {
                        bestRoom = room;
                        bestSlot = slot.index();
                        bestCount = slot.count();
                    }
                }
                if (bestSlot < 0) {
                    run.parkReason = OrderCodes.CODE_INVENTORY_FULL;
                    return QuiesceOutcome.UNSAFE;
                }
                targetSlot = bestSlot;
                targetCountBefore = bestCount;
                int moved = Math.min(cursor.count(), bestRoom);
                targetCountAfter = bestCount + moved;
                remaining = cursor.count() - moved;
            }
            String opId = nextOpId(run);
            // ClickOp expectations describe the clicked slot's current content, not the cursor.
            String slotTokenBefore = targetCountBefore > 0 ? cursorToken : "";
            ClickOp op = new ClickOp(opId, identity, targetSlot, ClickKind.PLACE, 0, slotTokenBefore,
                    targetCountBefore);
            run.pending = new CraftRun.PendingOp(opId, CraftRun.OpType.CURSOR_CLEAR, targetSlot,
                    cursorToken, remaining, targetCountAfter, 0, 0);
            if (!sendQuiesceClick(run, op)) return QuiesceOutcome.UNSAFE;
            return QuiesceOutcome.IN_PROGRESS;
        }

        // 2. Grid stacks back to the player inventory; only slots this run placed into may be moved.
        WindowSlot firstGrid = null;
        for (WindowSlot slot : snapshot.slots()) {
            if (slot.index() < OrderCodes.GRID_SLOT_FIRST
                    || slot.index() > OrderCodes.GRID_SLOT_LAST || slot.count() == 0) continue;
            if (firstGrid == null) firstGrid = slot;
        }
        if (firstGrid != null) {
            for (WindowSlot slot : snapshot.slots()) {
                if (slot.index() < OrderCodes.GRID_SLOT_FIRST
                        || slot.index() > OrderCodes.GRID_SLOT_LAST || slot.count() == 0) continue;
                if (!run.gridTouched.contains(slot.index())) {
                    run.parkReason = OrderCodes.CODE_SCENE_NOT_EMPTY;
                    return QuiesceOutcome.UNSAFE;
                }
            }
            String token = firstGrid.itemToken();
            if (token == null || token.isEmpty()) {
                run.parkReason = OrderCodes.CODE_READBACK_MISMATCH;
                return QuiesceOutcome.UNSAFE;
            }
            int preInv = inventoryCount(snapshot, token);
            String opId = nextOpId(run);
            ClickOp op = new ClickOp(opId, identity, firstGrid.index(), ClickKind.QUICK_MOVE, 0,
                    token, firstGrid.count());
            run.gridTouched.remove(firstGrid.index());
            run.pending = new CraftRun.PendingOp(opId, CraftRun.OpType.UNWIND, firstGrid.index(),
                    token, 0, 0, preInv, firstGrid.count());
            if (!sendQuiesceClick(run, op)) return QuiesceOutcome.UNSAFE;
            return QuiesceOutcome.IN_PROGRESS;
        }

        // 3. An occupied result slot with an empty grid cannot be resolved safely here.
        WindowSlot result = slotAt(snapshot, OrderCodes.RESULT_SLOT);
        if (result != null && result.count() > 0) {
            run.parkReason = OrderCodes.CODE_READBACK_MISMATCH;
            return QuiesceOutcome.UNSAFE;
        }

        // 4. Clean scene: close only now.
        CloseReceipt receipt;
        try {
            receipt = workbench.close(CloseReason.NORMAL);
        } catch (RuntimeException unavailable) {
            run.parkReason = OrderCodes.CODE_CLOSE_FAILED;
            return QuiesceOutcome.UNSAFE;
        }
        if (receipt == null) {
            run.parkReason = OrderCodes.CODE_CLOSE_FAILED;
            return QuiesceOutcome.UNSAFE;
        }
        run.lastClickStatus = receipt.status().name();
        if (receipt.status() == CloseStatus.CLOSED || receipt.status() == CloseStatus.ALREADY_CLOSED) {
            markWindowClosed(run);
            return QuiesceOutcome.SAFE;
        }
        run.parkReason = OrderCodes.CODE_CLOSE_FAILED;
        return QuiesceOutcome.UNSAFE;
    }

    private boolean sendQuiesceClick(CraftRun run, ClickOp op) {
        ClickReceipt receipt;
        try {
            receipt = workbench.click(op);
        } catch (RuntimeException unavailable) {
            run.pending = null;
            run.parkReason = OrderCodes.CODE_CLICK_NOT_ACCEPTED;
            return false;
        }
        if (receipt == null) {
            run.pending = null;
            run.parkReason = OrderCodes.CODE_CLICK_NOT_ACCEPTED;
            return false;
        }
        run.lastClickStatus = receipt.status().name();
        if (receipt.status() == ClickStatus.NOT_SENT || receipt.status() == ClickStatus.REJECTED) {
            run.pending = null;
            run.parkReason = OrderCodes.CODE_CLICK_NOT_ACCEPTED;
            return false;
        }
        return true;
    }

    /**
     * Verifies the effect of a click that was accepted right before pause/cancel reached the
     * driver. A CRAFT that already landed is counted as done here (accepted receipt + readback),
     * so resuming never crafts the same batch twice.
     */
    private boolean verifyQuiesceOp(CraftRun run, WindowSnapshot snapshot, CraftRun.PendingOp op) {
        if (op.type() == CraftRun.OpType.CRAFT) {
            if (!CraftOrderDriver.verifyForward(run, snapshot, op)) return false;
            run.batchesDone++;
            run.outputsProduced += run.outputPerCraft;
            run.gridTouched.clear();
            run.cursorTouched = false;
            run.note("batches.done", Integer.toString(run.batchesDone));
            run.note("outputs.produced", Integer.toString(run.outputsProduced));
            return true;
        }
        if (op.type() == CraftRun.OpType.UNWIND) {
            WindowSlot slot = slotAt(snapshot, op.slot());
            if (slot == null || slot.count() != 0) return false;
            return inventoryCount(snapshot, op.token()) == op.preInvTotal() + op.movedCount();
        }
        if (op.type() == CraftRun.OpType.CURSOR_CLEAR) {
            CursorView cursor = snapshot.cursor();
            if (cursor.count() != op.expectedCursorAfter()) return false;
            if (cursor.count() > 0 && !op.token().equals(cursor.itemToken())) return false;
            WindowSlot slot = slotAt(snapshot, op.slot());
            if (slot == null || slot.count() != op.expectedPlayerSlotCount()) return false;
            if (slot.count() > 0 && !op.token().equals(slot.itemToken())) return false;
            return true;
        }
        return false;
    }

    void markWindowClosed(CraftRun run) {
        run.windowActive = false;
        run.pending = null;
        run.verifyOp = null;
        run.gridTouched.clear();
        run.cursorTouched = false;
        run.quiesceIntent = CraftRun.QuiesceIntent.NONE;
        run.note("window.state", "closed");
    }

    void park(CraftRun run) {
        run.parked = true;
        run.cleanable = false;
        if (run.parkReason == null || run.parkReason.isEmpty()) {
            run.parkReason = OrderCodes.CODE_CLICK_NOT_ACCEPTED;
        }
        run.note("parked", "true");
        run.note("park.reason", run.parkReason);
    }

    void noteWindowState(CraftRun run) {
        CraftWorkbenchPort.State state = workbench.state();
        run.note("window.state", state == null ? "" : state.name());
        if (state == null || (state != CraftWorkbenchPort.State.OPENING
                && state != CraftWorkbenchPort.State.CONFIRMED)) {
            run.windowActive = false;
        }
    }

    // ------------------------------------------------------------------
    // Read-only state for W6/W7.

    /** Rebuilds the queue view from the current task records plus in-memory queue state. */
    public OrderQueueView view() {
        List<TaskView> orders = queueOrder();
        String block = blockReason(orders);
        String blockTask = "";
        if (BLOCK_RECOVERING.equals(block) || BLOCK_ACTIVE.equals(block)) {
            for (TaskView view : orders) {
                if ((BLOCK_RECOVERING.equals(block) && view.state() == TaskState.RECOVERING)
                        || (BLOCK_ACTIVE.equals(block) && (view.state() == TaskState.READY
                                || view.state() == TaskState.RUNNING
                                || view.state() == TaskState.WAITING))) {
                    blockTask = view.id().canonical();
                    break;
                }
            }
        } else if (BLOCK_DRAINING.equals(block) || BLOCK_PARKED.equals(block)) {
            blockTask = blockTaskId();
        }
        List<OrderQueueView.Entry> entries = new ArrayList<>();
        String activeTaskId = "";
        for (TaskView view : orders) {
            TaskState state = view.state();
            CraftRun run = runs.get(view.id());
            boolean active = state == TaskState.READY || state == TaskState.RUNNING
                    || state == TaskState.WAITING;
            if (active && activeTaskId.isEmpty()) activeTaskId = view.id().canonical();
            CraftOrderParams parsed = CraftOrderParams.parse(view.spec().params());
            boolean parked = run != null && run.parked;
            String failureCode = "";
            String failureKey = "";
            if (view.failure() != null) {
                failureCode = view.failure().code();
                failureKey = view.failure().messageKey();
            }
            entries.add(new OrderQueueView.Entry(view.id().canonical(),
                    parsed == null ? "" : parsed.recipeId().canonical(),
                    parsed == null ? "" : parsed.goalKey(),
                    parsed == null ? 0 : parsed.quantity(),
                    view.progress().done(), state.name(), view.revision(),
                    state == TaskState.DRAFT && !activeTaskId.isEmpty(), active,
                    resumePending.contains(view.id()),
                    run != null && run.pauseRequested, run != null && run.cancelRequested,
                    parked, run == null ? "" : run.parkReason,
                    run == null ? "" : run.phase.name(), failureCode, failureKey,
                    parsed == null ? "" : parsed.planId(),
                    state == TaskState.READY || state == TaskState.RUNNING
                            || state == TaskState.WAITING,
                    state == TaskState.PAUSED && !parked,
                    !state.isTerminal(), state == TaskState.NEEDS_ATTENTION,
                    state == TaskState.RECOVERING));
        }
        return new OrderQueueView(tick, activeTaskId, entries,
                BLOCK_RECOVERING.equals(block), !block.isEmpty(), block, blockTask);
    }

    /** Alias for W6/W7 readability. */
    public OrderQueueView queueView() {
        return view();
    }

    /** World-scoped evidence of one order (empty when the order never started in this world). */
    public Map<String, String> evidence(String taskIdText) {
        try {
            CraftRun run = runs.get(TaskId.parse(taskIdText));
            return run == null ? Map.of() : run.evidenceSnapshot();
        } catch (RuntimeException invalid) {
            return Map.of();
        }
    }

    /** True when a RECOVERING craft order currently blocks promotion. */
    public boolean recovering() {
        for (TaskView view : queueOrder()) {
            if (view.state() == TaskState.RECOVERING) return true;
        }
        return false;
    }

    /** World exit / module disable: drop in-memory scene state; never touches task records. */
    public void shutdown(String reason) {
        shutdown = true;
        String trigger = reason == null || reason.isEmpty() ? "world_exit" : reason;
        for (CraftRun run : runs.values()) {
            if (run.windowOpen()) {
                try {
                    workbench.abortPending(trigger);
                } catch (RuntimeException ignored) {
                    // Nothing else can be done without a world; the task will be RECOVERING.
                }
                run.windowActive = false;
            }
            run.cancelNav();
            run.pending = null;
            run.verifyOp = null;
            run.pauseRequested = false;
            run.cancelRequested = false;
            run.parked = false;
            run.parkReason = "";
            run.quiesceIntent = CraftRun.QuiesceIntent.NONE;
        }
        runs.clear();
        resumePending.clear();
    }

    /** Test/diagnostics only: whether the runtime was shut down. */
    public boolean isShutdown() {
        return shutdown;
    }

    // ------------------------------------------------------------------
    // Small snapshot helpers.

    private WindowSnapshot readSafe() {
        try {
            return workbench.read();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private String nextOpId(CraftRun run) {
        run.clicksSent++;
        return "craft-" + run.taskId.canonical() + "-" + run.clicksSent;
    }

    static WindowSlot slotAt(WindowSnapshot snapshot, int index) {
        for (WindowSlot slot : snapshot.slots()) {
            if (slot.index() == index) return slot;
        }
        return null;
    }

    static int inventoryCount(WindowSnapshot snapshot, String tokenCanonical) {
        int total = 0;
        for (WindowSlot slot : snapshot.slots()) {
            if (slot.index() < OrderCodes.PLAYER_SLOT_FIRST
                    || slot.index() > OrderCodes.PLAYER_SLOT_LAST) continue;
            if (slot.count() > 0 && tokenCanonical.equals(slot.itemToken())) total += slot.count();
        }
        return total;
    }

}
