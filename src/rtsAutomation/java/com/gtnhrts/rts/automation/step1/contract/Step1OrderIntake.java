package com.gtnhrts.rts.automation.step1.contract;

import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.recipe.RecipeId;

/**
 * W5 port used by W4's accepted {@code recipe.order}. Accepting creates one persistent ordered
 * crafting task (or returns the already accepted one for an idempotent retry). It never performs
 * world actions itself.
 */
public interface Step1OrderIntake {

    /**
     * @param request validated order intent; {@code planId} is the accepted plan id
     * @return acceptance with the task id; rejected results carry a stable code and message key
     */
    Result accept(Request request, long tick);

    record Request(PlanId planId, RecipeId recipeId, String goalKey, int quantity, String stationId,
            String storageId, String idempotencyKey, String origin) {
        public Request {
            if (planId == null || recipeId == null || goalKey == null || goalKey.isEmpty()) {
                throw new IllegalArgumentException("plan/recipe/goal required");
            }
            if (quantity <= 0 || quantity > 64) {
                throw new IllegalArgumentException("quantity out of range");
            }
            stationId = stationId == null ? "" : stationId;
            storageId = storageId == null ? "" : storageId;
            idempotencyKey = idempotencyKey == null ? "" : idempotencyKey;
            origin = origin == null || origin.isEmpty() ? "PLAYER_UI" : origin;
        }
    }

    record Result(boolean accepted, String taskId, String code, String messageKey, long revision) {
        public Result {
            taskId = taskId == null ? "" : taskId;
            code = code == null ? "" : code;
            messageKey = messageKey == null ? "" : messageKey;
        }

        public static Result ok(String taskId, long revision) {
            return new Result(true, taskId, "", "rts.core.command.ok", revision);
        }

        public static Result rejected(String code, String messageKey, long revision) {
            return new Result(false, "", code, messageKey, revision);
        }
    }
}
