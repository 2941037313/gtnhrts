package com.gtnhrts.rts.automation.step1.plan;

import com.gtnhrts.rts.api.core.CommandContext;
import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanSession.OrderOutcome;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanSession.PreviewOutcome;
import com.gtnhrts.rts.core.command.CommandCodes;
import com.gtnhrts.rts.core.command.CommandHandler;
import com.gtnhrts.rts.core.command.CommandRegistry;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Synchronous command handlers for {@code recipe.preview} (dry, READY-only preview) and
 * {@code recipe.order} (confirmed, PLAYER_UI, freshness-checked, idempotent order).
 *
 * <p>Register <b>once</b> at module load with a supplier that always resolves the current
 * world-scoped {@link RecipePlanSession}; every invocation resolves the session at call time and
 * rejects with {@code RTS-CMD-002} when no world session is active. Per-world state (previews,
 * order receipts, index, plan engine) lives in the session, so a world switch cannot accept a plan
 * id from the previous world.
 *
 * <p>Arguments are strict: unknown keys, missing required keys, duplicate quantities or quantities
 * outside {@code 1..64} are rejected with {@code RTS-CORE-013}. Command data contains only small
 * ids/flags/digests; full material/shortage lines stay in the session preview store.
 */
public final class RecipePlanCommands {

    public static final List<String> COMMANDS = List.of(RecipePlanCodes.COMMAND_PREVIEW,
            RecipePlanCodes.COMMAND_ORDER);
    private static final int MAX_CACHED_RESULTS = 256;
    private static final int MAX_ID_LENGTH = 200;
    private static final Set<String> PREVIEW_ARGS = Set.of(RecipePlanCodes.ARG_RECIPE_KEY,
            RecipePlanCodes.ARG_QUANTITY);
    private static final Set<String> ORDER_ARGS = Set.of(RecipePlanCodes.ARG_PLAN_ID,
            RecipePlanCodes.ARG_RECIPE_KEY, RecipePlanCodes.ARG_QUANTITY);

    private final Supplier<RecipePlanSession> sessions;
    private final LinkedHashMap<CommandId, CommandResult> results =
            new LinkedHashMap<CommandId, CommandResult>() {
                @Override protected boolean removeEldestEntry(Map.Entry<CommandId, CommandResult> eldest) {
                    return size() > MAX_CACHED_RESULTS;
                }
            };

    public RecipePlanCommands(Supplier<RecipePlanSession> sessions) {
        this.sessions = Objects.requireNonNull(sessions, "sessions");
    }

    /** Registers owned command names; first registration wins in the P015 registry. */
    public int register(CommandRegistry registry, ModuleId owner) {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(owner, "owner");
        CommandHandler handler = this::execute;
        int count = 0;
        for (String name : COMMANDS) {
            if (registry.register(name, owner, handler)) count++;
        }
        return count;
    }

    /** Synchronous handler body; the command bus invokes it on the main thread. */
    public synchronized CommandResult execute(CommandContext context, RtsCommand command) {
        if (command == null) throw new IllegalArgumentException("command required");
        CommandId id = command.id();
        CommandResult prior = results.get(id);
        if (prior != null) return prior;
        CommandResult result;
        if (context == null || !context.id().equals(id)) {
            result = reject(command, RecipePlanCodes.CODE_INVALID_ARGS, CommandCodes.MSG_INVALID_ARGS,
                    Map.of());
        } else if (!RecipePlanCodes.COMMAND_PREVIEW.equals(command.name())
                && !RecipePlanCodes.COMMAND_ORDER.equals(command.name())) {
            result = reject(command, RecipePlanCodes.CODE_INVALID_ARGS, CommandCodes.MSG_INVALID_ARGS,
                    Map.of());
        } else {
            RecipePlanSession session;
            try {
                session = sessions.get();
            } catch (RuntimeException unavailable) {
                session = null;
            }
            if (session == null || session.closed()) {
                Map<String, String> data = new LinkedHashMap<>();
                data.put(RecipePlanCodes.DATA_CODE, RecipePlanCodes.CODE_NOT_READY);
                result = reject(command, RecipePlanCodes.CODE_NOT_READY,
                        RecipePlanCodes.MSG_NO_SESSION, data);
            } else {
                try {
                    result = RecipePlanCodes.COMMAND_PREVIEW.equals(command.name())
                            ? preview(context, command, session)
                            : order(context, command, session);
                } catch (RuntimeException failure) {
                    result = reject(command, CommandCodes.RTS_CMD_001, CommandCodes.MSG_INTERNAL_ERROR,
                            Map.of(RecipePlanCodes.DATA_CODE, CommandCodes.RTS_CMD_001));
                }
            }
        }
        results.put(id, result);
        return result;
    }

    private CommandResult preview(CommandContext context, RtsCommand command, RecipePlanSession session) {
        if (!knownArgs(command, PREVIEW_ARGS)) return invalidArgs(command);
        String recipeKey = command.args().get(RecipePlanCodes.ARG_RECIPE_KEY);
        if (isBlank(recipeKey)) return invalidArgs(command);
        String quantityText = command.args().get(RecipePlanCodes.ARG_QUANTITY);
        int quantity = 1;
        if (quantityText != null) {
            Integer parsed = parseQuantity(quantityText);
            if (parsed == null) return invalidArgs(command);
            quantity = parsed;
        }
        String dryRun = context.attributes().get(RecipePlanCodes.ATTR_DRY_RUN);
        if (dryRun != null && !"true".equalsIgnoreCase(dryRun)) return invalidArgs(command);
        RecipeId recipeId = parseRecipe(recipeKey);
        if (recipeId == null) return invalidArgs(command);
        PreviewOutcome outcome = session.preview(recipeId, quantity);
        if (!outcome.ok() || outcome.preview() == null) {
            Map<String, String> data = new LinkedHashMap<>();
            data.put(RecipePlanCodes.DATA_RECIPE_KEY, recipeId.canonical());
            data.put(RecipePlanCodes.DATA_QUANTITY, Integer.toString(quantity));
            data.put(RecipePlanCodes.DATA_READY, "false");
            data.put(RecipePlanCodes.DATA_CAN_SUBMIT, "false");
            data.put(RecipePlanCodes.DATA_STALE, "false");
            data.put(RecipePlanCodes.DATA_CODE, nonEmpty(outcome.code(), CommandCodes.RTS_CMD_001));
            return reject(command, nonEmpty(outcome.code(), CommandCodes.RTS_CMD_001),
                    nonEmpty(outcome.messageKey(), RecipePlanCodes.MSG_INDEX_UNAVAILABLE), data);
        }
        RecipePlanPreview preview = outcome.preview();
        Map<String, String> data = new LinkedHashMap<>();
        data.put(RecipePlanCodes.DATA_PLAN_ID, preview.planId().value());
        data.put(RecipePlanCodes.DATA_RECIPE_KEY, preview.recipeId().canonical());
        data.put(RecipePlanCodes.DATA_QUANTITY, Integer.toString(preview.quantity()));
        data.put(RecipePlanCodes.DATA_GOAL_AMOUNT, Integer.toString(preview.goalAmount()));
        data.put(RecipePlanCodes.DATA_STATUS, preview.status().name());
        data.put(RecipePlanCodes.DATA_READY, Boolean.toString(preview.ready()));
        data.put(RecipePlanCodes.DATA_CAN_SUBMIT, Boolean.toString(preview.canSubmit()));
        data.put(RecipePlanCodes.DATA_STALE, Boolean.toString(preview.stale()));
        data.put(RecipePlanCodes.DATA_REVISION, Long.toString(preview.revision()));
        data.put(RecipePlanCodes.DATA_SHORTAGE, preview.shortageCompact());
        data.put(RecipePlanCodes.DATA_CAUSE, preview.cause());
        data.put(RecipePlanCodes.DATA_CODE, preview.code());
        return new CommandResult(command.id(), true, "", preview.messageKey(), data,
                Math.max(0L, preview.revision()));
    }

    private CommandResult order(CommandContext context, RtsCommand command, RecipePlanSession session) {
        if (command.origin() != CommandOrigin.PLAYER_UI) return invalidArgs(command);
        String dryRun = context.attributes().get(RecipePlanCodes.ATTR_DRY_RUN);
        if (dryRun != null && "true".equalsIgnoreCase(dryRun)) return invalidArgs(command);
        String confirmToken = context.attributes().get(RecipePlanCodes.ATTR_CONFIRM_TOKEN);
        if (isBlank(confirmToken)) {
            return reject(command, RecipePlanCodes.CODE_INVALID_ARGS, RecipePlanCodes.MSG_CONFIRM_REQUIRED,
                    Map.of(RecipePlanCodes.DATA_CODE, RecipePlanCodes.CODE_INVALID_ARGS));
        }
        if (!knownArgs(command, ORDER_ARGS)) return invalidArgs(command);
        String planText = command.args().get(RecipePlanCodes.ARG_PLAN_ID);
        String recipeKey = command.args().get(RecipePlanCodes.ARG_RECIPE_KEY);
        if (!validId(planText) || isBlank(recipeKey)) return invalidArgs(command);
        RecipeId recipeId = parseRecipe(recipeKey);
        if (recipeId == null) return invalidArgs(command);
        Integer quantity = null;
        String quantityText = command.args().get(RecipePlanCodes.ARG_QUANTITY);
        if (quantityText != null) {
            quantity = parseQuantity(quantityText);
            if (quantity == null) return invalidArgs(command);
        }
        PlanId planId = new PlanId(planText);
        OrderOutcome outcome = session.order(planId, recipeId, quantity, command.origin().name());
        Map<String, String> data = new LinkedHashMap<>();
        data.put(RecipePlanCodes.DATA_PLAN_ID, planId.value());
        data.put(RecipePlanCodes.DATA_RECIPE_KEY, recipeId.canonical());
        data.put(RecipePlanCodes.DATA_QUANTITY,
                Integer.toString(outcome.quantity() > 0 ? outcome.quantity() : (quantity == null ? 0 : quantity)));
        data.put(RecipePlanCodes.DATA_STATUS, outcome.status());
        data.put(RecipePlanCodes.DATA_READY, Boolean.toString(outcome.ready()));
        data.put(RecipePlanCodes.DATA_CAN_SUBMIT, Boolean.toString(outcome.canSubmit()));
        data.put(RecipePlanCodes.DATA_STALE, Boolean.toString(outcome.stale()));
        data.put(RecipePlanCodes.DATA_REVISION, Long.toString(Math.max(0L, outcome.revision())));
        if (outcome.accepted()) {
            data.put(RecipePlanCodes.DATA_TASK_ID, outcome.taskId());
            data.put(RecipePlanCodes.DATA_ORDER_ID, outcome.taskId());
            data.put(RecipePlanCodes.DATA_ACCEPTED_PLAN_ID, outcome.acceptedPlanId());
            data.put(RecipePlanCodes.DATA_IDEMPOTENT, Boolean.toString(outcome.idempotent()));
            return new CommandResult(command.id(), true, "",
                    nonEmpty(outcome.messageKey(), RecipePlanCodes.MSG_ORDER_ACCEPTED), data,
                    Math.max(0L, outcome.revision()));
        }
        if (!outcome.staleReason().isEmpty()) {
            data.put(RecipePlanCodes.DATA_STALE_REASON, outcome.staleReason());
        }
        if (!outcome.cause().isEmpty()) data.put(RecipePlanCodes.DATA_CAUSE, outcome.cause());
        data.put(RecipePlanCodes.DATA_CODE, nonEmpty(outcome.code(), RecipePlanCodes.CODE_NOT_READY));
        return reject(command, nonEmpty(outcome.code(), RecipePlanCodes.CODE_NOT_READY),
                nonEmpty(outcome.messageKey(), RecipePlanCodes.MSG_ORDER_REJECTED), data,
                Math.max(0L, outcome.revision()));
    }

    private CommandResult invalidArgs(RtsCommand command) {
        return reject(command, RecipePlanCodes.CODE_INVALID_ARGS, CommandCodes.MSG_INVALID_ARGS,
                Map.of(RecipePlanCodes.DATA_CODE, RecipePlanCodes.CODE_INVALID_ARGS));
    }

    private static CommandResult reject(RtsCommand command, String code, String messageKey,
            Map<String, String> data) {
        return reject(command, code, messageKey, data, 0L);
    }

    private static CommandResult reject(RtsCommand command, String code, String messageKey,
            Map<String, String> data, long revision) {
        return new CommandResult(command.id(), false, nonEmpty(code, CommandCodes.RTS_CMD_001),
                nonEmpty(messageKey, CommandCodes.MSG_FAILED), data, Math.max(0L, revision));
    }

    private static boolean knownArgs(RtsCommand command, Set<String> allowed) {
        for (String key : command.args().keySet()) {
            if (!allowed.contains(key)) return false;
        }
        return true;
    }

    private static RecipeId parseRecipe(String text) {
        if (isBlank(text) || text.length() > 256) return null;
        try {
            return RecipeId.parse(text);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    /** Strict 1..64 parser: ASCII digits only, no sign/whitespace/leading zero. */
    private static Integer parseQuantity(String text) {
        if (text == null || !text.matches("[1-9][0-9]?")) return null;
        try {
            int value = Integer.parseInt(text);
            return value >= 1 && value <= 64 ? value : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static boolean validId(String text) {
        if (isBlank(text) || text.length() > MAX_ID_LENGTH) return false;
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) return false;
        }
        return true;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String nonEmpty(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : value;
    }
}
