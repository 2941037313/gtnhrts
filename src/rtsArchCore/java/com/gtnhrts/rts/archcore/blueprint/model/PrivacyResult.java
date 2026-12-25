package com.gtnhrts.rts.archcore.blueprint.model;

import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Whitelisted split of raw BE data into cell.props geometry, config and typed beFields plus warnings. */
public record PrivacyResult(Map<String, String> geometry, Map<String, String> config,
        Map<String, String> beFields, List<BlueprintIssue> issues) {
    public PrivacyResult {
        geometry = sorted(geometry); config = sorted(config); beFields = sorted(beFields); issues = List.copyOf(issues);
    }
    private static Map<String, String> sorted(Map<String, String> input) {
        TreeMap<String, String> tree = new TreeMap<>();
        if (input != null) for (Map.Entry<String, String> e : input.entrySet()) if (e.getKey() != null && e.getValue() != null) tree.put(e.getKey(), e.getValue());
        return Collections.unmodifiableMap(tree);
    }
    /** Geometry is the BlueprintCell.props portion. */
    public Map<String, String> props() { return geometry; }
}
