package com.gtnhrts.rts.addons.crops.driver;

import com.gtnhrts.rts.api.core.TaskKind;
import java.util.Set;

/** Frozen P124 task kind/title/parameter keys; driver is only registered while optional crops is enabled. */
public final class CropTaskKinds {
    public static final String KIND_ID = "crops.run";
    public static final TaskKind TASK_KIND = TaskKind.of(KIND_ID);
    public static final String TITLE_KEY = "rts.crops.task.run";
    public static final String KEY_MODE = "mode";
    public static final String KEY_TARGET_SPECIES = "targetSpecies";
    public static final String KEY_TARGET_COUNT = "targetCount";
    public static final String KEY_TARGET_STATS = "targetStats";
    public static final String KEY_FIELD_IDS = "fieldIds";
    public static final String KEY_MAX_ROUNDS = "maxRounds";
    public static final String KEY_KEEP_LAST_PARENTS = "keepLastParents";
    public static final String KEY_MAX_REPLANS = "maxReplans";
    public static final String KEY_PLAN_ID = "planId";
    public static final Set<String> PARAM_KEYS = Set.of(KEY_MODE, KEY_TARGET_SPECIES, KEY_TARGET_COUNT,
            KEY_TARGET_STATS, KEY_FIELD_IDS, KEY_MAX_ROUNDS, KEY_KEEP_LAST_PARENTS, KEY_MAX_REPLANS, KEY_PLAN_ID);
    public static final boolean DEFAULT_ENABLED = false;

    private CropTaskKinds() {
    }
}
