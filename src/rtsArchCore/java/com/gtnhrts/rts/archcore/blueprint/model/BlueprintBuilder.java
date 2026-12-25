package com.gtnhrts.rts.archcore.blueprint.model;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintAnchor;
import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.BlueprintFormat;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.BlueprintLimits;
import com.gtnhrts.rts.api.blueprint.BlueprintMeta;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Pivot;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Per-instance builder: normalizes roles, generates counts/warnings/default id and validates once. */
public final class BlueprintBuilder {
    private final BlueprintLimits limits;
    private String blueprintId = "";
    private String name = "";
    private String sourceName = "";
    private BlueprintFormat format = BlueprintFormat.R2_JSON;
    private int formatVersion = BlueprintLimits.R2_BLUEPRINT_FORMAT_VERSION;
    private String sourceHash = "";
    private GridPos size = new GridPos(1, 1, 1);
    private BlueprintAnchor anchor = new BlueprintAnchor(new Pivot(new GridPos(0, 0, 0)), Optional.empty());
    private final Map<GridPos, BlueprintCell> cells = new LinkedHashMap<>();
    private final List<BlueprintIssue> issues = new ArrayList<>();
    private final List<String> declaredWarnings = new ArrayList<>();
    public BlueprintBuilder() { this(BlueprintLimitsSupport.standard()); }
    public BlueprintBuilder(BlueprintLimits limits) { this.limits = Objects.requireNonNull(limits, "limits"); }
    public BlueprintBuilder from(Blueprint blueprint) {
        Objects.requireNonNull(blueprint, "blueprint");
        this.blueprintId = blueprint.blueprintId(); this.name = blueprint.name(); BlueprintMeta m = blueprint.meta();
        this.sourceName = m.sourceName(); this.format = m.format(); this.formatVersion = m.formatVersion(); this.sourceHash = m.sourceHash();
        this.declaredWarnings.clear(); this.declaredWarnings.addAll(m.warnings()); this.size = blueprint.size(); this.anchor = blueprint.anchor();
        this.cells.clear(); for (BlueprintCell c : blueprint.cells().values()) cell(c);
        this.issues.clear(); this.issues.addAll(blueprint.issues()); return this;
    }
    public BlueprintBuilder blueprintId(String value) { this.blueprintId = value == null ? "" : value; return this; }
    public BlueprintBuilder name(String value) { this.name = value == null ? "" : value; return this; }
    public BlueprintBuilder sourceName(String value) { this.sourceName = value == null ? "" : value; return this; }
    public BlueprintBuilder format(BlueprintFormat value) { this.format = value; return this; }
    public BlueprintBuilder formatVersion(int value) { this.formatVersion = value; return this; }
    public BlueprintBuilder sourceHash(String value) { this.sourceHash = value == null ? "" : value; return this; }
    public BlueprintBuilder size(GridPos value) { this.size = Objects.requireNonNull(value, "size"); return this; }
    public BlueprintBuilder size(int x, int y, int z) { return size(new GridPos(x, y, z)); }
    public BlueprintBuilder anchor(BlueprintAnchor value) { this.anchor = Objects.requireNonNull(value, "anchor"); return this; }
    public BlueprintBuilder anchor(BlueprintAnchor value, boolean ignored) { return anchor(value); }
    public BlueprintBuilder pivot(GridPos local) { this.anchor = new BlueprintAnchor(new Pivot(Objects.requireNonNull(local)), this.anchor.controllerCell()); return this; }
    public BlueprintBuilder controllerCell(GridPos local) { this.anchor = new BlueprintAnchor(this.anchor.pivot(), Optional.ofNullable(local)); return this; }
    public BlueprintBuilder cell(BlueprintCell cell) {
        Objects.requireNonNull(cell, "cell");
        BlueprintCell normalized = new BlueprintCell(cell.local(), cell.blockId(), cell.meta(), cell.props(), cell.config(), cell.beFields(), BlueprintRoles.normalize(cell.roles()));
        cells.put(normalized.local(), normalized); return this;
    }
    public BlueprintBuilder cells(Collection<BlueprintCell> values) { if (values != null) for (BlueprintCell c : values) cell(c); return this; }
    public BlueprintBuilder issue(BlueprintIssue issue) { if (issue != null) issues.add(issue); return this; }
    public BlueprintBuilder declaredWarnings(Collection<String> values) { declaredWarnings.clear(); if (values != null) for (String s : values) if (s != null) declaredWarnings.add(s); return this; }
    public BlueprintLimits limits() { return limits; }
    public Blueprint build() {
        LinkedHashSet<GridPos> locals = new LinkedHashSet<>(cells.keySet());
        int missing = BlueprintValidator.missingCount(issues, locals);
        List<String> warningList = new ArrayList<>(declaredWarnings);
        for (BlueprintIssue i : issues) if (i.severity() == com.gtnhrts.rts.api.blueprint.Severity.WARNING && !warningList.contains(i.code())) warningList.add(i.code());
        BlueprintMeta meta = new BlueprintMeta(sourceName, format, formatVersion, sourceHash, cells.size(), missing, warningList);
        Blueprint draft = new Blueprint(blueprintId, name, meta, size, cells, anchor, issues);
        String id = blueprintId == null || blueprintId.isEmpty() ? BlueprintDigest.contentId(draft) : blueprintId;
        Blueprint identified = new Blueprint(id, name, meta, size, cells, anchor, issues);
        List<BlueprintIssue> findings = BlueprintValidator.validate(identified, limits);
        for (BlueprintIssue i : findings) if (i.severity() == com.gtnhrts.rts.api.blueprint.Severity.WARNING && !warningList.contains(i.code())) warningList.add(i.code());
        BlueprintMeta finalMeta = new BlueprintMeta(sourceName, format, formatVersion, sourceHash, cells.size(), missing, warningList);
        return new Blueprint(id, name, finalMeta, size, cells, anchor, findings);
    }
}
