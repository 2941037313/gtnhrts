package com.gtnhrts.ui.core.settings;

import java.util.Locale;

/** Stable keys for the in-game, overhead and Forge settings views. */
public enum SettingsId {
    THEME(SettingsSectionId.DISPLAY, SettingsRowKind.CHOICE),
    UI_SCALE(SettingsSectionId.DISPLAY, SettingsRowKind.STEP_VALUE, true),
    DENSITY(SettingsSectionId.DISPLAY, SettingsRowKind.CHOICE, true),
    PANEL_WIDTH(SettingsSectionId.DISPLAY, SettingsRowKind.SENSITIVITY),
    LAYOUT_LOCK(SettingsSectionId.DISPLAY, SettingsRowKind.HINT_TOGGLE, true),
    COMBINED_TERMINAL(SettingsSectionId.DISPLAY, SettingsRowKind.CHOICE, true),
    NEI_SIDEBARS(SettingsSectionId.DISPLAY, SettingsRowKind.SIMPLE_TOGGLE),
    BUILDER_NEI(SettingsSectionId.DISPLAY, SettingsRowKind.SIMPLE_TOGGLE),
    UI_ANIMATIONS(SettingsSectionId.DISPLAY, SettingsRowKind.HINT_TOGGLE, true),
    RENDER_PATH(SettingsSectionId.ANIMATION, SettingsRowKind.SIMPLE_TOGGLE),
    ACCESS_OVERLAY(SettingsSectionId.ANIMATION, SettingsRowKind.HINT_TOGGLE, true),
    PLAYER_STATUS_OVERLAY(SettingsSectionId.ANIMATION, SettingsRowKind.HINT_TOGGLE, true),
    INVENTORY_BUTTON(SettingsSectionId.ANIMATION, SettingsRowKind.HINT_TOGGLE, true),
    PUZZLE_HINTS(SettingsSectionId.ANIMATION, SettingsRowKind.HINT_TOGGLE, true),
    PREVIEW_MODE(SettingsSectionId.ANIMATION, SettingsRowKind.CHOICE),
    EFFECT_MODE(SettingsSectionId.ANIMATION, SettingsRowKind.CHOICE, true),
    RANGE_DESTROY_SKELETON(SettingsSectionId.ANIMATION, SettingsRowKind.HINT_TOGGLE, true),
    SHOW_HUD(SettingsSectionId.HUD, SettingsRowKind.SIMPLE_TOGGLE),
    HUD_STYLE(SettingsSectionId.HUD, SettingsRowKind.CHOICE),
    HUD_ROTATE(SettingsSectionId.HUD, SettingsRowKind.SIMPLE_TOGGLE),
    HUD_FPS(SettingsSectionId.HUD, SettingsRowKind.SIMPLE_TOGGLE),
    HUD_PING(SettingsSectionId.HUD, SettingsRowKind.SIMPLE_TOGGLE),
    HUD_CLOCK(SettingsSectionId.HUD, SettingsRowKind.SIMPLE_TOGGLE),
    SHOW_STORAGE_READY_POPUP(SettingsSectionId.HUD, SettingsRowKind.SIMPLE_TOGGLE),
    SHOW_WORKFLOW_PANEL(SettingsSectionId.HUD, SettingsRowKind.HINT_TOGGLE, true),
    HUD_PREVIEW(SettingsSectionId.HUD, SettingsRowKind.ACTION),
    PATTERN_POLICY(SettingsSectionId.CRAFT, SettingsRowKind.CHOICE, true),
    PREFERRED_FLUID_CONTAINER(SettingsSectionId.CRAFT, SettingsRowKind.ACTION, true),
    BACKPACKS(SettingsSectionId.CRAFT, SettingsRowKind.ACTION, true),
    PRODUCTION_RECORDER(SettingsSectionId.CRAFT, SettingsRowKind.HINT_TOGGLE, true),
    DURABILITY(SettingsSectionId.CRAFT, SettingsRowKind.STEP_VALUE, true),
    MATERIALS(SettingsSectionId.CRAFT, SettingsRowKind.ACTION, true),
    SPRINT(SettingsSectionId.MOVEMENT, SettingsRowKind.SIMPLE_TOGGLE),
    MOVEMENT_STRATEGY(SettingsSectionId.MOVEMENT, SettingsRowKind.CHOICE, true),
    FLIGHT_SAFETY(SettingsSectionId.MOVEMENT, SettingsRowKind.CHOICE, true),
    NO_FLY_ZONES(SettingsSectionId.MOVEMENT, SettingsRowKind.ACTION, true),
    AUTO_CAMERA(SettingsSectionId.MOVEMENT, SettingsRowKind.HINT_TOGGLE, true),
    PATH_BREAK(SettingsSectionId.MOVEMENT, SettingsRowKind.HINT_TOGGLE, true),
    PATH_PLACE(SettingsSectionId.MOVEMENT, SettingsRowKind.SIMPLE_TOGGLE),
    KEEP_MINING(SettingsSectionId.MOVEMENT, SettingsRowKind.HINT_TOGGLE, true),
    AUTO_SLEEP(SettingsSectionId.MOVEMENT, SettingsRowKind.HINT_TOGGLE, true),
    FREE_LOOK(SettingsSectionId.MOVEMENT, SettingsRowKind.HINT_TOGGLE, true),
    PAN_DRAG_SENSITIVITY(SettingsSectionId.CONTROLS, SettingsRowKind.SENSITIVITY),
    ROTATE_VIEW_SENSITIVITY(SettingsSectionId.CONTROLS, SettingsRowKind.SENSITIVITY),
    KEYBOARD_MOVE_SENSITIVITY(SettingsSectionId.CONTROLS, SettingsRowKind.SENSITIVITY),
    WHEEL_ZOOM_SENSITIVITY(SettingsSectionId.CONTROLS, SettingsRowKind.SENSITIVITY),
    INVERT_PAN_X(SettingsSectionId.CONTROLS, SettingsRowKind.SIMPLE_TOGGLE),
    INVERT_PAN_Y(SettingsSectionId.CONTROLS, SettingsRowKind.SIMPLE_TOGGLE),
    START_CAMERA_AT_HEAD(SettingsSectionId.CONTROLS, SettingsRowKind.SIMPLE_TOGGLE),
    SMOOTH_CAMERA(SettingsSectionId.CONTROLS, SettingsRowKind.HINT_TOGGLE, true),
    KEYBOARD_BATCH_CONFIRM(SettingsSectionId.CONTROLS, SettingsRowKind.HINT_TOGGLE, true),
    DAMAGE_AUTO_RETURN(SettingsSectionId.CONTROLS, SettingsRowKind.SIMPLE_TOGGLE),
    TOOL_PROTECTION(SettingsSectionId.CONTROLS, SettingsRowKind.SIMPLE_TOGGLE),
    ONLY_LISTED_STORAGE(SettingsSectionId.HELPERS, SettingsRowKind.HINT_TOGGLE, true),
    CONTAINER_OVERLAY(SettingsSectionId.HELPERS, SettingsRowKind.HINT_TOGGLE, true),
    RETURN_BORROWED_TOOLS(SettingsSectionId.HELPERS, SettingsRowKind.HINT_TOGGLE, true),
    TOOL_RETURN_LIST(SettingsSectionId.HELPERS, SettingsRowKind.ACTION, true),
    STORE_BYPRODUCTS(SettingsSectionId.HELPERS, SettingsRowKind.HINT_TOGGLE, true),
    SORT_AFTER_CRAFTING(SettingsSectionId.HELPERS, SettingsRowKind.HINT_TOGGLE, true),
    AUTO_STORE(SettingsSectionId.HELPERS, SettingsRowKind.HINT_TOGGLE, true),
    SHIFT_IMPORT(SettingsSectionId.HELPERS, SettingsRowKind.HINT_TOGGLE, true),
    STORAGE_AUTO_REFRESH(SettingsSectionId.HELPERS, SettingsRowKind.HINT_TOGGLE, true),
    STORAGE_REFRESH_QUIET(SettingsSectionId.HELPERS, SettingsRowKind.HINT_TOGGLE, true),
    BD_NETWORK(SettingsSectionId.HELPERS, SettingsRowKind.HINT_TOGGLE, true),
    PLACED_RECOVERY(SettingsSectionId.HELPERS, SettingsRowKind.HINT_TOGGLE, true),
    RTS_SOUNDS(SettingsSectionId.SOUND, SettingsRowKind.SIMPLE_TOGGLE),
    PLACEMENT_SOUNDS(SettingsSectionId.SOUND, SettingsRowKind.SIMPLE_TOGGLE),
    BREAK_SOUNDS(SettingsSectionId.SOUND, SettingsRowKind.SIMPLE_TOGGLE),
    DAMAGE_SOUND(SettingsSectionId.SOUND, SettingsRowKind.SIMPLE_TOGGLE),
    BLOCK_SOUNDS_PER_TICK(SettingsSectionId.SOUND, SettingsRowKind.STEP_VALUE, true),
    MAIN_KEYS(SettingsSectionId.KEYS, SettingsRowKind.ACTION),
    BUILD_KEYS(SettingsSectionId.KEYS, SettingsRowKind.ACTION),
    CONTROLS_LINK(SettingsSectionId.KEYS, SettingsRowKind.ACTION),
    AI_ENABLED(SettingsSectionId.AI, SettingsRowKind.SIMPLE_TOGGLE),
    AI_PRESET(SettingsSectionId.AI, SettingsRowKind.ACTION, true),
    AI_URL(SettingsSectionId.AI, SettingsRowKind.ACTION),
    AI_KEY(SettingsSectionId.AI, SettingsRowKind.ACTION, true),
    AI_MODEL(SettingsSectionId.AI, SettingsRowKind.ACTION),
    AI_ROUNDS(SettingsSectionId.AI, SettingsRowKind.STEP_VALUE),
    AI_PROMPT(SettingsSectionId.AI, SettingsRowKind.ACTION),
    LOCAL_SERVER(SettingsSectionId.AI, SettingsRowKind.HINT_TOGGLE, true),
    LOCAL_MCP(SettingsSectionId.AI, SettingsRowKind.ACTION),
    LOCAL_PORT(SettingsSectionId.AI, SettingsRowKind.ACTION),
    LOCAL_TOKEN(SettingsSectionId.AI, SettingsRowKind.ACTION),
    TEST_CONNECTION(SettingsSectionId.AI, SettingsRowKind.ACTION),
    SURVIVAL(SettingsSectionId.SERVER, SettingsRowKind.SIMPLE_TOGGLE),
    TEAM(SettingsSectionId.SERVER, SettingsRowKind.SIMPLE_TOGGLE),
    RADIUS(SettingsSectionId.SERVER, SettingsRowKind.STEP_VALUE),
    BLUEPRINTS(SettingsSectionId.SERVER, SettingsRowKind.SIMPLE_TOGGLE),
    BLUEPRINT_LIMIT(SettingsSectionId.SERVER, SettingsRowKind.STEP_VALUE),
    PLUGIN_LINK(SettingsSectionId.SERVER, SettingsRowKind.ACTION),
    MINE_WIDTH(SettingsSectionId.SERVER, SettingsRowKind.STEP_VALUE),
    MINE_HEIGHT(SettingsSectionId.SERVER, SettingsRowKind.STEP_VALUE),
    MINE_DEPTH(SettingsSectionId.SERVER, SettingsRowKind.STEP_VALUE),
    MINE_VOLUME(SettingsSectionId.SERVER, SettingsRowKind.STEP_VALUE),
    MINE_TARGETS(SettingsSectionId.SERVER, SettingsRowKind.STEP_VALUE),
    MINE_TIER(SettingsSectionId.SERVER, SettingsRowKind.CHOICE),
    DEVELOPER(SettingsSectionId.SERVER, SettingsRowKind.HINT_TOGGLE, true),
    VERSION(SettingsSectionId.ABOUT, SettingsRowKind.ACTION, true),
    LOGS(SettingsSectionId.ABOUT, SettingsRowKind.ACTION),
    CONFIG(SettingsSectionId.ABOUT, SettingsRowKind.ACTION),
    TIPS(SettingsSectionId.ABOUT, SettingsRowKind.ACTION),
    GITHUB(SettingsSectionId.ABOUT, SettingsRowKind.ACTION),
    DISCORD(SettingsSectionId.ABOUT, SettingsRowKind.ACTION),
    QQ(SettingsSectionId.ABOUT, SettingsRowKind.ACTION),
    CREDITS(SettingsSectionId.ABOUT, SettingsRowKind.ACTION),

    // Individual stored switches and legacy keys remain readable by old integrations.
    JADE_TRACK_MOUSE(SettingsSectionId.DISPLAY, SettingsRowKind.HINT_TOGGLE,
            "screen.rtsbuilding.settings.jade_panel_track_mouse", "screen.rtsbuilding.settings.jade_panel_track_mouse.hint"),
    JADE_HIDDEN(SettingsSectionId.DISPLAY, SettingsRowKind.HINT_TOGGLE,
            "screen.rtsbuilding.settings.jade_panel_hidden", "screen.rtsbuilding.settings.jade_panel_hidden.hint"),
    PLACEMENT_BLOCK_GHOST_PREVIEW(SettingsSectionId.ANIMATION, SettingsRowKind.HINT_TOGGLE,
            "screen.rtsbuilding.settings.placement_block_ghost_preview", "screen.rtsbuilding.settings.placement_block_ghost_preview.hint"),
    PLACE_BLOCK_GHOST_ANIMATION(SettingsSectionId.ANIMATION, SettingsRowKind.HINT_TOGGLE,
            "screen.rtsbuilding.settings.place_block_ghost_animation", "screen.rtsbuilding.settings.place_block_ghost_animation.hint"),
    DESTROY_BLOCK_GHOST_ANIMATION(SettingsSectionId.ANIMATION, SettingsRowKind.HINT_TOGGLE,
            "screen.rtsbuilding.settings.destroy_block_ghost_animation", "screen.rtsbuilding.settings.destroy_block_ghost_animation.hint"),
    PLACEMENT_WIREFRAME_PREVIEW(SettingsSectionId.ANIMATION, SettingsRowKind.HINT_TOGGLE,
            "screen.rtsbuilding.settings.placement_wireframe_preview", "screen.rtsbuilding.settings.placement_wireframe_preview.hint"),
    PLACE_WIREFRAME_ANIMATION(SettingsSectionId.ANIMATION, SettingsRowKind.HINT_TOGGLE,
            "screen.rtsbuilding.settings.place_wireframe_animation", "screen.rtsbuilding.settings.place_wireframe_animation.hint"),
    DESTROY_WIREFRAME_ANIMATION(SettingsSectionId.ANIMATION, SettingsRowKind.HINT_TOGGLE,
            "screen.rtsbuilding.settings.destroy_wireframe_animation", "screen.rtsbuilding.settings.destroy_wireframe_animation.hint");

    public final SettingsSectionId section;
    public final SettingsRowKind kind;
    public final String labelKey;
    public final String hintKey;

    /** 放宽世界仓储访问范围只能由玩家单独确认。 */
    public boolean supportsDefaultReset() {
        return this != ONLY_LISTED_STORAGE;
    }

    SettingsId(SettingsSectionId section, SettingsRowKind kind) {
        this(section, kind, false);
    }

    SettingsId(SettingsSectionId section, SettingsRowKind kind, boolean hint) {
        this.section = section;
        this.kind = kind;
        this.labelKey = "gtnhrts.settings." + name().toLowerCase(Locale.ROOT);
        this.hintKey = hint ? labelKey + ".hint" : "";
    }

    SettingsId(SettingsSectionId section, SettingsRowKind kind,
               String labelKey, String hintKey) {
        this.section = section;
        this.kind = kind;
        this.labelKey = labelKey;
        this.hintKey = hintKey;
    }
}
