package com.gtnhrts.rts.archcore.blueprint.model;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.BlueprintLimits;
import com.gtnhrts.rts.api.blueprint.BlueprintMeta;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Severity;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Structural/limit/privacy/typed-field validator; never mutates or drops blueprint content. */
public final class BlueprintValidator {
    private BlueprintValidator() { }
    public static List<BlueprintIssue> validate(Blueprint blueprint) { return validate(blueprint, BlueprintLimitsSupport.standard()); }
    public static List<BlueprintIssue> validate(Blueprint blueprint, BlueprintLimits limits) {
        Objects.requireNonNull(blueprint, "blueprint"); Objects.requireNonNull(limits, "limits");
        LinkedHashSet<BlueprintIssue> out = new LinkedHashSet<>(blueprint.issues());
        BlueprintMeta meta = blueprint.meta(); GridPos size = blueprint.size();
        if (meta.cellCount() != blueprint.cells().size()) add(out, BlueprintIssues.blocker(BlueprintIssues.MODEL_CORRUPT, null, "meta.cellCount mismatch"));
        if (blueprint.blueprintId().isEmpty()) add(out, BlueprintIssues.blocker(BlueprintIssues.MODEL_CORRUPT, null, "blueprintId must not be empty"));
        if (meta.sourceHash().isEmpty()) add(out, BlueprintIssues.blocker(BlueprintIssues.MODEL_CORRUPT, null, "sourceHash must not be empty"));
        BlueprintVersion.Check version = BlueprintVersion.classify(meta.format(), meta.formatVersion());
        if (version.code() != null) add(out, BlueprintIssues.blocker(version.code(), null, "format/version not readable: " + meta.format() + "/" + meta.formatVersion()));
        for (BlueprintIssue issue : BlueprintLimitsSupport.dimensionIssues(size, limits)) add(out, issue);
        if (blueprint.cells().size() > limits.maxCells()) add(out, BlueprintIssues.blocker(BlueprintIssues.LIMIT_EXCEEDED, null, "cell count exceeds maxCells"));
        for (Map.Entry<GridPos, BlueprintCell> e : blueprint.cells().entrySet()) {
            GridPos key = e.getKey(); BlueprintCell cell = e.getValue();
            if (!key.equals(cell.local())) add(out, BlueprintIssues.blocker(BlueprintIssues.MODEL_CORRUPT, cell.local(), "cells key differs from cell.local"));
            GridPos at = cell.local();
            if (size.x() > 0 && size.y() > 0 && size.z() > 0 && !AnchorResolver.inBounds(size, at))
                add(out, BlueprintIssues.blocker(BlueprintIssues.BOUNDS_INVALID, at, "cell local out of bounds"));
            addAll(out, BlueprintRoles.validate(cell.roles(), at));
            for (String k : new TreeMap<>(cell.props()).keySet()) {
                if (BlueprintKeys.isForbidden(k)) continue;
                if (!BlueprintKeys.isAllowedProp(k)) add(out, BlueprintIssues.blocker(BlueprintIssues.UNSUPPORTED_STATE, at, "props key not allowed: " + k));
            }
            for (String k : new TreeMap<>(cell.config()).keySet()) {
                if (BlueprintKeys.isForbidden(k)) continue;
                if (!BlueprintKeys.isConfig(k) && !BlueprintKeys.isNonGeometric(k)) add(out, BlueprintIssues.blocker(BlueprintIssues.UNSUPPORTED_STATE, at, "config key not allowed: " + k));
            }
            for (Map.Entry<String, String> field : new TreeMap<>(cell.beFields()).entrySet()) {
                String k = field.getKey(); if (BlueprintKeys.isForbidden(k)) continue;
                if (!BlueprintKeys.isAllowedBeField(k)) { add(out, BlueprintIssues.blocker(BlueprintIssues.UNSUPPORTED_STATE, at, "beFields key not allowed: " + k)); continue; }
                String code = BeFieldCodec.validationCode(field.getValue(), limits.maxNbtDepth());
                if (code != null) add(out, BlueprintIssues.blocker(code, at, "invalid typed beFields value: " + k));
            }
        }
        addAll(out, BlueprintPrivacy.assertClean(blueprint));
        addAll(out, AnchorResolver.validate(blueprint));
        int computedMissing = 0; LinkedHashSet<GridPos> missingLocals = new LinkedHashSet<>();
        for (BlueprintIssue issue : blueprint.issues()) {
            if (!BlueprintIssues.BLOCK_MISSING.equals(issue.code())) continue;
            if (issue.severity() != Severity.WARNING) add(out, BlueprintIssues.blocker(BlueprintIssues.MODEL_CORRUPT, issue.local().orElse(null), "RTS-BLD-011 must be WARNING"));
            if (issue.local().isPresent() && blueprint.cells().containsKey(issue.local().get())) missingLocals.add(issue.local().get());
        }
        computedMissing = missingLocals.size();
        if (meta.missingCount() != computedMissing) add(out, BlueprintIssues.blocker(BlueprintIssues.MODEL_CORRUPT, null, "meta.missingCount mismatch"));
        return List.copyOf(out);
    }
    private static void add(LinkedHashSet<BlueprintIssue> set, BlueprintIssue issue) { set.add(issue); }
    private static void addAll(LinkedHashSet<BlueprintIssue> set, List<BlueprintIssue> issues) { set.addAll(issues); }
    public static List<BlueprintIssue> blocking(Blueprint blueprint) { return BlueprintIssues.onlyBlocking(validate(blueprint)); }
    public static List<BlueprintIssue> blocking(Blueprint blueprint, BlueprintLimits limits) { return BlueprintIssues.onlyBlocking(validate(blueprint, limits)); }
    public static int missingCount(Iterable<BlueprintIssue> issues, java.util.Set<GridPos> cells) {
        LinkedHashSet<GridPos> locals = new LinkedHashSet<>();
        for (BlueprintIssue i : issues) if (BlueprintIssues.BLOCK_MISSING.equals(i.code()) && i.local().isPresent() && cells.contains(i.local().get())) locals.add(i.local().get());
        return locals.size();
    }
}
