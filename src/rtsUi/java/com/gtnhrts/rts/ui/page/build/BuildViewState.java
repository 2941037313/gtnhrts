package com.gtnhrts.rts.ui.page.build;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** P104-draftable in-page view state only; contains no tokens, coordinates, world or inventory data. */
public final class BuildViewState {
    private BuildTabs tab = BuildTabs.BLUEPRINTS;
    private String selectedBlueprintId = "", selectedProjectionId = "", selectedPlanId = "", selectedWirePlanId = "";
    private String blueprintFilter = "", projectionFilter = "", planFilter = "";
    private boolean materialExpanded, pathExpanded, detailLayer;
    private int scroll, wireStepIndex, mmStepIndex;
    private boolean corrupted;

    public BuildViewState() {
    }

    public static BuildViewState defaultState() {
        return new BuildViewState();
    }

    public BuildViewState copy() {
        BuildViewState copy = new BuildViewState();
        copy.tab = tab;
        copy.selectedBlueprintId = selectedBlueprintId;
        copy.selectedProjectionId = selectedProjectionId;
        copy.selectedPlanId = selectedPlanId;
        copy.selectedWirePlanId = selectedWirePlanId;
        copy.blueprintFilter = blueprintFilter;
        copy.projectionFilter = projectionFilter;
        copy.planFilter = planFilter;
        copy.materialExpanded = materialExpanded;
        copy.pathExpanded = pathExpanded;
        copy.detailLayer = detailLayer;
        copy.scroll = scroll;
        copy.wireStepIndex = wireStepIndex;
        copy.mmStepIndex = mmStepIndex;
        copy.corrupted = corrupted;
        return copy;
    }

    public BuildTabs tab() { return tab; }
    public void setTab(BuildTabs value) { tab = Objects.requireNonNull(value, "tab"); wireStepIndex = Math.max(0, wireStepIndex); }
    public String selectedBlueprintId() { return selectedBlueprintId; }
    public void selectBlueprint(String id) { selectedBlueprintId = safe(id); }
    public String selectedProjectionId() { return selectedProjectionId; }
    public void selectProjection(String id) { selectedProjectionId = safe(id); }
    public String selectedPlanId() { return selectedPlanId; }
    public void selectPlan(String id) { selectedPlanId = safe(id); }
    public String selectedWirePlanId() { return selectedWirePlanId; }
    public void selectWirePlan(String id) { selectedWirePlanId = safe(id); }
    public String blueprintFilter() { return blueprintFilter; }
    public void setBlueprintFilter(String value) { blueprintFilter = safe(value); scroll = 0; }
    public String projectionFilter() { return projectionFilter; }
    public void setProjectionFilter(String value) { projectionFilter = safe(value); scroll = 0; }
    public String planFilter() { return planFilter; }
    public void setPlanFilter(String value) { planFilter = safe(value); scroll = 0; }
    public boolean materialExpanded() { return materialExpanded; }
    public void setMaterialExpanded(boolean value) { materialExpanded = value; }
    public boolean pathExpanded() { return pathExpanded; }
    public void setPathExpanded(boolean value) { pathExpanded = value; }
    public boolean detailLayer() { return detailLayer; }
    public void setDetailLayer(boolean value) { detailLayer = value; }
    public int scroll() { return scroll; }
    public void setScroll(int value) { scroll = Math.max(0, value); }
    public void scrollBy(int delta) { scroll = Math.max(0, scroll + delta); }
    public int wireStepIndex() { return wireStepIndex; }
    public void setWireStepIndex(int value) { wireStepIndex = Math.max(0, value); }
    public int mmStepIndex() { return mmStepIndex; }
    public void setMmStepIndex(int value) { mmStepIndex = Math.max(0, value); }
    public boolean corrupted() { return corrupted; }
    public void markCorrupted() { corrupted = true; }

    public String serialize() {
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        values.put("tab", tab.id);
        values.put("blueprint", selectedBlueprintId);
        values.put("projection", selectedProjectionId);
        values.put("plan", selectedPlanId);
        values.put("wire", selectedWirePlanId);
        values.put("blueprintFilter", blueprintFilter);
        values.put("projectionFilter", projectionFilter);
        values.put("planFilter", planFilter);
        values.put("materialExpanded", Boolean.toString(materialExpanded));
        values.put("pathExpanded", Boolean.toString(pathExpanded));
        values.put("detailLayer", Boolean.toString(detailLayer));
        values.put("scroll", Integer.toString(scroll));
        values.put("wireStepIndex", Integer.toString(wireStepIndex));
        values.put("mmStepIndex", Integer.toString(mmStepIndex));
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            out.append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
        }
        return out.toString();
    }

    /** Corrupt drafts fall back to default; the caller must not overwrite a corrupted draft. */
    public static BuildViewState restore(String text) {
        BuildViewState state = new BuildViewState();
        if (text == null || text.isEmpty()) return state;
        try {
            for (String line : text.split("\n", -1)) {
                if (line.isEmpty()) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) throw new IllegalArgumentException();
                String key = line.substring(0, eq);
                String value = line.substring(eq + 1);
                if (value.length() > 128 || value.indexOf('\r') >= 0) throw new IllegalArgumentException();
                switch (key) {
                    case "tab" -> state.tab = BuildTabs.parse(value);
                    case "blueprint" -> state.selectedBlueprintId = safe(value);
                    case "projection" -> state.selectedProjectionId = safe(value);
                    case "plan" -> state.selectedPlanId = safe(value);
                    case "wire" -> state.selectedWirePlanId = safe(value);
                    case "blueprintFilter" -> state.blueprintFilter = safe(value);
                    case "projectionFilter" -> state.projectionFilter = safe(value);
                    case "planFilter" -> state.planFilter = safe(value);
                    case "materialExpanded" -> state.materialExpanded = bool(value);
                    case "pathExpanded" -> state.pathExpanded = bool(value);
                    case "detailLayer" -> state.detailLayer = bool(value);
                    case "scroll" -> state.scroll = boundedInt(value);
                    case "wireStepIndex" -> state.wireStepIndex = boundedInt(value);
                    case "mmStepIndex" -> state.mmStepIndex = boundedInt(value);
                    default -> throw new IllegalArgumentException();
                }
            }
            return state;
        } catch (RuntimeException corrupt) {
            BuildViewState fallback = new BuildViewState();
            fallback.corrupted = true;
            return fallback;
        }
    }

    private static boolean bool(String value) {
        if ("true".equals(value)) return true;
        if ("false".equals(value)) return false;
        throw new IllegalArgumentException();
    }

    private static int boundedInt(String value) {
        if (!value.matches("[0-9]{1,6}")) throw new IllegalArgumentException();
        return Integer.parseInt(value);
    }

    private static String safe(String value) {
        if (value == null) return "";
        String s = value.replace('\n', ' ').replace('\r', ' ');
        return s.length() > 128 ? s.substring(0, 128) : s;
    }
}
