package com.gtnhrts.rts.ui.page.recipe;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Instance page state only. Query draft is delegated to P104 DraftStore by the attached adapter;
 * page/tab/collapsed readback mirrors P104 PageState when available. No static/cache persistence.
 */
public final class RecipeViewState {
    public interface StatePort {
        String readTab();

        void writeTab(String tab);

        String readQueryDraft();

        void writeQueryDraft(String content, long tick);

        Set<String> readCollapsed();

        void writeCollapsed(Set<String> collapsed);

        static StatePort none() {
            return new StatePort() {
                @Override public String readTab() { return ""; }
                @Override public void writeTab(String tab) { }
                @Override public String readQueryDraft() { return ""; }
                @Override public void writeQueryDraft(String content, long tick) { }
                @Override public Set<String> readCollapsed() { return Set.of(); }
                @Override public void writeCollapsed(Set<String> collapsed) { }
            };
        }
    }

    private StatePort port = StatePort.none();
    private RecipeTabs activeTab = RecipeTabs.TREE;
    private String queryDraft = "";
    private String selectedNodeKey = "";
    private String focusedNodeKey = "";
    private String manualKey = "";
    private final LinkedHashSet<String> expandedKeys = new LinkedHashSet<>();
    private final LinkedHashSet<String> collapsedKeys = new LinkedHashSet<>();
    private String scrollAnchor = "";
    private String favoriteSelected = "";
    private String previewPlanId = "";
    private final LinkedHashSet<String> narrowDetailStack = new LinkedHashSet<>();
    private String revision = "";
    private long lastTick;

    public RecipeViewState() {
    }

    public RecipeViewState(StatePort port) {
        attach(port);
    }

    public void attach(StatePort next) {
        port = next == null ? StatePort.none() : next;
        try {
            activeTab = RecipeTabs.fromId(port.readTab());
            String draft = port.readQueryDraft();
            if (draft != null) queryDraft = draft;
            collapsedKeys.clear();
            Set<String> collapsed = port.readCollapsed();
            if (collapsed != null) for (String key : collapsed) if (key != null && !key.isBlank()) collapsedKeys.add(key);
            expandedKeys.removeAll(collapsedKeys);
        } catch (RuntimeException ignored) {
            activeTab = RecipeTabs.TREE;
            collapsedKeys.clear();
        }
    }

    public RecipeTabs activeTab() {
        return activeTab;
    }

    public void setTab(RecipeTabs tab) {
        RecipeTabs next = tab == null ? RecipeTabs.TREE : tab;
        if (activeTab == next) return;
        activeTab = next;
        narrowDetailStack.clear();
        try {
            port.writeTab(next.id());
        } catch (RuntimeException ignored) {
        }
    }

    public String queryDraft() {
        return queryDraft;
    }

    public void setQueryDraft(String text, long tick) {
        String value = text == null ? "" : text;
        lastTick = Math.max(0L, tick);
        if (value.equals(queryDraft)) return;
        queryDraft = value;
        try {
            port.writeQueryDraft(value, lastTick);
        } catch (RuntimeException ignored) {
        }
    }

    public long lastTick() {
        return lastTick;
    }

    public void observeRevision(String newRevision) {
        if (newRevision != null) revision = newRevision;
    }

    public String revision() {
        return revision;
    }

    public String selectedNodeKey() {
        return selectedNodeKey;
    }

    public String focusedNodeKey() {
        return focusedNodeKey;
    }

    public void focusNode(String key) {
        focusedNodeKey = key == null ? "" : key;
    }

    /** Confirmed selection may only be set from readback/selection confirmation, never optimistically. */
    public void confirmSelection(String key) {
        selectedNodeKey = key == null ? "" : key;
        focusedNodeKey = selectedNodeKey;
    }

    public String manualKey() {
        return manualKey;
    }

    public void confirmManualKey(String itemKey) {
        manualKey = itemKey == null ? "" : itemKey;
    }

    public boolean expanded(String key) {
        if (key == null || key.isBlank()) return false;
        return expandedKeys.contains(key) && !collapsedKeys.contains(key);
    }

    public boolean explicitlyExpanded(String key) {
        return expandedKeys.contains(key) && !collapsedKeys.contains(key);
    }

    public void setExpanded(String key, boolean expanded, boolean hasChildren) {
        if (key == null || key.isBlank()) return;
        if (!hasChildren) {
            expandedKeys.remove(key);
            collapsedKeys.remove(key);
            return;
        }
        if (expanded) {
            collapsedKeys.remove(key);
            expandedKeys.add(key);
        } else {
            expandedKeys.remove(key);
            collapsedKeys.add(key);
        }
        try {
            port.writeCollapsed(Collections.unmodifiableSet(new LinkedHashSet<>(collapsedKeys)));
        } catch (RuntimeException ignored) {
        }
    }

    public Set<String> collapsedKeys() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(collapsedKeys));
    }

    public Set<String> explicitlyExpandedKeys() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(expandedKeys));
    }

    public String scrollAnchor() {
        return scrollAnchor;
    }

    public void setScrollAnchor(String key) {
        scrollAnchor = key == null ? "" : key;
    }

    public String favoriteSelected() {
        return favoriteSelected == null ? "" : favoriteSelected;
    }

    public void setFavoriteSelected(String id) {
        favoriteSelected = id == null ? "" : id;
    }

    public String previewPlanId() {
        return previewPlanId == null ? "" : previewPlanId;
    }

    public void setPreviewPlanId(String id) {
        previewPlanId = id == null ? "" : id;
    }

    public boolean detailOpen() {
        return !narrowDetailStack.isEmpty();
    }

    public void pushDetail(String detailKey) {
        if (detailKey != null && !detailKey.isBlank()) narrowDetailStack.add(detailKey);
    }

    public boolean popDetail() {
        if (narrowDetailStack.isEmpty()) return false;
        String last = null;
        for (String key : narrowDetailStack) last = key;
        if (last != null) narrowDetailStack.remove(last);
        return true;
    }

    public void setScrollAnchorIfPresent(Set<String> validKeys, String key) {
        if (key != null && validKeys.contains(key)) scrollAnchor = key;
    }

    public void clearDetail() {
        narrowDetailStack.clear();
    }

    public void markMissingTreeNode(String missingKey) {
        if (missingKey == null) return;
        if (missingKey.equals(selectedNodeKey)) selectedNodeKey = "";
        if (missingKey.equals(focusedNodeKey)) focusedNodeKey = "";
        if (missingKey.equals(scrollAnchor)) scrollAnchor = "";
        expandedKeys.remove(missingKey);
        collapsedKeys.remove(missingKey);
    }

    public void clearInvalidTreeKeys(Set<String> validKeys) {
        Objects.requireNonNull(validKeys, "validKeys");
        if (!selectedNodeKey.isEmpty() && !validKeys.contains(selectedNodeKey)) selectedNodeKey = "";
        if (!focusedNodeKey.isEmpty() && !validKeys.contains(focusedNodeKey)) focusedNodeKey = "";
        if (!scrollAnchor.isEmpty() && !validKeys.contains(scrollAnchor)) scrollAnchor = "";
        expandedKeys.retainAll(validKeys);
        collapsedKeys.retainAll(validKeys);
    }
}
