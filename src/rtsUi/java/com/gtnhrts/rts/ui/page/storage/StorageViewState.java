package com.gtnhrts.rts.ui.page.storage;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Instance page state only. Persisted page/tab/filter/selection/scroll/drafts mirror P104
 * PageState/DraftStore through the neutral StatePort; nothing here is business truth.
 */
public final class StorageViewState {
    public interface StatePort {
        String read(String key);
        void write(String key, String value, long tick);
        static StatePort none() { return new StatePort() {
            @Override public String read(String key) { return null; }
            @Override public void write(String key, String value, long tick) { }
        }; }
    }

    public static final class MemoryPort implements StatePort {
        private final Map<String, String> values = new LinkedHashMap<>();
        public int writes;
        @Override public String read(String key) { return values.get(key); }
        @Override public void write(String key, String value, long tick) {
            values.put(Objects.requireNonNull(key), value == null ? "" : value);
            writes++;
        }
        public String raw(String key) { return values.get(key); }
    }

    public static final String DRAFT_TAB = "rts.ui.storage.tab";
    public static final String DRAFT_COLLAPSED = "rts.ui.storage.collapsed";
    public static final String DRAFT_RENAME = "rts.ui.storage.draft.rename";
    public static final String DRAFT_LIST_TARGET = "rts.ui.storage.draft.listTarget";
    public static final String DRAFT_PRIORITY = "rts.ui.storage.draft.priority";
    public static final String DRAFT_FILTER = "rts.ui.storage.draft.filter";
    public static final String SELECT_CATALOG = "rts.ui.storage.select.catalog";
    public static final String SELECT_WORKSPACE = "rts.ui.storage.select.workspace";
    public static final String SELECT_REGION = "rts.ui.storage.select.region";
    public static final String SELECT_LIST = "rts.ui.storage.select.list";
    public static final String SELECT_LINE = "rts.ui.storage.select.line";
    public static final String SCROLL_PREFIX = "rts.ui.storage.scroll.";
    public static final String FILTER_SOURCE = "source";
    public static final String FILTER_AVAILABILITY = "availability";
    public static final String FILTER_CONFIDENCE = "confidence";
    public static final String FILTER_PERMISSION = "permission";
    public static final String FILTER_MODE = "mode";
    public static final String FILTER_QUERY = "query";
    private static final Set<String> FILTERS = Set.of(FILTER_SOURCE, FILTER_AVAILABILITY,
            FILTER_CONFIDENCE, FILTER_PERMISSION, FILTER_MODE, FILTER_QUERY);

    private StatePort port = StatePort.none();
    private StorageTabs activeTab = StorageTabs.CATALOG;
    private final Map<String, String> filters = new LinkedHashMap<>();
    private final Set<String> collapsed = new LinkedHashSet<>();
    private final LinkedHashSet<String> layers = new LinkedHashSet<>();
    private final Map<String, String> scroll = new LinkedHashMap<>();
    private final Map<String, String> drafts = new LinkedHashMap<>();
    private String categorySelection = "";
    private String workspaceId = "";
    private String regionId = "";
    private String listId = "";
    private String lineId = "";
    private String revision = "";
    private long lastTick;
    private boolean degraded;

    public StorageViewState() { }
    public StorageViewState(StatePort port) { attach(port); }

    public void attach(StatePort next) {
        port = next == null ? StatePort.none() : next;
        degraded = false;
        try {
            activeTab = StorageTabs.fromId(port.read(DRAFT_TAB));
            filters.clear();
            for (String name : FILTERS) {
                String value = port.read("rts.ui.storage.filter." + name);
                if (value != null) filters.put(name, value);
            }
            collapsed.clear();
            String packed = port.read(DRAFT_COLLAPSED);
            if (packed != null) for (String part : packed.split("\n")) if (!part.isBlank()) collapsed.add(part);
            drafts.clear();
            for (String field : new String[] {DRAFT_RENAME, DRAFT_LIST_TARGET, DRAFT_PRIORITY, DRAFT_FILTER}) {
                String value = port.read(field);
                if (value != null) drafts.put(field, value);
            }
            categorySelection = safe(port.read(SELECT_CATALOG));
            workspaceId = safe(port.read(SELECT_WORKSPACE));
            regionId = safe(port.read(SELECT_REGION));
            listId = safe(port.read(SELECT_LIST));
            lineId = safe(port.read(SELECT_LINE));
            scroll.clear();
            for (StorageTabs tab : StorageTabs.values()) {
                String value = port.read(SCROLL_PREFIX + tab.id());
                if (value != null) scroll.put(tab.id(), value);
            }
            layers.clear();
        } catch (RuntimeException invalid) {
            degraded = true;
            activeTab = StorageTabs.CATALOG;
            filters.clear(); collapsed.clear(); layers.clear(); scroll.clear(); drafts.clear();
            categorySelection = workspaceId = regionId = listId = lineId = "";
        }
    }

    public boolean degraded() { return degraded; }
    public StorageTabs activeTab() { return activeTab; }
    public void setTab(StorageTabs tab) {
        StorageTabs next = tab == null ? StorageTabs.CATALOG : tab;
        if (next == activeTab) return;
        activeTab = next;
        layers.clear();
        write(DRAFT_TAB, next.id());
    }
    public String filter(String name) {
        return FILTERS.contains(name) ? filters.getOrDefault(name, "") : "";
    }
    public void setFilter(String name, String value, long tick) {
        if (!FILTERS.contains(name)) return;
        lastTick = Math.max(0L, tick);
        String next = value == null ? "" : value;
        if (next.isEmpty()) filters.remove(name); else filters.put(name, next);
        write("rts.ui.storage.filter." + name, next);
    }
    public Map<String, String> filters() { return Collections.unmodifiableMap(new LinkedHashMap<>(filters)); }
    public boolean collapsed(String section) { return section != null && collapsed.contains(section); }
    public void toggleCollapsed(String section) {
        if (section == null || section.isBlank()) return;
        if (!collapsed.remove(section)) collapsed.add(section);
        write(DRAFT_COLLAPSED, String.join("\n", collapsed));
    }
    public String selection(String key) { return switch (key) {
        case SELECT_CATALOG -> categorySelection;
        case SELECT_WORKSPACE -> workspaceId;
        case SELECT_REGION -> regionId;
        case SELECT_LIST -> listId;
        case SELECT_LINE -> lineId;
        default -> ""; }; }
    public void select(String key, String value, long tick) {
        String next = value == null ? "" : value;
        lastTick = Math.max(0L, tick);
        switch (key) {
            case SELECT_CATALOG -> { if (categorySelection.equals(next)) return; categorySelection = next; }
            case SELECT_WORKSPACE -> { if (workspaceId.equals(next)) return; workspaceId = next; }
            case SELECT_REGION -> { if (regionId.equals(next)) return; regionId = next; }
            case SELECT_LIST -> { if (listId.equals(next)) return; listId = next; }
            case SELECT_LINE -> { if (lineId.equals(next)) return; lineId = next; }
            default -> { return; }
        }
        layers.clear();
        write(key, next);
    }
    public String selectedCatalogKey() { return categorySelection; }
    public String selectedWorkspaceId() { return workspaceId; }
    public String selectedRegionId() { return regionId; }
    public String selectedListId() { return listId; }
    public String selectedLineId() { return lineId; }
    public String revision() { return revision; }
    public void observeRevision(String value) { if (value != null && !value.isBlank()) revision = value; }
    public long lastTick() { return lastTick; }
    public void touch(long tick) { lastTick = Math.max(lastTick, Math.max(0L, tick)); }
    public String draft(String field) { return drafts.getOrDefault(field, ""); }
    public void setDraft(String field, String value, long tick) {
        lastTick = Math.max(0L, tick);
        if (field == null || field.isBlank()) return;
        String next = value == null ? "" : value;
        if (next.isEmpty()) drafts.remove(field); else drafts.put(field, next);
        write(field, next);
    }
    public Map<String, String> drafts() { return Collections.unmodifiableMap(new LinkedHashMap<>(drafts)); }
    public String scrollAnchor() { return scroll.getOrDefault(activeTab.id(), ""); }
    public void setScrollAnchor(String key) {
        String tab = activeTab.id();
        String next = key == null ? "" : key;
        if (next.isEmpty()) scroll.remove(tab); else scroll.put(tab, next);
        write(SCROLL_PREFIX + tab, next);
    }
    public boolean detailOpen() { return !layers.isEmpty(); }
    public void pushLayer(String layer) {
        if (layer != null && !layer.isBlank()) layers.add(layer);
    }
    public boolean popLayer() {
        if (layers.isEmpty()) return false;
        String last = null;
        for (String layer : layers) last = layer;
        if (last != null) layers.remove(last);
        return true;
    }
    public void clearLayers() { layers.clear(); }
    private void write(String key, String value) {
        try { port.write(key, value == null ? "" : value, Math.max(0L, lastTick)); }
        catch (RuntimeException ignored) { }
    }
    private static String safe(String value) { return value == null ? "" : value; }
}
