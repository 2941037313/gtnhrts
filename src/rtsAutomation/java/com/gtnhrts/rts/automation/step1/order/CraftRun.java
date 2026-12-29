package com.gtnhrts.rts.automation.step1.order;

import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.nav.NavigationHandle;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.StorageRef;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * In-memory, world-scoped execution state of one craft order. It is created lazily by the driver
 * and dropped when the world session ends; nothing here is persisted (only the task record and its
 * progress/failure are). All mutation happens on the client main thread.
 */
final class CraftRun {

    enum Phase {
        INIT,
        ENSURE,
        FETCH_MOVE_START,
        FETCH_MOVE_WAIT,
        FETCH_SEND,
        FETCH_WAIT,
        MOVE_START,
        MOVE_WAIT,
        BENCH_OPEN,
        BENCH_OPEN_WAIT,
        BENCH_CHECK,
        CLOSE_FOR_FETCH,
        FETCH_DEFICIT,
        CLOSE,
        PLACE_STEP,
        CLICK_WAIT,
        CLICK_VERIFY,
        CRAFT_PREP,
        CRAFT_SEND,
        CRAFT_WAIT,
        CRAFT_VERIFY,
        BATCH_ADVANCE,
        CLOSE_SEND,
        CLOSE_VERIFY,
        SAFE_CHECKPOINT,
        FAIL_WAIT,
        DONE
    }

    enum OpType {
        PICKUP,
        PLACE,
        RETURN,
        CRAFT,
        UNWIND,
        CURSOR_CLEAR
    }

    enum QuiesceIntent {
        NONE,
        PAUSE,
        CANCEL,
        FAIL,
        SAFE
    }

    /**
     * One click whose final receipt and readback are still being awaited. {@code token} is the
     * canonical item key text (null/empty when the op does not move an item).
     */
    record PendingOp(String opId, OpType type, int slot, String token, int expectedCursorAfter,
            int expectedPlayerSlotCount, int preInvTotal, int movedCount) {
    }

    /** One grid cell to fill for every batch: window grid slot 1..9. */
    record Placement(int cell, int gridSlot, int inputIndex, ItemKey token) {
    }

    final TaskId taskId;
    final CraftOrderParams params;
    final long createdAtTick;
    final int progressTotal;
    final boolean paramsValid;

    Phase phase = Phase.INIT;

    // Deferred user intents (only while a workbench window is open / a scene is parked).
    boolean pauseRequested;
    boolean cancelRequested;
    boolean parked;
    boolean cleanable = true;
    String parkReason = "";
    QuiesceIntent quiesceIntent = QuiesceIntent.NONE;
    TaskFailure quiesceFailure;
    TaskFailure pendingFailure;
    boolean windowActive;

    // Deterministic plan computed at INIT.
    Recipe recipe;
    List<Placement> placements = new ArrayList<>();
    Map<ItemKey, Integer> perBatch = new LinkedHashMap<>();
    Map<ItemKey, Integer> totalRequired = new LinkedHashMap<>();
    ItemKey outputItem;
    int outputPerCraft;

    // Targets (revalidated before every move/open; never cached across refresh).
    Station station;
    InteractionTarget benchTarget;

    // Fetch.
    String storageId = "";
    StorageRef fetchRef;
    InteractionTarget fetchTarget;
    Map<ItemKey, Integer> deficit = new LinkedHashMap<>();
    int fetchRounds;
    int fetchRequestAttempts;
    String fetchInstructionId = "";

    // Navigation.
    NavigationHandle navHandle;
    String navRequestId = "";
    int navStarts;

    // Window / clicks.
    PendingOp pending;
    PendingOp verifyOp;
    int verifyRetries;
    final Set<Integer> gridTouched = new LinkedHashSet<>();
    boolean cursorTouched;
    int openSeq;
    int batchesDone;
    int outputsProduced;
    boolean recheckAfterBatch;
    boolean resumed;
    int clicksSent;
    int clicksAccepted;
    int preCraftOutputCount;
    int closeAttempts;
    String lastClickStatus = "";

    // Evidence and detail.
    String detailKey = OrderCodes.DETAIL_INIT;
    final Map<String, String> evidence = new LinkedHashMap<>();
    long lastProgressTick = -1L;

    CraftRun(TaskId taskId, CraftOrderParams params, long createdAtTick) {
        this.taskId = taskId;
        this.params = params;
        this.createdAtTick = createdAtTick;
        this.paramsValid = params != null;
        this.progressTotal = params == null ? -1 : params.quantity();
        this.openSeq = 0;
    }

    int totalBatches() {
        return params == null ? 0 : params.quantity();
    }

    boolean windowOpen() {
        return windowActive;
    }

    void cancelNav() {
        NavigationHandle handle = navHandle;
        navHandle = null;
        if (handle != null) {
            try {
                handle.cancel();
            } catch (RuntimeException ignored) {
                // Cancelling a navigation handle is local and best-effort; no world action is sent.
            }
        }
    }

    void note(String key, String value) {
        if (key == null || key.isEmpty() || value == null || value.isEmpty()) return;
        evidence.put(key, value);
    }

    Map<String, String> evidenceSnapshot() {
        LinkedHashMap<String, String> copy = new LinkedHashMap<>(evidence);
        copy.put("task", taskId.canonical());
        if (params != null) {
            copy.put("recipe", params.recipeId().canonical());
            copy.put("quantity", Integer.toString(params.quantity()));
            copy.put("goal", params.goalKey());
            if (!params.planId().isEmpty()) copy.put("plan", params.planId());
            if (!params.stationId().isEmpty()) copy.put("station", params.stationId());
            if (!params.storageId().isEmpty()) copy.put("storage", params.storageId());
        }
        copy.put("batches.done", Integer.toString(batchesDone));
        copy.put("outputs.produced", Integer.toString(outputsProduced));
        copy.put("clicks.sent", Integer.toString(clicksSent));
        copy.put("clicks.accepted", Integer.toString(clicksAccepted));
        copy.put("fetch.rounds", Integer.toString(fetchRounds));
        copy.put("phase", phase.name());
        if (pendingFailure != null) {
            copy.put("failure.code", pendingFailure.code());
            copy.put("failure.message", pendingFailure.messageKey());
        }
        if (parked) {
            copy.put("parked", "true");
            copy.put("park.reason", parkReason);
        }
        if (lastClickStatus != null && !lastClickStatus.isEmpty()) {
            copy.put("last.click.status", lastClickStatus);
        }
        return copy;
    }
}
