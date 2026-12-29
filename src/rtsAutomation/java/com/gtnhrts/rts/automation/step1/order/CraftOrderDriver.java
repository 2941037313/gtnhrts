package com.gtnhrts.rts.automation.step1.order;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.interact.ClickKind;
import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickReceipt;
import com.gtnhrts.rts.api.interact.ClickStatus;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.CloseReceipt;
import com.gtnhrts.rts.api.interact.CloseStatus;
import com.gtnhrts.rts.api.interact.CursorView;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.interact.WindowSlot;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.NavigationHandle;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationService;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.storage.flow.FlowArgs;
import com.gtnhrts.rts.autocore.storage.flow.FlowConstraints;
import com.gtnhrts.rts.autocore.storage.flow.FlowKind;
import com.gtnhrts.rts.autocore.storage.flow.FlowRequest;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.automation.step1.contract.Step1RecipeSource;
import com.gtnhrts.rts.automation.step1.contract.Step1StationSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * {@code step1.craft_order} task driver: one controlled crafting order, executed in a strictly
 * stepwise state machine. Every world change goes through either an {@code automation.fetch}
 * instruction (W3 handler) or the {@link CraftWorkbenchPort} (W1a {@code WindowExecutor}); clicks
 * are only advanced after a FINAL receipt and a matching readback, and a non-accepted, uncertain or
 * mismatching click stops immediately without replay.
 *
 * <p>Registered once (on module load) against the shared {@code TaskKindRegistry}; the per-world
 * state and ports are resolved through the supplier on every callback, so the same driver instance
 * can be rebound to each new world and never carries state across worlds.
 */
public final class CraftOrderDriver implements TaskDriver {

    /** Wraps one world-scoped {@link OrderQueueRuntime}; empty when no world session is active. */
    public interface RuntimeProvider {
        OrderQueueRuntime current();
    }

    private final Supplier<OrderQueueRuntime> runtime;

    public CraftOrderDriver(Supplier<OrderQueueRuntime> runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    @Override
    public TaskKind kind() {
        return OrderQueueRuntime.TASK_KIND;
    }

    // ------------------------------------------------------------------
    // TaskDriver lifecycle callbacks.

    @Override
    public void onStart(TaskContext c) {
        OrderQueueRuntime rt = runtime.get();
        if (rt == null) return;
        CraftRun run = rt.beginRun(c.taskId(), c.spec().params(), c.tick());
        reportProgress(c, run, 0, OrderCodes.DETAIL_INIT);
    }

    @Override
    public void onTick(TaskContext c) {
        OrderQueueRuntime rt = runtime.get();
        if (rt == null) return;
        CraftRun run = rt.run(c.taskId());
        if (run == null) run = rt.beginRun(c.taskId(), c.spec().params(), c.tick());
        tickRun(c, rt, run);
    }

    @Override
    public void onInstructionResult(TaskContext c, InstructionResult result) {
        OrderQueueRuntime rt = runtime.get();
        if (rt == null || result == null) return;
        CraftRun run = rt.run(c.taskId());
        if (run == null || run.phase != CraftRun.Phase.FETCH_WAIT) return;
        run.fetchInstructionId = "";
        run.note("fetch.result", result.status().name());
        if (!result.code().isEmpty()) run.note("fetch.code", result.code());
        // Real fetch flow (not a W3 transfer task) does not update the W3 stock source by itself:
        // refresh/invalidate it before ensureStep re-evaluates the deficit.
        rt.syncAfterFetch(c.taskId(), result.status(), c.tick());
        TaskState state = rt.taskState(c.taskId());
        boolean paused = state == TaskState.PAUSED;
        switch (result.status()) {
            case COMPLETED -> run.phase = CraftRun.Phase.ENSURE;
            case CANCELLED -> {
                if (state == TaskState.RUNNING || paused) {
                    // Player yield / control pause: nothing is assumed; re-check stock on resume.
                    run.fetchRounds = Math.max(0, run.fetchRounds - 1);
                    run.phase = CraftRun.Phase.ENSURE;
                }
            }
            case PARTIAL, FAILED -> {
                if (paused || (state == TaskState.RUNNING && !rt.control().canAutoRun())) {
                    run.fetchRounds = Math.max(0, run.fetchRounds - 1);
                    run.phase = CraftRun.Phase.ENSURE;
                } else {
                    run.pendingFailure = fetchFailure(result);
                    run.phase = CraftRun.Phase.FAIL_WAIT;
                }
            }
            case UNCERTAIN -> {
                // TaskScheduler already marked the task NEEDS_ATTENTION for UNCERTAIN (RTS-CORE-009).
                // Record evidence; never retry or claim success. The run stays at ENSURE so an
                // explicit ACKNOWLEDGE + RESUME re-observes stock and issues a fresh fetch attempt
                // after re-validation (onResume is not guaranteed if resume follows immediately).
                run.pendingFailure = fetchFailure(result);
                run.phase = CraftRun.Phase.ENSURE;
                run.note("fetch.uncertain", "true");
            }
            default -> run.phase = CraftRun.Phase.ENSURE;
        }
    }

    @Override
    public void onPause(TaskContext c) {
        OrderQueueRuntime rt = runtime.get();
        if (rt == null) return;
        CraftRun run = rt.run(c.taskId());
        if (run == null) return;
        run.cancelNav();
        if (run.phase == CraftRun.Phase.MOVE_WAIT) run.phase = CraftRun.Phase.MOVE_START;
        run.note("paused", "scheduler");
        // An open workbench window is drained to a safe checkpoint by OrderQueueRuntime's
        // safeWindowPass once control is AUTO again; onPause itself performs no click.
    }

    @Override
    public void onResume(TaskContext c) {
        OrderQueueRuntime rt = runtime.get();
        if (rt == null) return;
        CraftRun run = rt.run(c.taskId());
        if (run == null) return;
        run.resumed = true;
        run.cancelNav();
        run.verifyRetries = 0;
        run.closeAttempts = 0;
        run.note("resumed", "true");
        // Re-validation on resume: never replay an old click or instruction; re-read the scene and
        // re-check stock/position from the current phase before continuing.
        if (run.phase == CraftRun.Phase.FAIL_WAIT) {
            // Only reachable after NEEDS_ATTENTION -> ACKNOWLEDGE -> RESUME (e.g. uncertain fetch).
            // Re-run from material validation (or INIT when the plan was never computed).
            run.quiesceIntent = CraftRun.QuiesceIntent.NONE;
            if (!run.windowOpen() && !run.parked) {
                run.pendingFailure = null;
                run.phase = run.recipe != null && !run.placements.isEmpty()
                        ? CraftRun.Phase.ENSURE : CraftRun.Phase.INIT;
            }
            return;
        }
        if (run.phase == CraftRun.Phase.INIT || run.phase == CraftRun.Phase.ENSURE
                || run.phase == CraftRun.Phase.SAFE_CHECKPOINT) {
            if (run.phase == CraftRun.Phase.SAFE_CHECKPOINT) {
                run.phase = run.totalBatches() > 0 && run.batchesDone >= run.totalBatches()
                        ? CraftRun.Phase.CLOSE : CraftRun.Phase.BENCH_OPEN;
            }
            return;
        }
        if (run.totalBatches() > 0 && run.batchesDone >= run.totalBatches()) {
            run.phase = CraftRun.Phase.CLOSE;
            return;
        }
        if (run.phase == CraftRun.Phase.MOVE_WAIT || run.phase == CraftRun.Phase.MOVE_START) {
            run.phase = CraftRun.Phase.MOVE_START;
            return;
        }
        if (run.phase == CraftRun.Phase.FETCH_MOVE_START
                || run.phase == CraftRun.Phase.FETCH_MOVE_WAIT) {
            run.phase = CraftRun.Phase.FETCH_MOVE_START;
            return;
        }
        if (run.phase == CraftRun.Phase.FETCH_SEND || run.phase == CraftRun.Phase.FETCH_WAIT) {
            // The fetch instruction was never admitted or was cancelled by the pause; re-check stock.
            if (run.phase == CraftRun.Phase.FETCH_WAIT) {
                run.fetchRounds = Math.max(0, run.fetchRounds - 1);
            }
            run.phase = CraftRun.Phase.ENSURE;
            return;
        }
        if (run.phase == CraftRun.Phase.CLOSE_FOR_FETCH
                || run.phase == CraftRun.Phase.FETCH_DEFICIT) {
            run.phase = run.deficit.isEmpty() ? CraftRun.Phase.BENCH_OPEN
                    : CraftRun.Phase.FETCH_DEFICIT;
            return;
        }
        if (run.phase == CraftRun.Phase.CLOSE) {
            run.closeAttempts = 0;
            return;
        }
        if (run.windowOpen()) {
            if (run.pending != null) {
                run.phase = CraftRun.Phase.CLICK_WAIT;
            } else if (run.verifyOp != null) {
                run.phase = CraftRun.Phase.CLICK_VERIFY;
            } else {
                run.phase = CraftRun.Phase.BENCH_CHECK;
            }
        } else {
            run.pending = null;
            run.verifyOp = null;
            run.phase = CraftRun.Phase.BENCH_OPEN;
        }
    }

    @Override
    public void onCancel(TaskContext c) {
        OrderQueueRuntime rt = runtime.get();
        if (rt == null) return;
        CraftRun run = rt.run(c.taskId());
        if (run == null) return;
        run.cancelNav();
        run.pauseRequested = false;
        run.cancelRequested = false;
        run.note("cancelled", "scheduler");
        if (run.windowOpen()) {
            // No lease may be held here; the runtime's safeWindowPass drains or parks the scene.
            return;
        }
        run.pending = null;
        run.verifyOp = null;
        run.phase = CraftRun.Phase.DONE;
        run.note("outcome", "CANCELLED");
    }

    @Override
    public void onRecover(TaskContext c, RecoveryReport report) {
        // First-step policy: a RECOVERING order is never resumed, replayed or converted to another
        // non-terminal state. Only the user may reconcile and cancel it. Drop any local scene state.
        OrderQueueRuntime rt = runtime.get();
        if (rt == null) return;
        CraftRun run = rt.run(c.taskId());
        if (run == null) return;
        run.cancelNav();
        run.pending = null;
        run.verifyOp = null;
        run.phase = CraftRun.Phase.DONE;
        run.note("recover", "not-resumed");
    }

    // ------------------------------------------------------------------
    // Step dispatch.

    private void tickRun(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        if (run.phase == CraftRun.Phase.DONE) return;
        long tick = c.tick();
        if (run.parked && !run.windowOpen()) {
            run.parked = false;
            run.parkReason = "";
            run.cleanable = true;
        }
        if (run.cancelRequested) {
            handleCancelRequest(c, rt, run, tick);
            return;
        }
        if (run.pauseRequested) {
            handlePauseRequest(c, rt, run, tick);
            return;
        }
        if (run.phase == CraftRun.Phase.FAIL_WAIT) {
            handleFailure(c, rt, run, tick);
            return;
        }
        if (!rt.control().canAutoRun()) {
            // Manual takeover / global pause: make no new clicks or requests.
            return;
        }
        switch (run.phase) {
            case INIT -> initStep(c, rt, run);
            case ENSURE -> ensureStep(c, rt, run);
            case FETCH_WAIT -> { }
            case MOVE_START -> moveStartStep(c, rt, run);
            case MOVE_WAIT -> moveWaitStep(c, rt, run);
            case BENCH_OPEN -> benchOpenStep(c, rt, run);
            case BENCH_OPEN_WAIT -> benchOpenWaitStep(c, rt, run);
            case BENCH_CHECK -> benchCheckStep(c, rt, run);
            case CLOSE_FOR_FETCH -> closeForFetchStep(c, rt, run);
            case FETCH_DEFICIT -> fetchDeficitStep(c, rt, run);
            case PLACE_STEP -> placeStep(c, rt, run);
            case CLICK_WAIT -> clickWaitStep(c, rt, run);
            case CLICK_VERIFY -> clickVerifyStep(c, rt, run);
            case CRAFT_PREP -> craftPrepStep(c, rt, run);
            case BATCH_ADVANCE -> batchAdvanceStep(c, rt, run);
            case CLOSE -> closeStep(c, rt, run);
            case FETCH_MOVE_START -> fetchMoveStartStep(c, rt, run);
            case FETCH_MOVE_WAIT -> fetchMoveWaitStep(c, rt, run);
            case FETCH_SEND -> fetchSendStep(c, rt, run);
            case SAFE_CHECKPOINT -> { }
            default -> { }
        }
    }

    // ------------------------------------------------------------------
    // Deferred pause / cancel / failure handling.

    private void handlePauseRequest(TaskContext c, OrderQueueRuntime rt, CraftRun run, long tick) {
        if (run.parked) {
            run.pauseRequested = false;
            if (run.pendingFailure == null) run.pendingFailure = failureForPark(run);
            run.phase = CraftRun.Phase.FAIL_WAIT;
            return;
        }
        if (run.windowOpen()) {
            OrderQueueRuntime.QuiesceOutcome outcome = rt.quiesceStep(run, tick);
            if (outcome == OrderQueueRuntime.QuiesceOutcome.SAFE) {
                rt.markWindowClosed(run);
                if (rt.applyPause(run)) {
                    run.phase = CraftRun.Phase.SAFE_CHECKPOINT;
                    run.detailKey = OrderCodes.DETAIL_PAUSED;
                    reportProgress(c, run, run.batchesDone, OrderCodes.DETAIL_PAUSED);
                }
                run.pauseRequested = false;
            } else if (outcome == OrderQueueRuntime.QuiesceOutcome.UNSAFE) {
                rt.park(run);
                run.pauseRequested = false;
                if (run.pendingFailure == null) run.pendingFailure = failureForPark(run);
                run.phase = CraftRun.Phase.FAIL_WAIT;
            }
            return;
        }
        if (rt.applyPause(run)) {
            run.phase = CraftRun.Phase.SAFE_CHECKPOINT;
            run.detailKey = OrderCodes.DETAIL_PAUSED;
            reportProgress(c, run, run.batchesDone, OrderCodes.DETAIL_PAUSED);
        }
        run.pauseRequested = false;
    }

    private void handleCancelRequest(TaskContext c, OrderQueueRuntime rt, CraftRun run, long tick) {
        if (run.parked) {
            rt.applyCancel(run);
            run.cancelRequested = false;
            run.pauseRequested = false;
            run.phase = CraftRun.Phase.DONE;
            run.note("outcome", "CANCELLED");
            return;
        }
        if (run.windowOpen()) {
            OrderQueueRuntime.QuiesceOutcome outcome = rt.quiesceStep(run, tick);
            if (outcome == OrderQueueRuntime.QuiesceOutcome.SAFE) {
                rt.markWindowClosed(run);
                rt.applyCancel(run);
                run.cancelRequested = false;
                run.pauseRequested = false;
                run.phase = CraftRun.Phase.DONE;
                run.note("outcome", "CANCELLED");
            } else if (outcome == OrderQueueRuntime.QuiesceOutcome.UNSAFE) {
                rt.park(run);
                run.pendingFailure = failureForPark(run);
                rt.applyCancel(run);
                run.cancelRequested = false;
                run.pauseRequested = false;
                run.phase = CraftRun.Phase.DONE;
                run.note("outcome", "CANCELLED");
                run.note("parked.cancel", "true");
            }
            return;
        }
        rt.applyCancel(run);
        run.cancelRequested = false;
        run.pauseRequested = false;
        run.phase = CraftRun.Phase.DONE;
        run.note("outcome", "CANCELLED");
    }

    private void handleFailure(TaskContext c, OrderQueueRuntime rt, CraftRun run, long tick) {
        if (run.parked) {
            failTaskNow(c, run);
            return;
        }
        if (run.windowOpen()) {
            OrderQueueRuntime.QuiesceOutcome outcome = rt.quiesceStep(run, tick);
            if (outcome == OrderQueueRuntime.QuiesceOutcome.SAFE) {
                rt.markWindowClosed(run);
                failTaskNow(c, run);
            } else if (outcome == OrderQueueRuntime.QuiesceOutcome.UNSAFE) {
                rt.park(run);
                failTaskNow(c, run);
            }
            return;
        }
        failTaskNow(c, run);
    }

    private void failTaskNow(TaskContext c, CraftRun run) {
        TaskFailure failure = run.pendingFailure != null ? run.pendingFailure
                : OrderCodesAccess.fail(OrderCodes.CODE_READBACK_MISMATCH,
                        OrderCodes.MSG_READBACK_MISMATCH);
        try {
            c.fail(failure);
        } catch (RuntimeException ignored) {
            // Task may already be terminal/paused; evidence remains in the run for the queue view.
        }
        run.phase = CraftRun.Phase.DONE;
        run.note("outcome", "FAILED");
        run.note("failure.code", failure.code());
        run.note("failure.message", failure.messageKey());
    }

    private TaskFailure failureForPark(CraftRun run) {
        String reason = run.parkReason == null ? "" : run.parkReason;
        String code = switch (reason) {
            case OrderCodes.CODE_CLICK_NOT_ACCEPTED -> OrderCodes.CODE_CLICK_NOT_ACCEPTED;
            case OrderCodes.CODE_SCENE_NOT_EMPTY -> OrderCodes.CODE_SCENE_NOT_EMPTY;
            case OrderCodes.CODE_CONTEXT_LOST -> OrderCodes.CODE_CONTEXT_LOST;
            case OrderCodes.CODE_CLOSE_FAILED -> OrderCodes.CODE_CLOSE_FAILED;
            case OrderCodes.CODE_INVENTORY_FULL -> OrderCodes.CODE_INVENTORY_FULL;
            case OrderCodes.CODE_READBACK_MISMATCH -> OrderCodes.CODE_READBACK_MISMATCH;
            default -> OrderCodes.CODE_READBACK_MISMATCH;
        };
        String key = switch (code) {
            case OrderCodes.CODE_CLICK_NOT_ACCEPTED -> OrderCodes.MSG_CLICK_NOT_ACCEPTED;
            case OrderCodes.CODE_SCENE_NOT_EMPTY -> OrderCodes.MSG_SCENE_NOT_EMPTY;
            case OrderCodes.CODE_CONTEXT_LOST -> OrderCodes.MSG_CONTEXT_LOST;
            case OrderCodes.CODE_CLOSE_FAILED -> OrderCodes.MSG_CLOSE_FAILED;
            case OrderCodes.CODE_INVENTORY_FULL -> OrderCodes.MSG_INVENTORY_FULL;
            default -> OrderCodes.MSG_READBACK_MISMATCH;
        };
        return OrderCodesAccess.fail(code, key, "park", reason, "phase", run.phase.name(),
                "last.click", run.lastClickStatus, "batch", Integer.toString(run.batchesDone + 1));
    }

    private void failRun(CraftRun run, String code, String messageKey, String... keyValues) {
        run.pendingFailure = OrderCodesAccess.fail(code, messageKey, keyValues);
        run.phase = CraftRun.Phase.FAIL_WAIT;
        run.note("failure.code", code);
    }

    private void failParked(CraftRun run, String code, String messageKey, String... keyValues) {
        run.pendingFailure = OrderCodesAccess.fail(code, messageKey, keyValues);
        run.parked = true;
        run.cleanable = false;
        run.parkReason = code;
        run.phase = CraftRun.Phase.FAIL_WAIT;
        run.note("parked", "true");
        run.note("park.reason", code);
        run.note("failure.code", code);
    }

    // ------------------------------------------------------------------
    // INIT / material fetch.

    private void initStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        if (!run.paramsValid || run.params == null) {
            failRun(run, OrderCodes.CODE_INVALID_ORDER, OrderCodes.MSG_INVALID, "reason", "params");
            return;
        }
        CraftOrderParams params = run.params;
        Recipe recipe = rt.recipes().recipe(params.recipeId()).orElse(null);
        if (recipe == null) {
            failRun(run, OrderCodes.CODE_RECIPE_UNKNOWN, OrderCodes.MSG_RECIPE_UNKNOWN,
                    "recipe", params.recipeId().canonical());
            return;
        }
        if (recipe.kind() != RecipeKind.CRAFTING
                || !"crafting.table".equals(recipe.machineGroup())) {
            failRun(run, OrderCodes.CODE_UNSUPPORTED_RECIPE, OrderCodes.MSG_UNSUPPORTED_RECIPE,
                    "recipe", recipe.id().canonical());
            return;
        }
        if (recipe.outputs().size() != 1) {
            failRun(run, OrderCodes.CODE_UNSUPPORTED_RECIPE, OrderCodes.MSG_UNSUPPORTED_RECIPE,
                    "reason", "outputs");
            return;
        }
        OutputSpec output = recipe.outputs().get(0);
        if (output.role() != OutputRole.PRIMARY || output.item() == null || output.fluid() != null
                || output.chanceBp() != 10_000 || output.count() < 1) {
            failRun(run, OrderCodes.CODE_UNSUPPORTED_RECIPE, OrderCodes.MSG_UNSUPPORTED_RECIPE,
                    "reason", "output");
            return;
        }
        run.recipe = recipe;
        run.outputItem = output.item();
        run.outputPerCraft = output.count();

        Step1RecipeSource.GridLayout layout = rt.recipes().layout(recipe.id()).orElse(null);
        List<Integer> slotToInput;
        if (layout != null) {
            if (layout.slotToInput().size() != 9) {
                failRun(run, OrderCodes.CODE_LAYOUT_UNAVAILABLE,
                        OrderCodes.MSG_LAYOUT_UNAVAILABLE, "reason", "size");
                return;
            }
            slotToInput = layout.slotToInput();
        } else {
            // Shapeless recipes have no stored layout: one ingredient per occupied cell in list
            // order, placed row-major over the 3x3 grid (vanilla shapeless matching ignores order).
            int count = recipe.inputs().size();
            if (count < 1 || count > 9) {
                failRun(run, OrderCodes.CODE_LAYOUT_UNAVAILABLE,
                        OrderCodes.MSG_LAYOUT_UNAVAILABLE, "reason", "shapeless-size");
                return;
            }
            List<Integer> cells = new ArrayList<>();
            for (int cell = 0; cell < 9; cell++) cells.add(cell < count ? cell : -1);
            slotToInput = cells;
        }

        // Deterministic material selection: first alternative (sorted canonical, as produced by
        // W4) with enough remaining confirmed stock for every cell using that ingredient.
        if (!rt.stock().known()) {
            failRun(run, OrderCodes.CODE_STOCK_UNKNOWN, OrderCodes.MSG_STOCK_UNKNOWN,
                    "reason", rt.stock().unknownReasonKey());
            return;
        }
        Map<String, Integer> remaining = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, Integer> entry : rt.stock().confirmedStock().entrySet()) {
            if (entry.getKey() instanceof ItemKey item && entry.getValue() != null) {
                remaining.put(item.canonical(), Math.max(0, entry.getValue()));
            }
        }
        Map<Integer, Integer> occurrences = new LinkedHashMap<>();
        for (Integer index : slotToInput) {
            if (index != null && index >= 0) occurrences.merge(index, 1, Integer::sum);
        }
        Map<Integer, ItemKey> chosen = new LinkedHashMap<>();
        int totalBatches = run.totalBatches();
        for (int cell = 0; cell < 9; cell++) {
            Integer index = slotToInput.get(cell);
            if (index == null || index < 0) continue;
            if (index >= recipe.inputs().size()) {
                failRun(run, OrderCodes.CODE_LAYOUT_UNAVAILABLE, OrderCodes.MSG_LAYOUT_UNAVAILABLE,
                        "reason", "index");
                return;
            }
            if (chosen.containsKey(index)) continue;
            Ingredient ingredient = recipe.inputs().get(index);
            int occurrence = occurrences.getOrDefault(index, 1);
            if (ingredient.use() != IngredientUse.CONSUME || ingredient.count() != 1
                    || ingredient.consumeChanceBp() != 10_000 || ingredient.anyOfItems().isEmpty()
                    || !ingredient.anyOfFluids().isEmpty()) {
                failRun(run, OrderCodes.CODE_UNSUPPORTED_RECIPE, OrderCodes.MSG_UNSUPPORTED_RECIPE,
                        "reason", "ingredient", "index", Integer.toString(index));
                return;
            }
            long needed = (long) occurrence * totalBatches;
            ItemKey pick = null;
            int bestHave = 0;
            ItemKey bestKey = ingredient.anyOfItems().get(0);
            for (ItemKey alternative : ingredient.anyOfItems()) {
                int have = remaining.getOrDefault(alternative.canonical(), 0);
                if (have > bestHave) {
                    bestHave = have;
                    bestKey = alternative;
                }
                if (have >= needed) {
                    pick = alternative;
                    break;
                }
            }
            if (pick == null) {
                failRun(run, OrderCodes.CODE_INSUFFICIENT_MATERIALS,
                        OrderCodes.MSG_INSUFFICIENT_MATERIALS, "item", bestKey.canonical(),
                        "need", Long.toString(needed), "have", Integer.toString(bestHave));
                return;
            }
            remaining.merge(pick.canonical(), -(int) needed, Integer::sum);
            chosen.put(index, pick);
        }
        run.placements.clear();
        run.perBatch.clear();
        run.totalRequired.clear();
        for (int cell = 0; cell < 9; cell++) {
            Integer index = slotToInput.get(cell);
            if (index == null || index < 0) continue;
            ItemKey item = chosen.get(index);
            if (item == null) {
                failRun(run, OrderCodes.CODE_LAYOUT_UNAVAILABLE, OrderCodes.MSG_LAYOUT_UNAVAILABLE,
                        "reason", "choice");
                return;
            }
            int gridSlot = OrderCodes.GRID_SLOT_FIRST + cell;
            run.placements.add(new CraftRun.Placement(cell, gridSlot, index, item));
            run.perBatch.merge(item, 1, Integer::sum);
        }
        for (Map.Entry<ItemKey, Integer> entry : run.perBatch.entrySet()) {
            run.totalRequired.put(entry.getKey(), Math.multiplyExact(entry.getValue(), totalBatches));
        }
        run.note("materials", Integer.toString(run.totalRequired.values().stream()
                .mapToInt(Integer::intValue).sum()));
        run.note("output", run.outputItem.canonical());
        run.note("output.per.craft", Integer.toString(run.outputPerCraft));

        // Station / target / standing resolution (fresh; revalidated before every move/open).
        Station station = resolveStation(rt, run);
        if (station == null) {
            failRun(run, OrderCodes.CODE_STATION_UNAVAILABLE, OrderCodes.MSG_STATION_UNAVAILABLE,
                    "reason", "no-crafting-table", "status", firstStatus(rt));
            return;
        }
        if (station.spec() == null || !"crafting.table".equals(station.spec().machineGroup())) {
            failRun(run, OrderCodes.CODE_STATION_UNAVAILABLE, OrderCodes.MSG_STATION_UNAVAILABLE,
                    "station", station.id().value());
            return;
        }
        InteractionTarget target = rt.stations().targetFor(station).orElse(null);
        if (target == null) {
            failRun(run, OrderCodes.CODE_STATION_UNAVAILABLE, OrderCodes.MSG_STATION_UNAVAILABLE,
                    "station", station.id().value(), "status", firstStatus(rt));
            return;
        }
        if (rt.stations().standingSpots(target).isEmpty()) {
            failRun(run, OrderCodes.CODE_STATION_UNREACHABLE, OrderCodes.MSG_STATION_UNREACHABLE,
                    "station", station.id().value(), "status", firstStatus(rt));
            return;
        }
        run.station = station;
        run.benchTarget = target;
        StorageRef initialSource = resolveStorageRef(rt, run);
        run.storageId = initialSource == null ? "" : initialSource.id().value();
        run.detailKey = OrderCodes.DETAIL_FETCH;
        run.phase = CraftRun.Phase.ENSURE;
        reportProgress(c, run, 0, OrderCodes.DETAIL_FETCH);
    }

    private void ensureStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        if (rt.stock().known()) {
            Map<ItemKey, Integer> missing = new LinkedHashMap<>();
            for (Map.Entry<ItemKey, Integer> entry : run.totalRequired.entrySet()) {
                int have = rt.stock().playerStock().getOrDefault(entry.getKey(), 0);
                int deficit = entry.getValue() - have;
                if (deficit > 0) missing.put(entry.getKey(), deficit);
            }
            if (missing.isEmpty()) {
                run.phase = CraftRun.Phase.MOVE_START;
                return;
            }
            run.deficit = missing;
            beginFetch(run, rt);
            return;
        }
        // Unknown stock: do not guess. Probe the real player inventory through the workbench window
        // (BENCH_CHECK) and fetch only what the live snapshot shows is missing.
        run.phase = CraftRun.Phase.MOVE_START;
    }

    private void fetchDeficitStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        if (run.deficit.isEmpty()) {
            run.phase = CraftRun.Phase.MOVE_START;
            return;
        }
        beginFetch(run, rt);
    }

    /**
     * Validates one fetch for {@link CraftRun#deficit}: resolves the source container and its
     * clickable target, then walks the player to a standing spot of that container (W3's fetch
     * handler opens the container at the player's current position). Only when standing next to
     * the source is the {@code automation.fetch} instruction issued (FETCH_SEND).
     */
    private void beginFetch(CraftRun run, OrderQueueRuntime rt) {
        if (run.deficit.isEmpty()) {
            run.phase = CraftRun.Phase.MOVE_START;
            return;
        }
        if (run.fetchRounds >= OrderCodes.MAX_FETCH_ROUNDS) {
            failRun(run, OrderCodes.CODE_INSUFFICIENT_MATERIALS,
                    OrderCodes.MSG_INSUFFICIENT_MATERIALS, "reason", "fetch-rounds",
                    "batch", Integer.toString(run.batchesDone + 1));
            return;
        }
        StorageRef ref = resolveStorageRef(rt, run);
        if (ref == null) {
            failRun(run, OrderCodes.CODE_SOURCE_UNAVAILABLE, OrderCodes.MSG_SOURCE_UNAVAILABLE,
                    "reason", "no-storage", "status", firstStatus(rt));
            return;
        }
        run.fetchRef = ref;
        run.storageId = ref.id().value();
        run.phase = CraftRun.Phase.FETCH_MOVE_START;
        run.detailKey = OrderCodes.DETAIL_FETCH;
    }

    /** Walks to a standing spot of the source container. */
    private void fetchMoveStartStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        StorageRef ref = run.fetchRef;
        if (ref == null) {
            failRun(run, OrderCodes.CODE_SOURCE_UNAVAILABLE, OrderCodes.MSG_SOURCE_UNAVAILABLE,
                    "reason", "no-ref");
            return;
        }
        InteractionTarget target = rt.stations().targetFor(ref).orElse(null);
        if (target == null) {
            failRun(run, OrderCodes.CODE_SOURCE_UNAVAILABLE, OrderCodes.MSG_SOURCE_UNAVAILABLE,
                    "reason", "unreachable", "status", firstStatus(rt));
            return;
        }
        List<StandingSpot> spots = rt.stations().standingSpots(target);
        if (spots.isEmpty()) {
            failRun(run, OrderCodes.CODE_SOURCE_UNAVAILABLE, OrderCodes.MSG_SOURCE_UNAVAILABLE,
                    "reason", "no-standing", "status", firstStatus(rt));
            return;
        }
        WorldPos feet = rt.stations().playerFeet().orElse(null);
        if (feet == null) {
            failRun(run, OrderCodes.CODE_CONTEXT_LOST, OrderCodes.MSG_CONTEXT_LOST,
                    "reason", "player-feet");
            return;
        }
        run.fetchTarget = target;
        if (atStanding(feet, spots)) {
            run.phase = CraftRun.Phase.FETCH_SEND;
            return;
        }
        NavigationService navigation = rt.navigation();
        if (navigation == null) {
            failRun(run, OrderCodes.CODE_NAV_UNAVAILABLE, OrderCodes.MSG_NAV_UNAVAILABLE,
                    "reason", "no-navigation");
            return;
        }
        WorldSnapshot snapshot = rt.stations().worldSnapshot().orElse(null);
        if (snapshot == null) {
            failRun(run, OrderCodes.CODE_CONTEXT_LOST, OrderCodes.MSG_CONTEXT_LOST,
                    "reason", "world-snapshot");
            return;
        }
        String requestId = "craft-fetch:" + run.taskId.canonical() + ":" + (++run.navStarts);
        NavigationRequest request = new NavigationRequest(requestId, 0L, snapshot, feet, target,
                MovementPolicy.standard());
        Path path;
        try {
            path = navigation.plan(request);
        } catch (RuntimeException unavailable) {
            path = null;
        }
        if (path == null || path.status() != NavigationStatus.PLANNED) {
            failRun(run, OrderCodes.CODE_NAV_FAILED, OrderCodes.MSG_NAV_FAILED,
                    "reason", "fetch-plan",
                    "code", path == null || path.diagnosticCode() == null ? ""
                            : path.diagnosticCode());
            return;
        }
        NavigationHandle handle;
        try {
            handle = navigation.start(request, path);
        } catch (RuntimeException unavailable) {
            handle = null;
        }
        if (handle == null) {
            failRun(run, OrderCodes.CODE_NAV_FAILED, OrderCodes.MSG_NAV_FAILED,
                    "reason", "fetch-start");
            return;
        }
        run.navHandle = handle;
        run.navRequestId = requestId;
        run.phase = CraftRun.Phase.FETCH_MOVE_WAIT;
        run.detailKey = OrderCodes.DETAIL_FETCH;
        reportProgress(c, run, run.batchesDone, OrderCodes.DETAIL_FETCH);
    }

    private void fetchMoveWaitStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        NavigationHandle handle = run.navHandle;
        if (handle == null) {
            run.phase = CraftRun.Phase.FETCH_MOVE_START;
            return;
        }
        NavigationStatus status;
        try {
            handle.tick();
            status = handle.status();
        } catch (RuntimeException unavailable) {
            run.navHandle = null;
            failRun(run, OrderCodes.CODE_NAV_FAILED, OrderCodes.MSG_NAV_FAILED, "reason", "tick");
            return;
        }
        if (status == NavigationStatus.MOVING || status == NavigationStatus.PLANNED) return;
        run.navHandle = null;
        if (status == NavigationStatus.YIELDED || status == NavigationStatus.CANCELLED) {
            run.phase = CraftRun.Phase.FETCH_MOVE_START;
            run.note("nav", status.name());
            return;
        }
        if (status != NavigationStatus.AT_STANDING) {
            String code = handle.currentPath() != null && handle.currentPath().diagnosticCode() != null
                    ? handle.currentPath().diagnosticCode() : "";
            failRun(run, OrderCodes.CODE_NAV_FAILED, OrderCodes.MSG_NAV_FAILED,
                    "reason", "fetch-" + status.name(), "code", code);
            return;
        }
        InteractionTarget target = run.fetchRef == null ? null
                : rt.stations().targetFor(run.fetchRef).orElse(null);
        List<StandingSpot> spots = target == null ? List.of() : rt.stations().standingSpots(target);
        WorldPos feet = rt.stations().playerFeet().orElse(null);
        if (target == null || spots.isEmpty() || feet == null || !atStanding(feet, spots)) {
            failRun(run, OrderCodes.CODE_SOURCE_UNAVAILABLE, OrderCodes.MSG_SOURCE_UNAVAILABLE,
                    "reason", "arrival-mismatch", "status", firstStatus(rt));
            return;
        }
        run.fetchTarget = target;
        run.phase = CraftRun.Phase.FETCH_SEND;
    }

    /** Issues the {@code automation.fetch} instruction once the player stands by the source. */
    private void fetchSendStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        if (run.deficit.isEmpty()) {
            run.phase = CraftRun.Phase.MOVE_START;
            return;
        }
        String source = run.fetchRef == null ? "" : run.fetchRef.id().value();
        if (source.isEmpty()) {
            failRun(run, OrderCodes.CODE_SOURCE_UNAVAILABLE, OrderCodes.MSG_SOURCE_UNAVAILABLE,
                    "reason", "no-storage");
            return;
        }
        List<ResourceAmount> items = new ArrayList<>();
        for (Map.Entry<ItemKey, Integer> entry : run.deficit.entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0) {
                items.add(ResourceAmount.items(entry.getKey(), entry.getValue()));
            }
        }
        if (items.isEmpty()) {
            run.phase = CraftRun.Phase.MOVE_START;
            return;
        }
        FlowRequest request;
        Map<String, String> args;
        try {
            request = new FlowRequest(
                    "craft:" + run.taskId.canonical() + ":" + (run.fetchRounds + 1),
                    FlowKind.FETCH, items, List.of(), List.of(new StorageId(source)), null, List.of(),
                    List.of(), FlowConstraints.defaults(FlowKind.FETCH));
            args = FlowArgs.encode(request);
        } catch (RuntimeException invalid) {
            failRun(run, OrderCodes.CODE_INVALID_ORDER, OrderCodes.MSG_INVALID,
                    "reason", "fetch-args");
            return;
        }
        Instruction instruction = new Instruction(c.newInstructionId(), c.taskId(),
                FlowKind.FETCH.instructionKind(), args,
                InstructionPolicy.world(OrderCodes.FETCH_TIMEOUT_TICKS, true));
        if (!c.requestInstruction(instruction)) {
            run.fetchRequestAttempts++;
            if (run.fetchRequestAttempts > 100) {
                failRun(run, OrderCodes.CODE_CONTEXT_LOST, OrderCodes.MSG_CONTEXT_LOST,
                        "reason", "fetch-admission");
            }
            return; // stay in FETCH_SEND; retried on a later tick
        }
        run.fetchRequestAttempts = 0;
        run.fetchRounds++;
        run.deficit.clear();
        run.fetchInstructionId = instruction.id().canonical();
        run.phase = CraftRun.Phase.FETCH_WAIT;
        run.detailKey = OrderCodes.DETAIL_FETCH;
        run.note("fetch.source", source);
        reportProgress(c, run, run.batchesDone, OrderCodes.DETAIL_FETCH);
    }

    private TaskFailure fetchFailure(InstructionResult result) {
        String code = result.code() == null ? "" : result.code();
        String base = "RTS-RES-002".equals(code) ? OrderCodes.CODE_INSUFFICIENT_MATERIALS
                : OrderCodes.CODE_FETCH_FAILED;
        String key = "RTS-RES-002".equals(code) ? OrderCodes.MSG_INSUFFICIENT_MATERIALS
                : OrderCodes.MSG_FETCH_FAILED;
        return OrderCodesAccess.fail(base, key, "flow", result.status().name(), "code", code,
                "reason", result.messageKey());
    }

    // ------------------------------------------------------------------
    // Movement to the workbench.

    private void moveStartStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        Station station = resolveStation(rt, run);
        if (station == null) {
            failRun(run, OrderCodes.CODE_STATION_UNAVAILABLE, OrderCodes.MSG_STATION_UNAVAILABLE,
                    "reason", "gone", "status", firstStatus(rt));
            return;
        }
        InteractionTarget target = rt.stations().targetFor(station).orElse(null);
        if (target == null) {
            failRun(run, OrderCodes.CODE_STATION_UNAVAILABLE, OrderCodes.MSG_STATION_UNAVAILABLE,
                    "station", station.id().value(), "status", firstStatus(rt));
            return;
        }
        List<StandingSpot> spots = rt.stations().standingSpots(target);
        if (spots.isEmpty()) {
            failRun(run, OrderCodes.CODE_STATION_UNREACHABLE, OrderCodes.MSG_STATION_UNREACHABLE,
                    "station", station.id().value(), "status", firstStatus(rt));
            return;
        }
        WorldPos feet = rt.stations().playerFeet().orElse(null);
        if (feet == null) {
            failRun(run, OrderCodes.CODE_CONTEXT_LOST, OrderCodes.MSG_CONTEXT_LOST,
                    "reason", "player-feet");
            return;
        }
        run.station = station;
        run.benchTarget = target;
        if (atStanding(feet, spots)) {
            run.phase = CraftRun.Phase.BENCH_OPEN;
            return;
        }
        NavigationService navigation = rt.navigation();
        if (navigation == null) {
            failRun(run, OrderCodes.CODE_NAV_UNAVAILABLE, OrderCodes.MSG_NAV_UNAVAILABLE,
                    "reason", "no-navigation");
            return;
        }
        WorldSnapshot snapshot = rt.stations().worldSnapshot().orElse(null);
        if (snapshot == null) {
            failRun(run, OrderCodes.CODE_CONTEXT_LOST, OrderCodes.MSG_CONTEXT_LOST,
                    "reason", "world-snapshot");
            return;
        }
        String requestId = "craft-order:" + run.taskId.canonical() + ":" + run.batchesDone + ":"
                + (++run.navStarts);
        NavigationRequest request = new NavigationRequest(requestId, 0L, snapshot, feet, target,
                MovementPolicy.standard());
        Path path;
        try {
            path = navigation.plan(request);
        } catch (RuntimeException unavailable) {
            path = null;
        }
        if (path == null || path.status() != NavigationStatus.PLANNED) {
            failRun(run, OrderCodes.CODE_NAV_FAILED, OrderCodes.MSG_NAV_FAILED, "reason", "plan",
                    "code", path == null || path.diagnosticCode() == null ? ""
                            : path.diagnosticCode());
            return;
        }
        NavigationHandle handle;
        try {
            handle = navigation.start(request, path);
        } catch (RuntimeException unavailable) {
            handle = null;
        }
        if (handle == null) {
            failRun(run, OrderCodes.CODE_NAV_FAILED, OrderCodes.MSG_NAV_FAILED, "reason", "start");
            return;
        }
        run.navHandle = handle;
        run.navRequestId = requestId;
        run.phase = CraftRun.Phase.MOVE_WAIT;
        run.detailKey = OrderCodes.DETAIL_MOVE;
        reportProgress(c, run, run.batchesDone, OrderCodes.DETAIL_MOVE);
    }

    private void moveWaitStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        NavigationHandle handle = run.navHandle;
        if (handle == null) {
            run.phase = CraftRun.Phase.MOVE_START;
            return;
        }
        NavigationStatus status;
        try {
            handle.tick();
            status = handle.status();
        } catch (RuntimeException unavailable) {
            run.navHandle = null;
            failRun(run, OrderCodes.CODE_NAV_FAILED, OrderCodes.MSG_NAV_FAILED,
                    "reason", "tick");
            return;
        }
        if (status == NavigationStatus.MOVING || status == NavigationStatus.PLANNED) return;
        run.navHandle = null;
        if (status == NavigationStatus.YIELDED || status == NavigationStatus.CANCELLED) {
            // Control yield/pause: do not fail; re-plan when automation is allowed again.
            run.phase = CraftRun.Phase.MOVE_START;
            run.note("nav", status.name());
            return;
        }
        if (status != NavigationStatus.AT_STANDING) {
            String code = handle.currentPath() != null && handle.currentPath().diagnosticCode() != null
                    ? handle.currentPath().diagnosticCode() : "";
            failRun(run, OrderCodes.CODE_NAV_FAILED, OrderCodes.MSG_NAV_FAILED,
                    "reason", status.name(), "code", code);
            return;
        }
        // Arrival re-check: station, target, standing spot and actual player feet must still agree.
        Station station = resolveStation(rt, run);
        InteractionTarget target = station == null ? null : rt.stations().targetFor(station).orElse(null);
        List<StandingSpot> spots = target == null ? List.of() : rt.stations().standingSpots(target);
        WorldPos feet = rt.stations().playerFeet().orElse(null);
        if (station == null || target == null || spots.isEmpty() || feet == null
                || !atStanding(feet, spots)) {
            failRun(run, OrderCodes.CODE_STATION_UNREACHABLE, OrderCodes.MSG_STATION_UNREACHABLE,
                    "reason", "arrival-mismatch", "status", firstStatus(rt));
            return;
        }
        run.station = station;
        run.benchTarget = target;
        run.phase = CraftRun.Phase.BENCH_OPEN;
    }

    // ------------------------------------------------------------------
    // Workbench window open / validation.

    private void benchOpenStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        Station station = resolveStation(rt, run);
        InteractionTarget target = station == null ? null : rt.stations().targetFor(station).orElse(null);
        if (station == null || target == null) {
            failRun(run, OrderCodes.CODE_STATION_UNAVAILABLE, OrderCodes.MSG_STATION_UNAVAILABLE,
                    "reason", "revalidate", "status", firstStatus(rt));
            return;
        }
        if (rt.stations().standingSpots(target).isEmpty()) {
            failRun(run, OrderCodes.CODE_STATION_UNREACHABLE, OrderCodes.MSG_STATION_UNREACHABLE,
                    "reason", "revalidate");
            return;
        }
        run.station = station;
        run.benchTarget = target;
        long seq = ++run.openSeq;
        CraftWorkbenchPort.OpenResult result;
        try {
            result = rt.workbench().open(target, seq);
        } catch (RuntimeException unavailable) {
            failRun(run, OrderCodes.CODE_WINDOW_OPEN_FAILED, OrderCodes.MSG_WINDOW_OPEN_FAILED,
                    "reason", "open-exception");
            return;
        }
        run.note("open.seq", Long.toString(seq));
        switch (result.state()) {
            case OPENING, CONFIRMED -> {
                run.windowActive = true;
                run.phase = CraftRun.Phase.BENCH_OPEN_WAIT;
                run.note("window.state", result.state().name());
                run.detailKey = OrderCodes.DETAIL_OPEN;
                reportProgress(c, run, run.batchesDone, OrderCodes.DETAIL_OPEN);
            }
            default -> {
                run.windowActive = false;
                run.note("window.state", result.state().name());
                failRun(run, OrderCodes.CODE_WINDOW_OPEN_FAILED, OrderCodes.MSG_WINDOW_OPEN_FAILED,
                        "state", result.state().name(), "code", result.code());
            }
        }
    }

    private void benchOpenWaitStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        CraftWorkbenchPort.State state = rt.workbench().poll(c.tick());
        run.note("window.state", state.name());
        if (state == CraftWorkbenchPort.State.OPENING) return;
        if (state == CraftWorkbenchPort.State.CONFIRMED) {
            run.windowActive = true;
            WindowIdentity identity = rt.workbench().identity();
            if (identity == null) {
                failRun(run, OrderCodes.CODE_CONTEXT_LOST, OrderCodes.MSG_CONTEXT_LOST,
                        "reason", "identity");
                return;
            }
            if (!OrderCodes.CRAFTING_TABLE_TYPE.equals(identity.containerType())
                    || identity.slotCount() != OrderCodes.CRAFTING_TABLE_SLOTS) {
                failParked(run, OrderCodes.CODE_WINDOW_LAYOUT, OrderCodes.MSG_WINDOW_LAYOUT,
                        "type", identity.containerType(),
                        "slots", Integer.toString(identity.slotCount()));
                return;
            }
            run.phase = CraftRun.Phase.BENCH_CHECK;
            return;
        }
        run.windowActive = false;
        if (state == CraftWorkbenchPort.State.YIELDED) {
            failRun(run, OrderCodes.CODE_CONTEXT_LOST, OrderCodes.MSG_CONTEXT_LOST,
                    "reason", "window-yielded");
            return;
        }
        failRun(run, OrderCodes.CODE_WINDOW_OPEN_FAILED, OrderCodes.MSG_WINDOW_OPEN_FAILED,
                "state", state.name());
    }

    private void benchCheckStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        CraftWorkbenchPort.State state = rt.workbench().state();
        if (state == CraftWorkbenchPort.State.OPENING) {
            run.phase = CraftRun.Phase.BENCH_OPEN_WAIT;
            return;
        }
        if (state != CraftWorkbenchPort.State.CONFIRMED) {
            handleWindowGone(run, state);
            return;
        }
        WindowSnapshot snapshot = rt.workbench().read();
        if (snapshot == null || snapshot.slots().size() != OrderCodes.CRAFTING_TABLE_SLOTS) {
            if (++run.verifyRetries > 5) {
                failParked(run, OrderCodes.CODE_READBACK_MISMATCH,
                        OrderCodes.MSG_READBACK_MISMATCH, "phase", "bench-check");
            }
            return;
        }
        run.verifyRetries = 0;
        WindowSlot result = OrderQueueRuntime.slotAt(snapshot, OrderCodes.RESULT_SLOT);
        boolean gridEmpty = true;
        for (WindowSlot slot : snapshot.slots()) {
            if (slot.index() >= OrderCodes.GRID_SLOT_FIRST
                    && slot.index() <= OrderCodes.GRID_SLOT_LAST && slot.count() > 0) {
                gridEmpty = false;
            }
        }
        boolean resultEmpty = result == null || result.count() == 0;
        CursorView cursor = snapshot.cursor();
        if (!gridEmpty || !resultEmpty || cursor.count() > 0) {
            // Never click on a scene that is not empty and never close a grid containing items
            // (1.7.10 drops crafting-grid stacks on close). Preserve the scene for the user.
            failParked(run, OrderCodes.CODE_SCENE_NOT_EMPTY, OrderCodes.MSG_SCENE_NOT_EMPTY,
                    "grid.empty", Boolean.toString(gridEmpty),
                    "result.empty", Boolean.toString(resultEmpty),
                    "cursor.count", Integer.toString(cursor.count()),
                    "batch", Integer.toString(run.batchesDone + 1));
            return;
        }
        Map<String, Integer> inventory = inventoryCounts(snapshot);
        int remainingBatches = run.totalBatches() - run.batchesDone;
        Map<ItemKey, Integer> missing = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> entry : run.perBatch.entrySet()) {
            int needed = entry.getValue() * remainingBatches;
            int have = inventory.getOrDefault(entry.getKey().canonical(), 0);
            if (have < needed) missing.put(entry.getKey(), needed - have);
        }
        if (!missing.isEmpty()) {
            if (run.fetchRounds >= OrderCodes.MAX_FETCH_ROUNDS) {
                failRun(run, OrderCodes.CODE_INSUFFICIENT_MATERIALS,
                        OrderCodes.MSG_INSUFFICIENT_MATERIALS, "reason", "inventory-short",
                        "batch", Integer.toString(run.batchesDone + 1),
                        "missing", summarize(missing));
                return;
            }
            run.deficit = missing;
            run.recheckAfterBatch = false;
            run.closeAttempts = 0;
            run.phase = CraftRun.Phase.CLOSE_FOR_FETCH;
            return;
        }
        run.gridTouched.clear();
        run.cursorTouched = false;
        run.phase = CraftRun.Phase.PLACE_STEP;
        run.detailKey = OrderCodes.DETAIL_PLACE;
        reportProgress(c, run, run.batchesDone, OrderCodes.DETAIL_PLACE);
    }

    private void closeForFetchStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        CloseReceipt receipt;
        try {
            receipt = rt.workbench().close(CloseReason.NORMAL);
        } catch (RuntimeException unavailable) {
            failParked(run, OrderCodes.CODE_CLOSE_FAILED, OrderCodes.MSG_CLOSE_FAILED,
                    "reason", "exception", "phase", "close-for-fetch");
            return;
        }
        if (receipt == null) {
            failParked(run, OrderCodes.CODE_CLOSE_FAILED, OrderCodes.MSG_CLOSE_FAILED,
                    "reason", "null", "phase", "close-for-fetch");
            return;
        }
        run.lastClickStatus = receipt.status().name();
        if (receipt.status() == CloseStatus.CLOSED
                || receipt.status() == CloseStatus.ALREADY_CLOSED) {
            rt.markWindowClosed(run);
            run.phase = CraftRun.Phase.FETCH_DEFICIT;
            return;
        }
        run.closeAttempts++;
        if (receipt.status() == CloseStatus.CURSOR_PENDING && run.closeAttempts <= 3) return;
        run.windowActive = false;
        failRun(run, OrderCodes.CODE_CLOSE_FAILED, OrderCodes.MSG_CLOSE_FAILED,
                "status", receipt.status().name(), "phase", "close-for-fetch");
    }

    // ------------------------------------------------------------------
    // Placement / crafting.

    private void placeStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        CraftWorkbenchPort.State state = rt.workbench().state();
        if (state != CraftWorkbenchPort.State.CONFIRMED) {
            handleWindowGone(run, state);
            return;
        }
        WindowSnapshot snapshot = rt.workbench().read();
        WindowIdentity identity = rt.workbench().identity();
        if (snapshot == null || identity == null
                || snapshot.slots().size() != OrderCodes.CRAFTING_TABLE_SLOTS) {
            if (++run.verifyRetries > 5) {
                failParked(run, OrderCodes.CODE_READBACK_MISMATCH,
                        OrderCodes.MSG_READBACK_MISMATCH, "phase", "place");
            }
            return;
        }
        run.verifyRetries = 0;

        List<CraftRun.Placement> unfilled = new ArrayList<>();
        for (CraftRun.Placement placement : run.placements) {
            WindowSlot slot = OrderQueueRuntime.slotAt(snapshot, placement.gridSlot());
            if (slot == null) {
                failParked(run, OrderCodes.CODE_READBACK_MISMATCH,
                        OrderCodes.MSG_READBACK_MISMATCH, "reason", "grid-slot-missing",
                        "slot", Integer.toString(placement.gridSlot()));
                return;
            }
            if (slot.count() == 0) {
                unfilled.add(placement);
            } else if (!placement.token().canonical().equals(slot.itemToken())
                    || slot.count() != 1) {
                failParked(run, OrderCodes.CODE_READBACK_MISMATCH,
                        OrderCodes.MSG_READBACK_MISMATCH, "reason", "unexpected-grid",
                        "slot", Integer.toString(placement.gridSlot()),
                        "count", Integer.toString(slot.count()));
                return;
            }
        }
        CursorView cursor = snapshot.cursor();
        if (unfilled.isEmpty() && cursor.count() == 0) {
            WindowSlot result = OrderQueueRuntime.slotAt(snapshot, OrderCodes.RESULT_SLOT);
            if (result == null || result.count() != run.outputPerCraft
                    || !run.outputItem.canonical().equals(result.itemToken())) {
                failRun(run, OrderCodes.CODE_READBACK_MISMATCH, OrderCodes.MSG_READBACK_MISMATCH,
                        "reason", "result-slot",
                        "expected", run.outputItem.canonical() + "x" + run.outputPerCraft,
                        "actual", result == null ? "none"
                                : result.itemToken() + "x" + result.count());
                return;
            }
            run.phase = CraftRun.Phase.CRAFT_PREP;
            return;
        }
        if (cursor.count() == 0) {
            CraftRun.Placement cell = unfilled.get(0);
            int inventorySlot = -1;
            int inventoryCount = 0;
            for (WindowSlot slot : snapshot.slots()) {
                if (slot.index() < OrderCodes.PLAYER_SLOT_FIRST
                        || slot.index() > OrderCodes.PLAYER_SLOT_LAST) continue;
                if (slot.count() > 0 && cell.token().canonical().equals(slot.itemToken())) {
                    inventorySlot = slot.index();
                    inventoryCount = slot.count();
                    break;
                }
            }
            if (inventorySlot < 0) {
                failRun(run, OrderCodes.CODE_INSUFFICIENT_MATERIALS,
                        OrderCodes.MSG_INSUFFICIENT_MATERIALS, "reason", "inventory-missing",
                        "item", cell.token().canonical(),
                        "batch", Integer.toString(run.batchesDone + 1));
                return;
            }
            String opId = nextOpId(run);
            ClickOp op = new ClickOp(opId, identity, inventorySlot, ClickKind.PICKUP, 0,
                    cell.token().canonical(), inventoryCount);
            if (!sendForwardClick(rt, run, op, CraftRun.OpType.PICKUP, inventorySlot,
                    cell.token().canonical(), inventoryCount, 0)) {
                failClickNotAccepted(run, "pickup", inventorySlot);
                return;
            }
            run.cursorTouched = true;
            run.phase = CraftRun.Phase.CLICK_WAIT;
            run.lastProgressTick = c.tick();
            return;
        }
        String cursorToken = cursor.itemToken() == null ? "" : cursor.itemToken();
        CraftRun.Placement target = null;
        for (CraftRun.Placement placement : unfilled) {
            if (placement.token().canonical().equals(cursorToken)) {
                target = placement;
                break;
            }
        }
        if (target != null) {
            String opId = nextOpId(run);
            // Grid cell is empty: expected slot count 0 / empty token; right-click places ONE item.
            ClickOp op = new ClickOp(opId, identity, target.gridSlot(), ClickKind.PLACE, 1, "", 0);
            if (!sendForwardClick(rt, run, op, CraftRun.OpType.PLACE, target.gridSlot(), cursorToken,
                    cursor.count() - 1, 1)) {
                failClickNotAccepted(run, "place", target.gridSlot());
                return;
            }
            // Optimistic ownership marker for pause/quiesce: if a pause lands before the readback
            // verification, unwinding may only touch grid slots this order placed into.
            run.gridTouched.add(target.gridSlot());
            run.phase = CraftRun.Phase.CLICK_WAIT;
            return;
        }
        // Cursor holds more items than any remaining grid cell needs: return the remainder.
        int targetSlot = -1;
        int before = 0;
        int after = 0;
        int remaining = 0;
        for (WindowSlot slot : snapshot.slots()) {
            if (slot.index() >= OrderCodes.PLAYER_SLOT_FIRST
                    && slot.index() <= OrderCodes.PLAYER_SLOT_LAST && slot.count() == 0) {
                targetSlot = slot.index();
                before = 0;
                after = cursor.count();
                remaining = 0;
                break;
            }
        }
        if (targetSlot < 0) {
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
                failRun(run, OrderCodes.CODE_INVENTORY_FULL, OrderCodes.MSG_INVENTORY_FULL,
                        "reason", "cursor-remainder",
                        "cursor.count", Integer.toString(cursor.count()));
                return;
            }
            targetSlot = bestSlot;
            before = bestCount;
            int moved = Math.min(cursor.count(), bestRoom);
            after = bestCount + moved;
            remaining = cursor.count() - moved;
        }
        String opId = nextOpId(run);
        ClickOp op = new ClickOp(opId, identity, targetSlot, ClickKind.PLACE, 0,
                before > 0 ? cursorToken : "", before);
        if (!sendForwardClick(rt, run, op, CraftRun.OpType.RETURN, targetSlot, cursorToken,
                remaining, after)) {
            failClickNotAccepted(run, "return", targetSlot);
            return;
        }
        run.phase = CraftRun.Phase.CLICK_WAIT;
    }

    private void clickWaitStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        CraftRun.PendingOp op = run.pending;
        if (op == null) {
            run.phase = CraftRun.Phase.PLACE_STEP;
            return;
        }
        CraftWorkbenchPort.State state = rt.workbench().poll(c.tick());
        ClickReceipt receipt = rt.workbench().finalReceipt(op.opId());
        if (receipt == null) {
            if (state == CraftWorkbenchPort.State.FAILED
                    || state == CraftWorkbenchPort.State.YIELDED
                    || state == CraftWorkbenchPort.State.LOST
                    || state == CraftWorkbenchPort.State.CLOSED
                    || state == CraftWorkbenchPort.State.NONE) {
                // Window vanished while a click was unconfirmed: never replay; outcome is unknown.
                run.pending = null;
                run.windowActive = false;
                run.note("window.lost", state.name());
                failParked(run, OrderCodes.CODE_CONTEXT_LOST, OrderCodes.MSG_CONTEXT_LOST,
                        "phase", "click", "state", state.name(), "slot", Integer.toString(op.slot()));
            }
            return;
        }
        run.lastClickStatus = receipt.status().name();
        run.pending = null;
        if (receipt.status() == ClickStatus.ACCEPTED) {
            run.clicksAccepted = run.clicksSent;
            run.verifyOp = op;
            run.verifyRetries = 0;
            run.phase = CraftRun.Phase.CLICK_VERIFY;
            return;
        }
        failClickNotAccepted(run, receipt.status().name(), op.slot());
    }

    private void clickVerifyStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        CraftRun.PendingOp op = run.verifyOp;
        if (op == null) {
            run.phase = CraftRun.Phase.PLACE_STEP;
            return;
        }
        WindowSnapshot snapshot = rt.workbench().read();
        if (snapshot == null || snapshot.slots().size() != OrderCodes.CRAFTING_TABLE_SLOTS) {
            if (++run.verifyRetries > 5) {
                failParked(run, OrderCodes.CODE_READBACK_MISMATCH,
                        OrderCodes.MSG_READBACK_MISMATCH, "phase", op.type().name());
            }
            return;
        }
        if (!verifyForward(run, snapshot, op)) {
            if (++run.verifyRetries < 3) return;
            failParked(run, OrderCodes.CODE_READBACK_MISMATCH, OrderCodes.MSG_READBACK_MISMATCH,
                    "phase", op.type().name(), "slot", Integer.toString(op.slot()),
                    "status", run.lastClickStatus);
            return;
        }
        run.verifyOp = null;
        run.verifyRetries = 0;
        switch (op.type()) {
            case PICKUP -> {
                run.cursorTouched = true;
                run.phase = CraftRun.Phase.PLACE_STEP;
            }
            case PLACE -> {
                WindowSlot slot = OrderQueueRuntime.slotAt(snapshot, op.slot());
                if (slot != null && slot.count() > 0) run.gridTouched.add(op.slot());
                if (snapshot.cursor().count() == 0) run.cursorTouched = false;
                run.phase = CraftRun.Phase.PLACE_STEP;
            }
            case RETURN -> {
                run.cursorTouched = snapshot.cursor().count() > 0;
                run.phase = CraftRun.Phase.PLACE_STEP;
            }
            case CRAFT -> {
                // The craft is only counted after a confirmed receipt AND a matching readback.
                run.batchesDone++;
                run.outputsProduced += run.outputPerCraft;
                run.gridTouched.clear();
                run.cursorTouched = false;
                run.note("batches.done", Integer.toString(run.batchesDone));
                run.note("outputs.produced", Integer.toString(run.outputsProduced));
                run.detailKey = OrderCodes.DETAIL_CRAFT;
                reportProgress(c, run, run.batchesDone, OrderCodes.DETAIL_CRAFT);
                run.phase = CraftRun.Phase.BATCH_ADVANCE;
            }
            default -> run.phase = CraftRun.Phase.PLACE_STEP;
        }
    }

    private void craftPrepStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        WindowSnapshot snapshot = rt.workbench().read();
        WindowIdentity identity = rt.workbench().identity();
        if (snapshot == null || identity == null
                || snapshot.slots().size() != OrderCodes.CRAFTING_TABLE_SLOTS) {
            if (++run.verifyRetries > 5) {
                failRun(run, OrderCodes.CODE_READBACK_MISMATCH, OrderCodes.MSG_READBACK_MISMATCH,
                        "phase", "craft-prep");
            }
            return;
        }
        run.verifyRetries = 0;
        for (CraftRun.Placement placement : run.placements) {
            WindowSlot slot = OrderQueueRuntime.slotAt(snapshot, placement.gridSlot());
            if (slot == null || slot.count() != 1
                    || !placement.token().canonical().equals(slot.itemToken())) {
                failRun(run, OrderCodes.CODE_READBACK_MISMATCH, OrderCodes.MSG_READBACK_MISMATCH,
                        "phase", "craft-prep", "reason", "grid-changed");
                return;
            }
            run.gridTouched.add(placement.gridSlot());
        }
        WindowSlot result = OrderQueueRuntime.slotAt(snapshot, OrderCodes.RESULT_SLOT);
        if (result == null || result.count() != run.outputPerCraft
                || !run.outputItem.canonical().equals(result.itemToken())) {
            failRun(run, OrderCodes.CODE_READBACK_MISMATCH, OrderCodes.MSG_READBACK_MISMATCH,
                    "phase", "craft-prep", "reason", "result-slot",
                    "expected", run.outputItem.canonical() + "x" + run.outputPerCraft,
                    "actual", result == null ? "none"
                            : result.itemToken() + "x" + result.count());
            return;
        }
        if (snapshot.cursor().count() != 0) {
            failRun(run, OrderCodes.CODE_READBACK_MISMATCH, OrderCodes.MSG_READBACK_MISMATCH,
                    "phase", "craft-prep", "reason", "cursor-not-empty");
            return;
        }
        int free = freeCapacity(snapshot, run.outputItem.canonical(), 64);
        if (free < run.outputPerCraft) {
            // Full inventory: fail BEFORE clicking the output so nothing is stuck in the result slot;
            // handleFailure unwinds the grid back into the inventory and closes the window.
            failRun(run, OrderCodes.CODE_INVENTORY_FULL, OrderCodes.MSG_INVENTORY_FULL,
                    "need", Integer.toString(run.outputPerCraft), "free", Integer.toString(free),
                    "batch", Integer.toString(run.batchesDone + 1));
            return;
        }
        run.preCraftOutputCount = OrderQueueRuntime.inventoryCount(snapshot,
                run.outputItem.canonical());
        long seq = ++run.clicksSent;
        String opId = "craft-" + run.taskId.canonical() + "-" + seq;
        ClickOp op = new ClickOp(opId, identity, OrderCodes.RESULT_SLOT, ClickKind.QUICK_MOVE, 0,
                run.outputItem.canonical(), result.count());
        if (!sendForwardClick(rt, run, op, CraftRun.OpType.CRAFT, OrderCodes.RESULT_SLOT,
                run.outputItem.canonical(), 0, 0)) {
            failClickNotAccepted(run, "craft", OrderCodes.RESULT_SLOT);
            return;
        }
        run.phase = CraftRun.Phase.CLICK_WAIT;
    }

    private void batchAdvanceStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        if (run.batchesDone >= run.totalBatches()) {
            run.closeAttempts = 0;
            run.phase = CraftRun.Phase.CLOSE;
            return;
        }
        run.recheckAfterBatch = true;
        run.phase = CraftRun.Phase.BENCH_CHECK;
    }

    private void closeStep(TaskContext c, OrderQueueRuntime rt, CraftRun run) {
        CloseReceipt receipt;
        try {
            receipt = rt.workbench().close(CloseReason.NORMAL);
        } catch (RuntimeException unavailable) {
            failParked(run, OrderCodes.CODE_CLOSE_FAILED, OrderCodes.MSG_CLOSE_FAILED,
                    "reason", "exception");
            return;
        }
        if (receipt == null) {
            failParked(run, OrderCodes.CODE_CLOSE_FAILED, OrderCodes.MSG_CLOSE_FAILED,
                    "reason", "null");
            return;
        }
        run.lastClickStatus = receipt.status().name();
        if (receipt.status() == CloseStatus.CLOSED
                || receipt.status() == CloseStatus.ALREADY_CLOSED) {
            rt.markWindowClosed(run);
            boolean conserved = run.batchesDone == run.totalBatches()
                    && run.outputsProduced == run.totalBatches() * run.outputPerCraft;
            if (!conserved) {
                failRun(run, OrderCodes.CODE_READBACK_MISMATCH, OrderCodes.MSG_READBACK_MISMATCH,
                        "reason", "conservation", "done", Integer.toString(run.batchesDone),
                        "produced", Integer.toString(run.outputsProduced));
                return;
            }
            run.phase = CraftRun.Phase.DONE;
            run.detailKey = OrderCodes.DETAIL_DONE;
            run.note("outcome", "COMPLETED");
            run.note("completed.tick", Long.toString(c.tick()));
            run.note("window.state", "closed");
            run.note("cursor.state", "empty");
            reportProgress(c, run, run.totalBatches(), OrderCodes.DETAIL_DONE);
            try {
                c.complete();
            } catch (RuntimeException ignored) {
                // If the task was cancelled concurrently, leave the terminal record to the scheduler.
            }
            return;
        }
        run.closeAttempts++;
        if (receipt.status() == CloseStatus.CURSOR_PENDING && run.closeAttempts <= 3) return;
        failParked(run, OrderCodes.CODE_CLOSE_FAILED, OrderCodes.MSG_CLOSE_FAILED,
                "status", receipt.status().name(), "batch", Integer.toString(run.batchesDone));
    }

    // ------------------------------------------------------------------
    // Click helpers and readback verification.

    private void failClickNotAccepted(CraftRun run, String status, int slot) {
        failParked(run, OrderCodes.CODE_CLICK_NOT_ACCEPTED, OrderCodes.MSG_CLICK_NOT_ACCEPTED,
                "status", status == null ? "" : status, "slot", Integer.toString(slot),
                "phase", run.phase.name(), "batch", Integer.toString(run.batchesDone + 1));
    }

    private boolean sendForwardClick(OrderQueueRuntime rt, CraftRun run, ClickOp op,
            CraftRun.OpType type, int slot, String token, int expectedCursorAfter,
            int expectedPlayerSlotCount) {
        ClickReceipt receipt;
        try {
            receipt = rt.workbench().click(op);
        } catch (RuntimeException unavailable) {
            run.lastClickStatus = "EXCEPTION";
            run.pending = null;
            return false;
        }
        if (receipt == null) {
            run.lastClickStatus = "NONE";
            run.pending = null;
            return false;
        }
        run.lastClickStatus = receipt.status().name();
        if (receipt.status() == ClickStatus.NOT_SENT || receipt.status() == ClickStatus.REJECTED) {
            run.pending = null;
            return false;
        }
        run.pending = new CraftRun.PendingOp(op.opId(), type, slot, token, expectedCursorAfter,
                expectedPlayerSlotCount, 0, 0);
        return true;
    }

    private String nextOpId(CraftRun run) {
        run.clicksSent++;
        return "craft-" + run.taskId.canonical() + "-" + run.clicksSent;
    }

    static boolean verifyForward(CraftRun run, WindowSnapshot snapshot, CraftRun.PendingOp op) {
        CursorView cursor = snapshot.cursor();
        switch (op.type()) {
            case PICKUP -> {
                WindowSlot slot = OrderQueueRuntime.slotAt(snapshot, op.slot());
                if (slot == null || slot.count() != 0) return false;
                if (cursor.count() != op.expectedCursorAfter()) return false;
                return cursor.count() > 0 && op.token().equals(cursor.itemToken());
            }
            case PLACE -> {
                WindowSlot slot = OrderQueueRuntime.slotAt(snapshot, op.slot());
                if (slot == null || slot.count() != 1 || !op.token().equals(slot.itemToken())) {
                    return false;
                }
                if (op.expectedCursorAfter() <= 0) return cursor.count() == 0;
                return cursor.count() == op.expectedCursorAfter() && op.token().equals(cursor.itemToken());
            }
            case RETURN -> {
                if (cursor.count() != op.expectedCursorAfter()) return false;
                if (cursor.count() > 0 && !op.token().equals(cursor.itemToken())) return false;
                WindowSlot slot = OrderQueueRuntime.slotAt(snapshot, op.slot());
                if (slot == null || slot.count() != op.expectedPlayerSlotCount()) return false;
                return slot.count() == 0 || op.token().equals(slot.itemToken());
            }
            case CRAFT -> {
                int have = OrderQueueRuntime.inventoryCount(snapshot, run.outputItem.canonical());
                if (have != run.preCraftOutputCount + run.outputPerCraft) return false;
                for (WindowSlot slot : snapshot.slots()) {
                    if (slot.index() >= OrderCodes.GRID_SLOT_FIRST
                            && slot.index() <= OrderCodes.GRID_SLOT_LAST && slot.count() > 0) {
                        return false;
                    }
                }
                WindowSlot result = OrderQueueRuntime.slotAt(snapshot, OrderCodes.RESULT_SLOT);
                if (result != null && result.count() > 0) return false;
                return cursor.count() == 0;
            }
            default -> {
                return false;
            }
        }
    }

    private void handleWindowGone(CraftRun run, CraftWorkbenchPort.State state) {
        if (run.pending != null) {
            // An unconfirmed click was in flight: never replay; report unknown/lost.
            run.pending = null;
            run.windowActive = false;
            failParked(run, OrderCodes.CODE_CONTEXT_LOST, OrderCodes.MSG_CONTEXT_LOST,
                    "phase", "window-gone", "state", state.name());
            return;
        }
        if (!run.gridTouched.isEmpty() || run.cursorTouched) {
            // Items may have been returned/dropped when the window vanished: cannot prove safety.
            run.windowActive = false;
            failParked(run, OrderCodes.CODE_CONTEXT_LOST, OrderCodes.MSG_CONTEXT_LOST,
                    "phase", "window-gone", "state", state.name(),
                    "grid.touched", Integer.toString(run.gridTouched.size()));
            return;
        }
        run.windowActive = false;
        failRun(run, OrderCodes.CODE_CONTEXT_LOST, OrderCodes.MSG_CONTEXT_LOST,
                "phase", "window-gone", "state", state.name());
    }

    // ------------------------------------------------------------------
    // Small helpers.

    private void reportProgress(TaskContext c, CraftRun run, int done, String detailKey) {
        if (run.progressTotal >= 0 && (done < 0 || done > run.progressTotal)) return;
        try {
            c.reportProgress(new TaskProgress(done, run.progressTotal, detailKey));
            run.lastProgressTick = c.tick();
            run.detailKey = detailKey;
        } catch (RuntimeException ignored) {
            // Progress is observational; a terminal/cancelled task may reject late reports.
        }
    }

    private Station resolveStation(OrderQueueRuntime rt, CraftRun run) {
        if (run.params == null) return null;
        String stationId = run.params.stationId();
        if (stationId != null && !stationId.isEmpty()) {
            for (Station station : stationsOf(rt)) {
                if (station != null && station.id() != null && stationId.equals(station.id().value())) {
                    return station;
                }
            }
            return null;
        }
        return rt.stations().craftingTable().orElse(null);
    }

    /** Frozen contract exposes stations only through the latest snapshot (plus craftingTable()). */
    private static List<Station> stationsOf(OrderQueueRuntime rt) {
        Step1StationSource.Snapshot snapshot = rt.stations().snapshot().orElse(null);
        return snapshot == null ? List.of() : snapshot.stations();
    }

    /**
     * Resolves the source container to a clickable StorageRef: explicit order storageId first,
     * otherwise the first reachable real container in the W2 catalog (chests preferred, the
     * informational player entry is never a fetch source).
     */
    private StorageRef resolveStorageRef(OrderQueueRuntime rt, CraftRun run) {
        if (run.fetchRef != null) return run.fetchRef;
        Step1StationSource.Snapshot snapshot = rt.stations().snapshot().orElse(null);
        String wanted = "";
        if (run.params != null && run.params.storageId() != null && !run.params.storageId().isEmpty()) {
            wanted = run.params.storageId();
        } else if (run.storageId != null && !run.storageId.isEmpty()) {
            wanted = run.storageId;
        }
        if (!wanted.isEmpty()) {
            StorageRef resolved = storageRefFor(snapshot, wanted);
            if (resolved != null) return resolved;
        }
        if (snapshot == null) return null;
        String chestFallback = "";
        String chestProvider = "";
        String otherFallback = "";
        String otherProvider = "";
        for (Step1StationSource.StorageCatalogEntry entry : snapshot.storageEntries()) {
            if (entry == null || !entry.reachable() || entry.storageId().isEmpty()) continue;
            if (isPlayerEntry(entry)) continue;
            if (!isRealContainer(entry.storageId())) continue;
            boolean chest = entry.kind() != null && entry.kind().contains("chest");
            if (chest && chestFallback.isEmpty()) {
                chestFallback = entry.storageId();
                chestProvider = entry.providerId();
            } else if (!chest && otherFallback.isEmpty()) {
                otherFallback = entry.storageId();
                otherProvider = entry.providerId();
            }
        }
        if (!chestFallback.isEmpty()) {
            run.storageId = chestFallback;
            return new StorageRef(new StorageId(chestFallback), chestProvider);
        }
        if (!otherFallback.isEmpty()) {
            run.storageId = otherFallback;
            return new StorageRef(new StorageId(otherFallback), otherProvider);
        }
        return null;
    }

    private static StorageRef storageRefFor(Step1StationSource.Snapshot snapshot, String storageId) {
        if (snapshot != null) {
            for (Step1StationSource.StorageCatalogEntry entry : snapshot.storageEntries()) {
                if (entry != null && storageId.equals(entry.storageId()) && !isPlayerEntry(entry)
                        && isRealContainer(storageId)) {
                    return new StorageRef(new StorageId(storageId), entry.providerId());
                }
            }
        }
        // Explicit order param not present in the current catalog: allow only decodable block ids.
        try {
            var decoded = com.gtnhrts.rts.automation.storage.vanilla.VanillaStorageIds
                    .decode(new StorageId(storageId));
            if (decoded.isPresent()
                    && decoded.get() instanceof com.gtnhrts.rts.automation.storage.vanilla.VanillaStorageIds.BlockKey key) {
                return new StorageRef(new StorageId(storageId), key.kind().providerId());
            }
        } catch (RuntimeException invalid) {
            // fall through: not a real block container id
        }
        return null;
    }

    private static boolean isPlayerEntry(Step1StationSource.StorageCatalogEntry entry) {
        return "player".equals(entry.kind()) || "player.inventory".equals(entry.providerId());
    }

    private static boolean isRealContainer(String storageId) {
        try {
            return com.gtnhrts.rts.automation.storage.vanilla.VanillaStorageIds
                    .decode(new StorageId(storageId)).isPresent();
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static String firstStatus(OrderQueueRuntime rt) {
        try {
            List<String> codes = rt.stations().statusCodes();
            if (codes != null && !codes.isEmpty()) return codes.get(0);
        } catch (RuntimeException ignored) {
            // status codes are diagnostic only
        }
        return "";
    }

    private static boolean atStanding(WorldPos feet, List<StandingSpot> spots) {
        for (StandingSpot spot : spots) {
            if (spot != null && feet.equals(spot.feet())) return true;
        }
        return false;
    }

    private static Map<String, Integer> inventoryCounts(WindowSnapshot snapshot) {
        LinkedHashMap<String, Integer> counts = new LinkedHashMap<>();
        for (WindowSlot slot : snapshot.slots()) {
            if (slot.index() < OrderCodes.PLAYER_SLOT_FIRST
                    || slot.index() > OrderCodes.PLAYER_SLOT_LAST || slot.count() <= 0) continue;
            String token = slot.itemToken();
            if (token == null || token.isEmpty()) continue;
            counts.merge(token, slot.count(), Integer::sum);
        }
        return counts;
    }

    private static int freeCapacity(WindowSnapshot snapshot, String token, int assumedMaxStack) {
        int free = 0;
        for (WindowSlot slot : snapshot.slots()) {
            if (slot.index() < OrderCodes.PLAYER_SLOT_FIRST
                    || slot.index() > OrderCodes.PLAYER_SLOT_LAST) continue;
            int max = slot.maxStack() > 0 ? slot.maxStack() : assumedMaxStack;
            if (slot.count() == 0) {
                free += max;
            } else if (token.equals(slot.itemToken())) {
                free += Math.max(0, max - slot.count());
            }
        }
        return free;
    }

    private static String summarize(Map<ItemKey, Integer> missing) {
        StringBuilder text = new StringBuilder();
        for (Map.Entry<ItemKey, Integer> entry : missing.entrySet()) {
            if (text.length() > 0) text.append(',');
            if (text.length() > 80) break;
            text.append(entry.getKey().canonical()).append('x').append(entry.getValue());
        }
        return text.length() > 96 ? text.substring(0, 96) : text.toString();
    }

    /** Tiny indirection so the driver can build TaskFailure values with the shared code table. */
    private static final class OrderCodesAccess {
        static TaskFailure fail(String code, String messageKey, String... keyValues) {
            return OrderQueueRuntime.fail(code, messageKey, keyValues);
        }
    }
}
