package com.gtnhrts.rts.automation.step1.order;

/** Shared stable names, codes and limits for the step-1 craft order queue and driver. */
public final class OrderCodes {

    /** Task kind consumed by {@link CraftOrderDriver} and created by the order intake. */
    public static final String TASK_KIND_ID = "step1.craft_order";

    /** Task title key shown by the tasks pages. */
    public static final String TITLE_KEY = "rts.automation.step1.order.title";

    /** Queueable craft order quantity range (number of crafts / batches). */
    public static final int MIN_QUANTITY = 1;
    public static final int MAX_QUANTITY = 16;

    /** Maximum number of storage-fetch rounds tried for one material set before failing. */
    public static final int MAX_FETCH_ROUNDS = 2;

    /** Timeout for one {@code automation.fetch} instruction (open window + transfers). */
    public static final int FETCH_TIMEOUT_TICKS = 600;

    // Task param keys. All values are short strings; empty optional values are omitted.
    public static final String PARAM_RECIPE_ID = "recipeId";
    public static final String PARAM_GOAL_KEY = "goalKey";
    public static final String PARAM_QUANTITY = "quantity";
    public static final String PARAM_STATION_ID = "stationId";
    public static final String PARAM_STORAGE_ID = "storageId";
    public static final String PARAM_PLAN_ID = "planId";

    // Stable step-1 order failure codes (TaskFailure format RTS-<AREA>-<NNN>).
    public static final String CODE_INVALID_ORDER = "RTS-STEP1-001";
    public static final String CODE_RECIPE_UNKNOWN = "RTS-STEP1-002";
    public static final String CODE_LAYOUT_UNAVAILABLE = "RTS-STEP1-003";
    public static final String CODE_UNSUPPORTED_RECIPE = "RTS-STEP1-004";
    public static final String CODE_STATION_UNAVAILABLE = "RTS-STEP1-005";
    public static final String CODE_STATION_UNREACHABLE = "RTS-STEP1-006";
    public static final String CODE_STOCK_UNKNOWN = "RTS-STEP1-007";
    public static final String CODE_INSUFFICIENT_MATERIALS = "RTS-STEP1-008";
    public static final String CODE_SOURCE_UNAVAILABLE = "RTS-STEP1-009";
    public static final String CODE_FETCH_FAILED = "RTS-STEP1-010";
    public static final String CODE_NAV_UNAVAILABLE = "RTS-STEP1-011";
    public static final String CODE_NAV_FAILED = "RTS-STEP1-012";
    public static final String CODE_WINDOW_OPEN_FAILED = "RTS-STEP1-013";
    public static final String CODE_WINDOW_LAYOUT = "RTS-STEP1-014";
    public static final String CODE_SCENE_NOT_EMPTY = "RTS-STEP1-015";
    public static final String CODE_CLICK_NOT_ACCEPTED = "RTS-STEP1-016";
    public static final String CODE_READBACK_MISMATCH = "RTS-STEP1-017";
    public static final String CODE_INVENTORY_FULL = "RTS-STEP1-018";
    public static final String CODE_CLOSE_FAILED = "RTS-STEP1-019";
    public static final String CODE_CONTEXT_LOST = "RTS-STEP1-020";
    public static final String CODE_NO_SCENE = "RTS-STEP1-021";

    // Action / intake rejection codes.
    public static final String CODE_TASK_NOT_FOUND = "RTS-STEP1-030";
    public static final String CODE_BAD_STATE = "RTS-STEP1-031";
    public static final String CODE_RECOVERING_BLOCKS = "RTS-STEP1-032";
    public static final String CODE_SCENE_PARKED = "RTS-STEP1-033";
    public static final String CODE_QUANTITY = "RTS-STEP1-034";
    public static final String CODE_NOT_AVAILABLE = "RTS-STEP1-035";
    public static final String CODE_INTAKE_RECOVERING = "RTS-STEP1-040";

    // Message keys in automation.step1.lang.
    public static final String MSG_PREFIX = "rts.automation.step1.";
    public static final String MSG_INVALID = MSG_PREFIX + "order.invalid";
    public static final String MSG_RECIPE_UNKNOWN = MSG_PREFIX + "order.recipe_unknown";
    public static final String MSG_LAYOUT_UNAVAILABLE = MSG_PREFIX + "order.layout_unavailable";
    public static final String MSG_UNSUPPORTED_RECIPE = MSG_PREFIX + "order.unsupported_recipe";
    public static final String MSG_STATION_UNAVAILABLE = MSG_PREFIX + "order.station_unavailable";
    public static final String MSG_STATION_UNREACHABLE = MSG_PREFIX + "order.station_unreachable";
    public static final String MSG_STOCK_UNKNOWN = MSG_PREFIX + "order.stock_unknown";
    public static final String MSG_INSUFFICIENT_MATERIALS = MSG_PREFIX + "order.insufficient_materials";
    public static final String MSG_SOURCE_UNAVAILABLE = MSG_PREFIX + "order.source_unavailable";
    public static final String MSG_FETCH_FAILED = MSG_PREFIX + "order.fetch_failed";
    public static final String MSG_NAV_UNAVAILABLE = MSG_PREFIX + "order.nav_unavailable";
    public static final String MSG_NAV_FAILED = MSG_PREFIX + "order.nav_failed";
    public static final String MSG_WINDOW_OPEN_FAILED = MSG_PREFIX + "order.window_open_failed";
    public static final String MSG_WINDOW_LAYOUT = MSG_PREFIX + "order.window_layout";
    public static final String MSG_SCENE_NOT_EMPTY = MSG_PREFIX + "order.scene_not_empty";
    public static final String MSG_CLICK_NOT_ACCEPTED = MSG_PREFIX + "order.click_not_accepted";
    public static final String MSG_READBACK_MISMATCH = MSG_PREFIX + "order.readback_mismatch";
    public static final String MSG_INVENTORY_FULL = MSG_PREFIX + "order.inventory_full";
    public static final String MSG_CLOSE_FAILED = MSG_PREFIX + "order.close_failed";
    public static final String MSG_CONTEXT_LOST = MSG_PREFIX + "order.context_lost";
    public static final String MSG_NO_SCENE = MSG_PREFIX + "order.no_scene";
    public static final String MSG_RECOVERING_BLOCKS = MSG_PREFIX + "order.recovering_blocks";
    public static final String MSG_QUANTITY = MSG_PREFIX + "order.quantity_out_of_range";
    public static final String MSG_NOT_FOUND = MSG_PREFIX + "order.not_found";
    public static final String MSG_BAD_STATE = MSG_PREFIX + "order.bad_state";
    public static final String MSG_SCENE_PARKED = MSG_PREFIX + "order.scene_parked";
    public static final String MSG_NOT_AVAILABLE = MSG_PREFIX + "order.not_available";
    public static final String MSG_INTAKE_RECOVERING = MSG_PREFIX + "order.intake_recovering";
    public static final String MSG_OK = MSG_PREFIX + "order.accepted";
    public static final String MSG_PAUSE_REQUESTED = MSG_PREFIX + "order.pause_requested";
    public static final String MSG_RESUME_REQUESTED = MSG_PREFIX + "order.resume_requested";
    public static final String MSG_CANCEL_REQUESTED = MSG_PREFIX + "order.cancel_requested";

    // Progress detail keys.
    public static final String DETAIL_INIT = MSG_PREFIX + "progress.init";
    public static final String DETAIL_FETCH = MSG_PREFIX + "progress.fetch";
    public static final String DETAIL_MOVE = MSG_PREFIX + "progress.move";
    public static final String DETAIL_OPEN = MSG_PREFIX + "progress.open";
    public static final String DETAIL_PLACE = MSG_PREFIX + "progress.place";
    public static final String DETAIL_CRAFT = MSG_PREFIX + "progress.craft";
    public static final String DETAIL_CLOSE = MSG_PREFIX + "progress.close";
    public static final String DETAIL_PAUSED = MSG_PREFIX + "progress.paused";
    public static final String DETAIL_DONE = MSG_PREFIX + "progress.done";

    // Workbench constants shared with W1a.
    public static final String CRAFTING_TABLE_TYPE = "vanilla.crafting_table";
    public static final int CRAFTING_TABLE_SLOTS = 46;
    public static final int RESULT_SLOT = 0;
    public static final int GRID_SLOT_FIRST = 1;
    public static final int GRID_SLOT_LAST = 9;
    public static final int PLAYER_SLOT_FIRST = 10;
    public static final int PLAYER_SLOT_LAST = 45;

    private OrderCodes() {
    }
}
