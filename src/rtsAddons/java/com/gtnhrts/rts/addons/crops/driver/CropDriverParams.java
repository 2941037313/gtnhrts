package com.gtnhrts.rts.addons.crops.driver;

import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.addons.crops.model.CropSpeciesId;
import com.gtnhrts.rts.addons.crops.model.CropStats;
import com.gtnhrts.rts.addons.crops.plan.CropGoal;
import com.gtnhrts.rts.addons.crops.plan.CropPlanMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Strict P124 task parameters; no unknown/default fields and no change of a running task's goal. */
public record CropDriverParams(CropPlanMode mode, CropSpeciesId targetSpecies, int targetCount,
        CropStats targetStats, List<String> fieldIds, int maxRounds, boolean keepLastParents, int maxReplans,
        String planId) {
    private static final int MAX_FIELDS = 64;
    private static final int MAX_ROUNDS = 4096;

    public CropDriverParams {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(targetSpecies, "targetSpecies");
        Objects.requireNonNull(targetStats, "targetStats");
        Objects.requireNonNull(fieldIds, "fieldIds");
        Objects.requireNonNull(planId, "planId");
        if (targetCount < 1 || targetCount > 1_000_000) throw new IllegalArgumentException("targetCount out of range");
        if (fieldIds.isEmpty() || fieldIds.size() > MAX_FIELDS || fieldIds.stream().anyMatch(
                id -> id == null || id.isBlank() || id.length() > 128) || new LinkedHashSet<>(fieldIds).size()
                != fieldIds.size()) {
            throw new IllegalArgumentException("fieldIds must be distinct non-blank bounded ids");
        }
        if (maxRounds < 1 || maxRounds > MAX_ROUNDS) throw new IllegalArgumentException("maxRounds out of range");
        if (maxReplans < 0 || maxReplans > 1000) throw new IllegalArgumentException("maxReplans out of range");
        if (planId.isBlank() || planId.length() > 128 || !planId.matches("[A-Za-z0-9_.:/-]+")) {
            throw new IllegalArgumentException("invalid planId");
        }
        fieldIds = List.copyOf(fieldIds);
    }

    public static CropDriverParams decode(TaskSpec spec) {
        Objects.requireNonNull(spec, "spec");
        if (!CropTaskKinds.KIND_ID.equals(spec.kind().id())) throw new IllegalArgumentException("task kind");
        return decode(spec.params());
    }

    public static CropDriverParams decode(Map<String, String> params) {
        Objects.requireNonNull(params, "params");
        if (!params.keySet().equals(CropTaskKinds.PARAM_KEYS)) {
            throw new IllegalArgumentException("params must contain exactly the ten P124 keys");
        }
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isBlank()
                    || !entry.getValue().equals(entry.getValue().strip())) {
                throw new IllegalArgumentException("invalid parameter value");
            }
        }
        CropPlanMode mode = CropPlanMode.valueOf(params.get(CropTaskKinds.KEY_MODE));
        CropSpeciesId species = CropSpeciesId.parse(params.get(CropTaskKinds.KEY_TARGET_SPECIES));
        int count = integer(params.get(CropTaskKinds.KEY_TARGET_COUNT), 1, 1_000_000);
        CropStats stats = stats(params.get(CropTaskKinds.KEY_TARGET_STATS));
        List<String> fields = new ArrayList<>();
        for (String field : params.get(CropTaskKinds.KEY_FIELD_IDS).split(",", -1)) fields.add(field);
        int maxRounds = integer(params.get(CropTaskKinds.KEY_MAX_ROUNDS), 1, MAX_ROUNDS);
        boolean keep = bool(params.get(CropTaskKinds.KEY_KEEP_LAST_PARENTS));
        int maxReplans = integer(params.get(CropTaskKinds.KEY_MAX_REPLANS), 0, 1000);
        String planId = params.get(CropTaskKinds.KEY_PLAN_ID);
        return new CropDriverParams(mode, species, count, stats, fields, maxRounds, keep, maxReplans, planId);
    }

    public CropGoal goal() {
        return CropGoal.of(targetSpecies, mode, targetCount, targetStats);
    }

    public Map<String, String> toParams() {
        LinkedHashMap<String, String> params = new LinkedHashMap<>();
        params.put(CropTaskKinds.KEY_MODE, mode.name());
        params.put(CropTaskKinds.KEY_TARGET_SPECIES, targetSpecies.canonical());
        params.put(CropTaskKinds.KEY_TARGET_COUNT, Integer.toString(targetCount));
        params.put(CropTaskKinds.KEY_TARGET_STATS, targetStats.growth() + "," + targetStats.gain() + ","
                + targetStats.resistance());
        params.put(CropTaskKinds.KEY_FIELD_IDS, String.join(",", fieldIds));
        params.put(CropTaskKinds.KEY_MAX_ROUNDS, Integer.toString(maxRounds));
        params.put(CropTaskKinds.KEY_KEEP_LAST_PARENTS, Boolean.toString(keepLastParents));
        params.put(CropTaskKinds.KEY_MAX_REPLANS, Integer.toString(maxReplans));
        params.put(CropTaskKinds.KEY_PLAN_ID, planId);
        return Map.copyOf(params);
    }

    public Set<String> fieldIdSet() {
        return Set.copyOf(fieldIds);
    }

    private static CropStats stats(String raw) {
        String[] parts = raw.split(",", -1);
        if (parts.length != 3) throw new IllegalArgumentException("targetStats must be growth,gain,resistance");
        return CropStats.of(integer(parts[0], 0, 31), integer(parts[1], 0, 31), integer(parts[2], 0, 31));
    }

    private static int integer(String raw, int min, int max) {
        if (raw == null || !raw.matches("0|[1-9][0-9]{0,8}")) throw new IllegalArgumentException("integer");
        int value = Integer.parseInt(raw);
        if (value < min || value > max) throw new IllegalArgumentException("integer out of range");
        return value;
    }

    private static boolean bool(String raw) {
        if ("true".equals(raw)) return true;
        if ("false".equals(raw)) return false;
        throw new IllegalArgumentException("boolean must be true or false");
    }
}
