package com.gtnhrts.rts.ui.page.recipe;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.ui.commander.CommanderDialogs;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Whitelisted UiCommand construction and pending/confirmation handling only. It never executes,
 * mutates plan/task/favorites or treats UiResult.ok as business success.
 */
public final class RecipeActions {
    public static final String CODE_REJECTED = "RTS-UI-003";
    public static final String CODE_PENDING_OR_TIMEOUT = "RTS-UI-008";
    public static final String SELECT = "recipe.select";
    public static final String PICK = "recipe.pick";
    public static final String PREVIEW = "recipe.preview";
    public static final String ORDER = "recipe.order";
    public static final String FAVORITE = "recipe.favorite";
    public static final String CONFIRM_ORDER_KEY = "rts.ui.recipe.confirm.order";

    @FunctionalInterface
    public interface CommandSink {
        UiResult submit(UiCommand command);
    }

    public interface ConfirmSink {
        String requestConfirm(CommanderDialogs.ConfirmRequest request);

        Optional<CommanderDialogs.ConfirmRequest> takeConfirmed(String dialogId);
    }

    public record Outcome(boolean submitted, boolean awaitingVerification, boolean awaitingConfirmation,
            String requestId, String code, UiResult result) {
        public static Outcome rejected(String code) {
            return new Outcome(false, false, false, "", code == null || code.isBlank() ? CODE_REJECTED : code, null);
        }
    }

    private record PendingIntent(String requestId, String submittedRevision) {
    }

    private record PendingOrder(String dialogId, String requestId, String planId, String recipeKey, String intent) {
    }

    private CommandSink commands;
    private ConfirmSink confirmations;
    private final LinkedHashMap<String, PendingIntent> pending = new LinkedHashMap<>();
    private long nextRequest;
    private long nextDialog;
    private PendingOrder pendingOrder;

    public RecipeActions(CommandSink commands, ConfirmSink confirmations) {
        this.commands = Objects.requireNonNull(commands, "commands");
        this.confirmations = Objects.requireNonNull(confirmations, "confirmations");
    }

    /** Rebind to the attached P108 page context; tests keep their injected fake sinks. */
    public void bind(CommandSink nextCommands, ConfirmSink nextConfirmations) {
        this.commands = Objects.requireNonNull(nextCommands, "commands");
        this.confirmations = Objects.requireNonNull(nextConfirmations, "confirmations");
    }

    private String nextRequestId() {
        return "recipe.req." + (++nextRequest);
    }

    public boolean isPending(String intent) {
        return intent != null && pending.containsKey(intent);
    }

    public boolean anyPending() {
        return !pending.isEmpty();
    }

    /** Only a changed readback revision releases pending guards; it never submits/replays. */
    public void observeRevision(RecipeViewState state, String revision) {
        if (state == null) return;
        state.observeRevision(revision);
        if (revision == null) return;
        pending.entrySet().removeIf(e -> !revision.equals(e.getValue().submittedRevision()));
    }

    public Outcome selectNode(RecipeViewState state, String nodeKey, String recipeKey, String alternativeKey) {
        if (state == null || blank(nodeKey) || blank(recipeKey)) return Outcome.rejected(CODE_REJECTED);
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("nodeKey", nodeKey);
        args.put("recipeKey", recipeKey);
        if (!blank(alternativeKey)) args.put("alternativeKey", alternativeKey);
        return submit("select|" + nodeKey + "|" + recipeKey + "|" + args.getOrDefault("alternativeKey", ""),
                state, SELECT, args, false, null);
    }

    public Outcome pickManual(RecipeViewState state, String itemKey, String recipeKey) {
        if (state == null || blank(itemKey) || blank(recipeKey)) return Outcome.rejected(CODE_REJECTED);
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("itemKey", itemKey);
        args.put("recipeKey", recipeKey);
        return submit("pick|" + itemKey + "|" + recipeKey, state, PICK, args, false, null);
    }

    public Outcome preview(RecipeViewState state, String planId, String recipeKey) {
        if (state == null || blank(planId) || blank(recipeKey)) return Outcome.rejected(CODE_REJECTED);
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("planId", planId);
        args.put("recipeKey", recipeKey);
        return submit("preview|" + planId + "|" + recipeKey, state, PREVIEW, args, true, null);
    }

    /** Only sends a favorite add/remove command; confirmed lists update solely from source readback. */
    public Outcome favorite(RecipeViewState state, boolean add, String targetKind, String targetKey) {
        if (state == null || blank(targetKind) || blank(targetKey)) return Outcome.rejected(CODE_REJECTED);
        String action = add ? "add" : "remove";
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("action", action);
        args.put("targetKind", targetKind);
        args.put("targetKey", targetKey);
        return submit("favorite|" + action + "|" + targetKind + "|" + targetKey, state, FAVORITE, args, false, null);
    }

    private Outcome submit(String intent, RecipeViewState state, String type, Map<String, Object> args,
            boolean dryRun, String confirmToken) {
        PendingIntent prior = pending.get(intent);
        if (prior != null) return new Outcome(false, true, false, prior.requestId(), CODE_PENDING_OR_TIMEOUT, null);
        String requestId = nextRequestId();
        pending.put(intent, new PendingIntent(requestId, state.revision()));
        UiCommand command = new UiCommand(requestId, CommandOrigin.PLAYER_UI, type, args, confirmToken, dryRun);
        UiResult result;
        try {
            result = commands.submit(command);
        } catch (RuntimeException failure) {
            return new Outcome(false, true, false, requestId, CODE_PENDING_OR_TIMEOUT, null);
        }
        if (result == null) {
            return new Outcome(false, true, false, requestId, CODE_PENDING_OR_TIMEOUT, null);
        }
        if (!result.ok()) {
            pending.remove(intent);
            String code = result.code().isBlank() ? CODE_REJECTED : result.code();
            return new Outcome(false, false, false, requestId, code, result);
        }
        // ok only means accepted; pending and non-pending successes both await fresh view revision.
        return new Outcome(true, true, false, requestId, "", result);
    }

    /** Requests the P108 confirmation overlay only; no order command is built before confirmation. */
    public Outcome order(RecipeViewState state, RecipePreviewView.Preview preview, String planId,
            String recipeKey) {
        if (state == null || preview == null || blank(planId) || blank(recipeKey)
                || !preview.planId().equals(planId) || !preview.recipeKey().equals(recipeKey)
                || !preview.ready() || !preview.canSubmit() || preview.stale() || preview.awaiting()) {
            return Outcome.rejected(CODE_PENDING_OR_TIMEOUT);
        }
        if (pendingOrder != null) {
            return new Outcome(false, true, false, pendingOrder.requestId(), CODE_PENDING_OR_TIMEOUT, null);
        }
        String key = "order|" + planId + "|" + recipeKey;
        PendingIntent prior = pending.get(key);
        if (prior != null) return new Outcome(false, true, false, prior.requestId(), CODE_PENDING_OR_TIMEOUT, null);
        String requestId = nextRequestId();
        String dialogId = "recipe.order.confirm." + (++nextDialog);
        CommanderDialogs.ConfirmRequest request = new CommanderDialogs.ConfirmRequest(dialogId,
                RecipeTabs.LANG_PREFIX + "title", CONFIRM_ORDER_KEY, "recipe.order:" + planId, true);
        try {
            String assigned = confirmations.requestConfirm(request);
            if (assigned == null || assigned.isBlank()) return Outcome.rejected(CODE_PENDING_OR_TIMEOUT);
            pendingOrder = new PendingOrder(assigned, requestId, planId, recipeKey, key);
            return new Outcome(false, false, true, requestId, "", null);
        } catch (RuntimeException failure) {
            pendingOrder = null;
            return Outcome.rejected(CODE_PENDING_OR_TIMEOUT);
        }
    }

    /**
     * Polls confirmation exactly once. Empty result (cancel/unresolved/expired) sends nothing.
     * Only a matching one-shot confirmation with unchanged preview plan builds recipe.order.
     */
    public Outcome takeOrderConfirmation(RecipeViewState state) {
        PendingOrder waiting = pendingOrder;
        if (waiting == null) return Outcome.rejected(CODE_REJECTED);
        Optional<CommanderDialogs.ConfirmRequest> confirmed;
        try {
            confirmed = confirmations.takeConfirmed(waiting.dialogId());
        } catch (RuntimeException failure) {
            confirmed = Optional.empty();
        }
        if (confirmed.isEmpty()) {
            return new Outcome(false, false, true, waiting.requestId(), CODE_PENDING_OR_TIMEOUT, null);
        }
        pendingOrder = null;
        CommanderDialogs.ConfirmRequest request = confirmed.get();
        if (state == null || !request.actionId().equals("recipe.order:" + waiting.planId())
                || !state.previewPlanId().equals(waiting.planId())) {
            return Outcome.rejected(CODE_REJECTED);
        }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("planId", waiting.planId());
        args.put("recipeKey", waiting.recipeKey());
        return submit(waiting.intent(), state, ORDER, args, false, request.id());
    }

    /** User cancelled/left before confirming: discard pending dialog; never submit or reuse requestId. */
    public boolean cancelOrderConfirmation() {
        if (pendingOrder == null) return false;
        pendingOrder = null;
        return true;
    }

    public boolean awaitingOrderConfirmation() {
        return pendingOrder != null;
    }

    public String pendingOrderDialogId() {
        return pendingOrder == null ? "" : pendingOrder.dialogId();
    }

    public String pendingOrderRequestId() {
        return pendingOrder == null ? "" : pendingOrder.requestId();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
