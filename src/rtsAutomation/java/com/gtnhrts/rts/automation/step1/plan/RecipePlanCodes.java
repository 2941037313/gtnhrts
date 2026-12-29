package com.gtnhrts.rts.automation.step1.plan;

import com.gtnhrts.rts.autocore.plan.core.PlanCoreDiagnostics;
import com.gtnhrts.rts.core.command.CommandCodes;

/**
 * Shared names for the step-1 recipe plan command surface. W6/W7 should use these constants instead
 * of duplicating literal argument/data keys.
 */
public final class RecipePlanCodes {

    public static final String COMMAND_PREVIEW = "recipe.preview";
    public static final String COMMAND_ORDER = "recipe.order";

    public static final String ARG_RECIPE_KEY = "recipeKey";
    public static final String ARG_QUANTITY = "quantity";
    public static final String ARG_PLAN_ID = "planId";

    public static final String ATTR_DRY_RUN = "dryRun";
    public static final String ATTR_CONFIRM_TOKEN = "confirmToken";

    public static final String DATA_PLAN_ID = "planId";
    public static final String DATA_RECIPE_KEY = "recipeKey";
    public static final String DATA_QUANTITY = "quantity";
    public static final String DATA_GOAL_AMOUNT = "goalAmount";
    public static final String DATA_STATUS = "status";
    public static final String DATA_READY = "ready";
    public static final String DATA_CAN_SUBMIT = "canSubmit";
    public static final String DATA_STALE = "stale";
    public static final String DATA_STALE_REASON = "staleReason";
    public static final String DATA_REVISION = "revision";
    public static final String DATA_SHORTAGE = "shortage";
    public static final String DATA_CAUSE = "cause";
    public static final String DATA_CODE = "code";
    public static final String DATA_STAGE_COUNT = "stageCount";
    public static final String DATA_TASK_ID = "taskId";
    public static final String DATA_ORDER_ID = "orderId";
    public static final String DATA_ACCEPTED_PLAN_ID = "acceptedPlanId";
    public static final String DATA_IDEMPOTENT = "idempotent";

    public static final String REASON_READY = "ready";
    public static final String REASON_MATERIAL_SHORTAGE = "material_shortage";
    public static final String REASON_NO_STATION = "no_station";
    public static final String REASON_UNKNOWN_STOCK = "unknown_stock";
    public static final String REASON_UNKNOWN_WORLD = "unknown_world";
    public static final String REASON_NO_RECIPE = "no_recipe";
    public static final String REASON_BUDGET = "budget_exhausted";
    public static final String REASON_UNSUPPORTED = "unsupported";
    public static final String REASON_STALE = "stale";
    public static final String REASON_INTAKE_UNAVAILABLE = "intake_unavailable";
    public static final String REASON_CANCELLED = "cancelled";

    public static final String MSG_PREFIX = "rts.automation.step1.plan.";
    public static final String MSG_NO_SESSION = MSG_PREFIX + "no_session";
    public static final String MSG_INTAKE_UNAVAILABLE = MSG_PREFIX + "intake_unavailable";
    public static final String MSG_UNKNOWN_RECIPE = MSG_PREFIX + "unknown_recipe";
    public static final String MSG_PREVIEW_READY = MSG_PREFIX + "preview_ready";
    public static final String MSG_PREVIEW_NOT_READY = MSG_PREFIX + "preview_not_ready";
    public static final String MSG_PREVIEW_UNKNOWN_STOCK = MSG_PREFIX + "preview_unknown_stock";
    public static final String MSG_PREVIEW_UNKNOWN_WORLD = MSG_PREFIX + "preview_unknown_world";
    public static final String MSG_PREVIEW_STALE = MSG_PREFIX + "preview_stale";
    public static final String MSG_PREVIEW_MISSING = MSG_PREFIX + "preview_missing";
    public static final String MSG_PREVIEW_NOT_READY_ORDER = MSG_PREFIX + "preview_not_ready_order";
    public static final String MSG_ORDER_CONFLICT = MSG_PREFIX + "order_conflict";
    public static final String MSG_ORDER_ACCEPTED = MSG_PREFIX + "order_accepted";
    public static final String MSG_ORDER_REJECTED = MSG_PREFIX + "order_rejected";
    public static final String MSG_INDEX_UNAVAILABLE = MSG_PREFIX + "index_unavailable";
    public static final String MSG_CONFIRM_REQUIRED = MSG_PREFIX + "confirm_required";

    public static final String CODE_INVALID_ARGS = CommandCodes.RTS_CORE_013;
    public static final String CODE_CONFLICT = CommandCodes.RTS_CORE_014;
    public static final String CODE_NOT_READY = CommandCodes.RTS_CMD_002;
    public static final String CODE_NO_RECIPE = "RTS-PLAN-003";
    public static final String CODE_UNSUPPORTED = PlanCoreDiagnostics.UNSUPPORTED;
    public static final String CODE_STALE = PlanCoreDiagnostics.STALE_PLAN;
    public static final String CODE_STOCK_UNKNOWN = PlanCoreDiagnostics.STOCK_UNKNOWN;
    public static final String CODE_MATERIAL_SHORTAGE = "RTS-PLAN-007";
    public static final String CODE_NO_MACHINE = "RTS-PLAN-004";
    public static final String CODE_MISSING_CAPABILITY = "RTS-PLAN-005";
    public static final String CODE_BUDGET_EXHAUSTED = PlanCoreDiagnostics.BUDGET_EXHAUSTED;

    public static final String INTAKE_TASK_KIND = "step1.craft_order";

    private RecipePlanCodes() {
    }
}
