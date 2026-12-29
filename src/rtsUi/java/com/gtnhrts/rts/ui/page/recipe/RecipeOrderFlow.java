package com.gtnhrts.rts.ui.page.recipe;

import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.ui.core.runtime.PendingCommand;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.lwjgl.input.Keyboard;

/**
 * Step-1 recipe preview/order flow owned by the recipe page. It only builds {@code recipe.preview}
 * / {@code recipe.order} through {@link RecipeActions} and reads the full preview through the
 * {@link RecipePreviewView.ReadPort}; it never executes world actions and never treats acceptance
 * as completion.
 *
 * <p>State machine: IDLE → PREVIEW_PENDING → READY / NOT_READY / STALE / PREVIEW_FAILED /
 * PREVIEW_UNKNOWN → AWAITING_CONFIRM (P108 dialog; no command yet) → ORDER_PENDING → ACCEPTED
 * (task created, not done) / ORDER_FAILED / ORDER_STALE / ORDER_UNKNOWN. Cancelling the dialog
 * sends nothing. Duplicate clicks while a request/dialog/acceptance is active never create a
 * second preview/order; the order button is disabled unless the preview is READY and fresh.
 *
 * <p>Quantities are craft counts. The preview command accepts 1..64, but the step-1 order intake
 * accepts 1..16; the page offers 1..16 so a READY preview can always be ordered.
 */
public final class RecipeOrderFlow {
    public static final int MIN_QUANTITY = 1;
    public static final int MAX_QUANTITY = RecipeActions.MAX_QUANTITY;
    public static final String CODE_STALE = "RTS-PLAN-018";
    public static final String CODE_CONFLICT = "RTS-CORE-014";
    public static final String CODE_UNKNOWN = "RTS-UI-008";
    public static final String CODE_DUPLICATE = "RTS-UI-003";
    public static final String CODE_REJECTED = "RTS-UI-003";

    public enum Phase {
        IDLE,
        PREVIEW_PENDING,
        READY,
        NOT_READY,
        STALE,
        PREVIEW_UNKNOWN,
        PREVIEW_FAILED,
        AWAITING_CONFIRM,
        ORDER_PENDING,
        ACCEPTED,
        ORDER_FAILED,
        ORDER_STALE,
        ORDER_UNKNOWN,
        CANCELLED
    }

    /** Current task record of an accepted order; empty state means unavailable/not found. */
    public record TaskStatus(String state, String failureCode, String failureMessageKey) {
        public static final TaskStatus EMPTY = new TaskStatus("", "", "");

        public TaskStatus {
            state = state == null ? "" : state;
            failureCode = failureCode == null ? "" : failureCode;
            failureMessageKey = failureMessageKey == null ? "" : failureMessageKey;
        }
    }

    @FunctionalInterface
    public interface TaskStatusPort {
        TaskStatus read(String taskId);

        TaskStatusPort NONE = taskId -> TaskStatus.EMPTY;
    }

    private final RecipeActions actions;
    private final RecipeViewState state;
    private final RecipePreviewView previewView;
    private final TaskStatusPort tasks;
    private String recipeKey = "";
    private String previewKey = "";
    private int previewQuantity;
    private String planId = "";
    private String taskId = "";
    private String acceptedPlanId = "";
    private boolean idempotent;
    private Phase phase = Phase.IDLE;
    private String statusKey = "rts.ui.step1.recipe.status.idle";
    private String detailKey = "";
    private String code = "";
    private String noticeKey = "";
    private String quantityText = "1";
    private String lastQuantityText = "1";
    private boolean quantityFocused;
    private boolean quantityReplacing;
    private String previewRequestId = "";
    private String orderRequestId = "";
    private String gapText = "";
    private boolean dirty;

    public RecipeOrderFlow(RecipeActions actions, RecipeViewState state, RecipePreviewView previewView,
            TaskStatusPort tasks) {
        this.actions = Objects.requireNonNull(actions, "actions");
        this.state = Objects.requireNonNull(state, "state");
        this.previewView = Objects.requireNonNull(previewView, "previewView");
        this.tasks = tasks == null ? TaskStatusPort.NONE : tasks;
    }

    public Phase phase() { return phase; }
    public String statusKey() { return statusKey; }
    public String detailKey() { return detailKey; }
    public String code() { return code; }
    public String noticeKey() { return noticeKey; }
    public String recipeKey() { return recipeKey; }
    public String planId() { return planId; }
    public String taskId() { return taskId; }
    public String acceptedPlanId() { return acceptedPlanId; }
    public boolean idempotent() { return idempotent; }
    public String previewKey() { return previewKey; }
    public boolean quantityFocused() { return quantityFocused; }
    public String quantityText() { return quantityText; }
    public boolean busy() { return phase == Phase.PREVIEW_PENDING || phase == Phase.ORDER_PENDING
            || phase == Phase.AWAITING_CONFIRM; }
    public boolean awaitingOrderResult() { return phase == Phase.ORDER_PENDING; }
    public boolean awaitingPreviewResult() { return phase == Phase.PREVIEW_PENDING; }
    public String orderRequestId() { return orderRequestId; }
    public String previewRequestId() { return previewRequestId; }

    public boolean consumeChanged() {
        boolean changed = dirty;
        dirty = false;
        return changed;
    }

    private void markChanged() { dirty = true; }

    public int quantity() {
        return parseQuantity(quantityText);
    }

    private static int parseQuantity(String text) {
        if (text == null || !text.matches("[0-9]{1,2}")) return -1;
        int value = Integer.parseInt(text);
        return value >= MIN_QUANTITY && value <= MAX_QUANTITY ? value : -1;
    }

    /** Selects the recipe the terminal currently shows; a different recipe drops the old preview. */
    public void selectRecipe(String next) {
        if (phase == Phase.AWAITING_CONFIRM || phase == Phase.ORDER_PENDING) return;
        String value = next == null ? "" : next;
        if (value.equals(recipeKey)) return;
        recipeKey = value;
        clearPreview();
        markChanged();
    }

    private void clearPreview() {
        planId = "";
        previewKey = "";
        previewQuantity = 0;
        previewRequestId = "";
        taskId = "";
        acceptedPlanId = "";
        idempotent = false;
        orderRequestId = "";
        detailKey = "";
        code = "";
        noticeKey = "";
        gapText = "";
        phase = Phase.IDLE;
        statusKey = "rts.ui.step1.recipe.status.idle";
        state.setPreviewPlanId("");
        try { previewView.show(""); } catch (RuntimeException ignored) { }
        actions.cancelOrderConfirmation();
    }

    public void focusQuantity() {
        if (phase == Phase.AWAITING_CONFIRM || phase == Phase.ORDER_PENDING) {
            noticeKey = "rts.ui.step1.recipe.notice.confirmPending";
            markChanged();
            return;
        }
        quantityFocused = true;
        quantityReplacing = true;
        markChanged();
    }

    /** Leaves the quantity field, keeping the last valid value; invalid input is discarded. */
    public void blurQuantity() {
        if (!quantityFocused) return;
        quantityFocused = false;
        quantityReplacing = false;
        commitQuantity();
        markChanged();
    }

    private void commitQuantity() {
        int parsed = quantity();
        if (parsed < 0) { quantityText = lastQuantityText; return; }
        lastQuantityText = quantityText;
        if (hasPreview() && parsed != previewQuantity) {
            // A changed craft count invalidates the old preview; ordering the old plan would conflict.
            clearPreview();
            noticeKey = "rts.ui.step1.recipe.notice.quantityChanged";
        }
    }

    private void cancelQuantityEdit() {
        quantityFocused = false;
        quantityReplacing = false;
        quantityText = lastQuantityText;
    }

    /** Handles keys only while the quantity field owns input; returns true when consumed. */
    public boolean handleQuantityKey(UiInputEvent event) {
        if (!quantityFocused || event == null) return false;
        if (phase == Phase.AWAITING_CONFIRM || phase == Phase.ORDER_PENDING) return true;
        UiInputKind kind = event.kind();
        if (kind == UiInputKind.KEY_DOWN) {
            int key = event.keyCode();
            if (key == Keyboard.KEY_ESCAPE) { cancelQuantityEdit(); markChanged(); return true; }
            if (key == Keyboard.KEY_RETURN) {
                if (quantity() < 0) {
                    // Invalid typed input never previews; restore the last valid count and explain.
                    quantityFocused = false;
                    quantityReplacing = false;
                    quantityText = lastQuantityText;
                    noticeKey = "rts.ui.step1.recipe.notice.quantityInvalid";
                    markChanged();
                    return true;
                }
                blurQuantity();
                if (!recipeKey.isBlank()) preview();
                return true;
            }
            if (key == Keyboard.KEY_BACK) {
                if (quantityReplacing) { quantityText = ""; quantityReplacing = false; }
                else if (!quantityText.isEmpty()) quantityText = quantityText.substring(0, quantityText.length() - 1);
                markChanged();
                return true;
            }
            if ((event.modifiers() & (2 | 4 | 8)) == 0) {
                String incoming = event.text().isEmpty()
                        ? (event.ch() == '\0' ? "" : String.valueOf(event.ch())) : event.text();
                appendQuantityDigits(incoming);
            }
            return true;
        }
        if (kind == UiInputKind.CHAR || kind == UiInputKind.TEXT) {
            String incoming = kind == UiInputKind.CHAR
                    ? (event.ch() == '\0' ? "" : String.valueOf(event.ch())) : event.text();
            appendQuantityDigits(incoming);
            return true;
        }
        return false;
    }

    private void appendQuantityDigits(String incoming) {
        if (incoming == null || incoming.isEmpty()) return;
        StringBuilder next = new StringBuilder(quantityReplacing ? "" : quantityText);
        for (int i = 0; i < incoming.length(); i++) {
            char c = incoming.charAt(i);
            if (c >= '0' && c <= '9' && next.length() < 2) next.append(c);
        }
        quantityReplacing = false;
        quantityText = next.toString();
        markChanged();
    }

    public void adjustQuantity(int delta) {
        if (phase == Phase.AWAITING_CONFIRM || phase == Phase.ORDER_PENDING) {
            noticeKey = "rts.ui.step1.recipe.notice.confirmPending";
            markChanged();
            return;
        }
        int current = quantity();
        if (current < 0) current = Math.max(MIN_QUANTITY, parseQuantity(lastQuantityText));
        if (current < 0) current = MIN_QUANTITY;
        int next = Math.max(MIN_QUANTITY, Math.min(MAX_QUANTITY, current + Integer.signum(delta)));
        if (hasPreview() && next != previewQuantity) {
            clearPreview();
            noticeKey = "rts.ui.step1.recipe.notice.quantityChanged";
        }
        quantityText = Integer.toString(next);
        lastQuantityText = quantityText;
        quantityFocused = false;
        quantityReplacing = false;
        markChanged();
    }

    private boolean hasPreview() {
        return phase != Phase.IDLE && phase != Phase.PREVIEW_FAILED && phase != Phase.PREVIEW_UNKNOWN;
    }

    /** Requests a dry preview for the selected recipe and current quantity. */
    public RecipeActions.Outcome preview() {
        noticeKey = "";
        if (recipeKey.isBlank()) {
            noticeKey = "rts.ui.step1.recipe.notice.recipeRequired";
            markChanged();
            return null;
        }
        int qty = quantity();
        if (qty < 0) {
            noticeKey = "rts.ui.step1.recipe.notice.quantityInvalid";
            markChanged();
            return null;
        }
        if (phase == Phase.PREVIEW_PENDING) return null;
        String key = recipeKey;
        // A new preview supersedes any previous order receipt; accepted state never leaks across plans.
        taskId = "";
        acceptedPlanId = "";
        idempotent = false;
        orderRequestId = "";
        RecipeActions.Outcome outcome = actions.preview(state, key, qty);
        previewKey = key;
        previewQuantity = qty;
        applyPreviewOutcome(outcome, key, qty);
        return outcome;
    }

    private void applyPreviewOutcome(RecipeActions.Outcome outcome, String key, int qty) {
        if (outcome == null) {
            phase = Phase.PREVIEW_UNKNOWN;
            statusKey = "rts.ui.step1.recipe.status.unknown";
            code = CODE_UNKNOWN;
            detailKey = "";
            markChanged();
            return;
        }
        UiResult result = outcome.result();
        if (result == null) {
            // No transport result: either a duplicate guarded request or an uncertain submission.
            if (outcome.awaitingVerification()) {
                phase = Phase.PREVIEW_PENDING;
                previewRequestId = outcome.requestId();
                statusKey = "rts.ui.step1.recipe.status.previewing";
            } else {
                phase = Phase.PREVIEW_UNKNOWN;
                statusKey = "rts.ui.step1.recipe.status.unknown";
                code = outcome.code().isBlank() ? CODE_UNKNOWN : outcome.code();
            }
            markChanged();
            return;
        }
        previewRequestId = outcome.requestId();
        if (result.pending()) {
            phase = Phase.PREVIEW_PENDING;
            statusKey = "rts.ui.step1.recipe.status.previewing";
            markChanged();
            return;
        }
        applyPreviewResult(result, key, qty);
    }

    /** Applies a terminal preview command result; also used when polling an async acknowledgement. */
    public void applyPreviewResult(UiResult result, String key, int qty) {
        Map<String, Object> data = data(result);
        if (!result.ok()) {
            clearPreviewOnly();
            String rejected = result.code();
            if (CODE_UNKNOWN.equals(rejected) || CODE_DUPLICATE.equals(rejected)) {
                phase = Phase.PREVIEW_UNKNOWN;
                statusKey = "rts.ui.step1.recipe.status.unknown";
            } else {
                phase = Phase.PREVIEW_FAILED;
                statusKey = "rts.ui.step1.recipe.status.failed";
            }
            code = rejected;
            detailKey = nonBlank(result.messageKey(), "rts.ui.step1.recipe.notice.previewFailed");
            markChanged();
            return;
        }
        String newPlan = str(data.get("planId"));
        if (newPlan.isBlank()) {
            clearPreviewOnly();
            phase = Phase.PREVIEW_UNKNOWN;
            statusKey = "rts.ui.step1.recipe.status.unknown";
            code = CODE_UNKNOWN;
            markChanged();
            return;
        }
        planId = newPlan;
        previewKey = key;
        previewQuantity = qty;
        previewRequestId = "";
        taskId = "";
        acceptedPlanId = "";
        idempotent = false;
        orderRequestId = "";
        noticeKey = "";
        code = str(data.get("code"));
        gapText = str(data.get("shortage"));
        if ("none".equalsIgnoreCase(gapText)) gapText = "";
        state.setPreviewPlanId(planId);
        try {
            previewView.show(planId);
        } catch (RuntimeException failure) {
            previewView.show("");
        }
        RecipePreviewView.Preview preview = previewView.preview();
        if (preview == null || !planId.equals(previewView.loadedPlanId())) {
            phase = Phase.PREVIEW_UNKNOWN;
            statusKey = "rts.ui.step1.recipe.status.unknown";
            detailKey = "rts.ui.step1.recipe.notice.previewMissing";
            markChanged();
            return;
        }
        classifyPreview(preview);
        markChanged();
    }

    private void classifyPreview(RecipePreviewView.Preview preview) {
        detailKey = "";
        if (preview.stale()) {
            phase = Phase.STALE;
            statusKey = "rts.ui.step1.recipe.status.stale";
            detailKey = preview.summaryKey();
            return;
        }
        if (preview.ready() && preview.canSubmit()) {
            phase = Phase.READY;
            statusKey = "rts.ui.step1.recipe.status.ready";
            return;
        }
        phase = Phase.NOT_READY;
        statusKey = causeKey(preview.cause(), preview.ready());
        detailKey = "";
    }

    private void clearPreviewOnly() {
        planId = "";
        previewKey = "";
        previewQuantity = 0;
        taskId = "";
        acceptedPlanId = "";
        idempotent = false;
        state.setPreviewPlanId("");
        try { previewView.show(""); } catch (RuntimeException ignored) { }
        actions.cancelOrderConfirmation();
    }

    /** True only when the preview is READY/fresh and no order has been accepted for this plan. */
    public boolean canOrder() {
        return phase == Phase.READY && !planId.isBlank() && planId.equals(state.previewPlanId())
                && previewView.canOrder(state) && taskId.isBlank();
    }

    public String quantityKey() {
        return "rts.ui.step1.recipe.quantity " + (quantityFocused ? (quantityText + "|") : quantityText);
    }

    public String previewActionKey() {
        return phase == Phase.PREVIEW_PENDING ? "rts.ui.step1.recipe.action.previewing"
                : "rts.ui.step1.recipe.action.preview";
    }

    public String orderActionKey() {
        return switch (phase) {
            case ACCEPTED -> "rts.ui.step1.recipe.action.accepted";
            case AWAITING_CONFIRM -> "rts.ui.step1.recipe.action.confirmPending";
            case ORDER_PENDING -> "rts.ui.step1.recipe.action.orderPending";
            case STALE, ORDER_STALE -> "rts.ui.step1.recipe.action.rePreview";
            default -> "rts.ui.step1.recipe.action.order";
        };
    }

    /** Requests the P108 confirmation dialog; duplicate calls while it is open open no second dialog. */
    public RecipeActions.Outcome order() {
        noticeKey = "";
        if (phase == Phase.AWAITING_CONFIRM) {
            noticeKey = "rts.ui.step1.recipe.notice.confirmPending";
            markChanged();
            return null;
        }
        if (phase == Phase.ACCEPTED) {
            noticeKey = "rts.ui.step1.recipe.notice.alreadyAccepted";
            markChanged();
            return null;
        }
        if (phase == Phase.ORDER_PENDING) {
            noticeKey = "rts.ui.step1.recipe.notice.orderPending";
            markChanged();
            return null;
        }
        if (!canOrder()) {
            noticeKey = phase == Phase.STALE || phase == Phase.ORDER_STALE
                    ? "rts.ui.step1.recipe.notice.rePreview" : "rts.ui.step1.recipe.notice.notReady";
            markChanged();
            return null;
        }
        int qty = quantity();
        if (qty < 0) {
            noticeKey = "rts.ui.step1.recipe.notice.quantityInvalid";
            markChanged();
            return null;
        }
        RecipeActions.Outcome outcome = actions.order(state, previewView.preview(), planId, recipeKey, qty);
        if (outcome.awaitingConfirmation()) {
            phase = Phase.AWAITING_CONFIRM;
            statusKey = "rts.ui.step1.recipe.status.confirm";
            detailKey = "";
            markChanged();
        } else if (!outcome.awaitingVerification()) {
            noticeKey = "rts.ui.step1.recipe.notice.orderUnavailable";
            markChanged();
        }
        return outcome;
    }

    /** Polls confirmation state; called by the page tick. An unconfirmed dialog sends nothing. */
    public void onOrderOutcome(RecipeActions.Outcome outcome) {
        if (outcome == null) return;
        if (outcome.awaitingConfirmation()) {
            if (phase != Phase.AWAITING_CONFIRM) {
                phase = Phase.AWAITING_CONFIRM;
                statusKey = "rts.ui.step1.recipe.status.confirm";
                markChanged();
            }
            return;
        }
        UiResult result = outcome.result();
        if (result == null) {
            phase = Phase.ORDER_UNKNOWN;
            statusKey = "rts.ui.step1.recipe.status.orderUnknown";
            code = outcome.code().isBlank() ? CODE_UNKNOWN : outcome.code();
            detailKey = "rts.ui.step1.recipe.notice.orderUnknown";
            markChanged();
            return;
        }
        orderRequestId = outcome.requestId();
        if (result.pending()) {
            phase = Phase.ORDER_PENDING;
            statusKey = "rts.ui.step1.recipe.status.orderPending";
            markChanged();
            return;
        }
        applyOrderResult(result);
    }

    /** User cancelled the confirmation dialog before confirming: nothing was sent. */
    public void onOrderCancelled() {
        if (phase != Phase.AWAITING_CONFIRM) return;
        phase = Phase.CANCELLED;
        statusKey = "rts.ui.step1.recipe.status.cancelled";
        detailKey = "";
        noticeKey = "rts.ui.step1.recipe.notice.cancelled";
        markChanged();
    }

    /** Applies a terminal order result; also used when polling an async acknowledgement. */
    public void applyOrderResult(UiResult result) {
        orderRequestId = "";
        Map<String, Object> data = data(result);
        if (result.ok()) {
            String acceptedTask = str(data.get("taskId"));
            if (acceptedTask.isBlank()) acceptedTask = str(data.get("orderId"));
            if (acceptedTask.isBlank()) {
                phase = Phase.ORDER_UNKNOWN;
                statusKey = "rts.ui.step1.recipe.status.orderUnknown";
                code = CODE_UNKNOWN;
                detailKey = "rts.ui.step1.recipe.notice.orderUnknown";
                markChanged();
                return;
            }
            taskId = acceptedTask;
            acceptedPlanId = str(data.get("acceptedPlanId"));
            idempotent = "true".equalsIgnoreCase(str(data.get("idempotent")));
            phase = Phase.ACCEPTED;
            statusKey = "rts.ui.step1.recipe.status.accepted";
            code = "";
            detailKey = "";
            noticeKey = "";
            markChanged();
            return;
        }
        String rejected = result.code();
        String messageKey = result.messageKey();
        code = rejected;
        noticeKey = "";
        if (CODE_STALE.equals(rejected)) {
            phase = Phase.ORDER_STALE;
            statusKey = "rts.ui.step1.recipe.status.outdated";
            detailKey = nonBlank(messageKey, "rts.ui.step1.recipe.notice.stale");
            state.setPreviewPlanId(planId);
            try { previewView.show(planId); } catch (RuntimeException ignored) { }
            markChanged();
            return;
        }
        if (CODE_UNKNOWN.equals(rejected) || CODE_DUPLICATE.equals(rejected)) {
            phase = Phase.ORDER_UNKNOWN;
            statusKey = "rts.ui.step1.recipe.status.orderUnknown";
            detailKey = "rts.ui.step1.recipe.notice.orderUnknown";
            noticeKey = messageKey == null || messageKey.isBlank()
                    || "rts.ui.runtime.outcomeUnknown".equals(messageKey) ? "" : messageKey;
            markChanged();
            return;
        }
        phase = Phase.ORDER_FAILED;
        statusKey = "rts.ui.step1.recipe.status.orderFailed";
        detailKey = nonBlank(messageKey, "rts.ui.step1.recipe.notice.orderRejected");
        markChanged();
    }

    /**
     * Polls P104 tracked command results for this flow's own pending preview/order request ids. It
     * never resubmits; a timed-out tracked command settles as unknown, not success.
     */
    public boolean poll(Object commandsSection) {
        if (!(commandsSection instanceof Collection<?> commands)) return false;
        for (Object item : commands) {
            if (!(item instanceof PendingCommand tracked) || tracked.pending() || tracked.result() == null) {
                continue;
            }
            if (phase == Phase.ORDER_PENDING && tracked.requestId().equals(orderRequestId)) {
                applyOrderResult(tracked.result());
                return true;
            }
            if (phase == Phase.PREVIEW_PENDING && tracked.requestId().equals(previewRequestId)) {
                applyPreviewResult(tracked.result(), previewKey, previewQuantity);
                return true;
            }
        }
        return false;
    }

    /** Task state of the accepted order read fresh from the TaskService port; empty when absent. */
    public TaskStatus taskStatus() {
        if (taskId.isBlank()) return TaskStatus.EMPTY;
        try {
            TaskStatus status = tasks.read(taskId);
            return status == null ? TaskStatus.EMPTY : status;
        } catch (RuntimeException unavailable) {
            return TaskStatus.EMPTY;
        }
    }

    /** Display lines: status, material gaps, accepted task state and notices; never "success". */
    public List<String> lines() {
        if (phase == Phase.IDLE && noticeKey.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        RecipePreviewView.Preview preview = previewView.preview();
        if (phase == Phase.READY || phase == Phase.NOT_READY || phase == Phase.STALE
                || phase == Phase.AWAITING_CONFIRM || phase == Phase.ORDER_STALE
                || phase == Phase.ORDER_FAILED || phase == Phase.ORDER_UNKNOWN
                || phase == Phase.ORDER_PENDING) {
            out.add(statusKey);
            if (!detailKey.isBlank()) out.add(detailKey);
            if (preview != null && planId.equals(preview.planId())
                    && (phase == Phase.READY || phase == Phase.NOT_READY || phase == Phase.STALE
                        || phase == Phase.AWAITING_CONFIRM)) {
                if (preview.quantity() > 0) {
                    out.add("rts.ui.step1.recipe.quantityInfo " + preview.quantity() + " × "
                            + preview.goalAmount());
                }
                for (RecipePreviewView.Line line : preview.materials()) {
                    String label = line.labelKey().isBlank() ? line.key() : line.labelKey();
                    out.add((line.missing() > 0 ? "rts.ui.step1.recipe.materialShort "
                            : "rts.ui.step1.recipe.material ") + label + " " + line.amount()
                            + "/" + line.required());
                }
                if (!gapText.isBlank()) out.add("rts.ui.step1.recipe.shortage " + gapText);
                for (String gap : preview.gapKeys()) {
                    if (!gap.isBlank() && !gap.equals(detailKey) && out.size() < 10) out.add(gap);
                }
            }
        } else {
            out.add(statusKey);
            if (!detailKey.isBlank() && !detailKey.equals(statusKey)) out.add(detailKey);
        }
        if (phase == Phase.ACCEPTED) {
            out.add((idempotent ? "rts.ui.step1.recipe.accepted.idempotent "
                    : "rts.ui.step1.recipe.accepted ") + taskId);
            TaskStatus status = taskStatus();
            if (!status.state().isBlank()) {
                if ("COMPLETED".equals(status.state())) {
                    out.add("rts.ui.step1.recipe.taskDone " + taskId);
                } else if ("FAILED".equals(status.state()) || "NEEDS_ATTENTION".equals(status.state())) {
                    out.add(("FAILED".equals(status.state()) ? "rts.ui.step1.recipe.taskFailed "
                            : "rts.ui.step1.recipe.taskNeedsAttention ") + status.failureCode());
                    if (!status.failureMessageKey().isBlank()) out.add(status.failureMessageKey());
                } else {
                    out.add("rts.ui.step1.recipe.taskState " + status.state());
                }
            } else {
                out.add("rts.ui.step1.recipe.taskState " + "QUEUED");
            }
            if (!acceptedPlanId.isBlank() && !acceptedPlanId.equals(planId)) {
                out.add("rts.ui.step1.recipe.acceptedPlan " + acceptedPlanId);
            }
        }
        if (!noticeKey.isBlank()) out.add(noticeKey);
        return List.copyOf(out);
    }

    private static String causeKey(String cause, boolean ready) {
        if (ready) return "rts.ui.step1.recipe.cause.intake_unavailable";
        return switch (cause == null ? "" : cause) {
            case "material_shortage" -> "rts.ui.step1.recipe.cause.material_shortage";
            case "no_station" -> "rts.ui.step1.recipe.cause.no_station";
            case "unknown_stock" -> "rts.ui.step1.recipe.cause.unknown_stock";
            case "unknown_world" -> "rts.ui.step1.recipe.cause.unknown_world";
            case "no_recipe" -> "rts.ui.step1.recipe.cause.no_recipe";
            case "budget_exhausted" -> "rts.ui.step1.recipe.cause.budget_exhausted";
            case "unsupported" -> "rts.ui.step1.recipe.cause.unsupported";
            case "stale" -> "rts.ui.step1.recipe.cause.stale";
            case "intake_unavailable" -> "rts.ui.step1.recipe.cause.intake_unavailable";
            case "cancelled" -> "rts.ui.step1.recipe.cause.cancelled";
            default -> "rts.ui.step1.recipe.cause.other";
        };
    }

    private static Map<String, Object> data(UiResult result) {
        if (result == null || !(result.data() instanceof Map<?, ?> raw)) return Map.of();
        LinkedHashMap<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                copy.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return copy;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String nonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    /** Drops in-flight local state on page dispose; never sends a command to cancel an order. */
    public void dispose() {
        actions.cancelOrderConfirmation();
        quantityFocused = false;
        quantityReplacing = false;
        previewRequestId = "";
        orderRequestId = "";
    }
}
