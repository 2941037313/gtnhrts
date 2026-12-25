package com.gtnhrts.rts.archcore.blueprint.model;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/** Allow-list-first privacy: forbidden roots win over any extension; unknown fields are dropped with warnings. */
public final class BlueprintPrivacy {
    private BlueprintPrivacy() { }
    public static PrivacyResult sanitize(String blockId, Map<String, String> rawBeFields) {
        return sanitize(blockId, rawBeFields, BlueprintCaptureSpec.standard());
    }
    public static PrivacyResult sanitize(String blockId, Map<String, String> rawBeFields, BlueprintCaptureSpec spec) {
        Objects.requireNonNull(spec, "spec");
        TreeMap<String, String> geometry = new TreeMap<>(), config = new TreeMap<>(), be = new TreeMap<>();
        List<BlueprintIssue> issues = new ArrayList<>();
        if (rawBeFields == null || rawBeFields.isEmpty()) return new PrivacyResult(geometry, config, be, issues);
        for (Map.Entry<String, String> entry : new TreeMap<>(rawBeFields).entrySet()) {
            String key = entry.getKey(), value = entry.getValue();
            if (key == null || value == null) { issues.add(BlueprintIssues.droppedField(null, String.valueOf(key))); continue; }
            if (spec.isForbidden(key)) { issues.add(BlueprintIssues.droppedField(null, key)); continue; }
            if (BlueprintKeys.isGeometric(key)) geometry.put(key, value);
            else if (BlueprintKeys.isConfig(key)) config.put(key, value);
            else if (spec.isAllowedField(key)) {
                Optional<String> normalized = BeFieldCodec.sanitize(value, spec.limits().maxNbtDepth());
                if (normalized.isEmpty()) issues.add(BlueprintIssues.droppedField(null, key));
                else be.put(key, normalized.get());
            } else issues.add(BlueprintIssues.droppedField(null, key));
        }
        return new PrivacyResult(geometry, config, be, issues);
    }
    /** Scans every cell map (props/config/beFields) for forbidden key paths; returns BLOCKER issues only. */
    public static List<BlueprintIssue> assertClean(Blueprint blueprint) {
        Objects.requireNonNull(blueprint, "blueprint");
        List<BlueprintIssue> out = new ArrayList<>();
        for (BlueprintCell cell : blueprint.cells().values()) {
            if (cell == null) continue;
            scan(cell.props(), cell.local(), out); scan(cell.config(), cell.local(), out); scan(cell.beFields(), cell.local(), out);
        }
        return List.copyOf(out);
    }
    private static void scan(Map<String, String> map, com.gtnhrts.rts.api.blueprint.GridPos local, List<BlueprintIssue> out) {
        if (map == null) return;
        for (String key : new TreeMap<>(map).keySet()) if (BlueprintKeys.isForbidden(key))
            out.add(BlueprintIssues.blocker(BlueprintIssues.UNSUPPORTED_STATE, local, "forbidden privacy field: " + key));
    }
}
