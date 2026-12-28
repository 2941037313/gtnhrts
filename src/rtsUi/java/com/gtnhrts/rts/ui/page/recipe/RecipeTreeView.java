package com.gtnhrts.rts.ui.page.recipe;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.lwjgl.input.Keyboard;

/** Incremental tree rows and local expand/focus/collapse handling; the only side effect is commands. */
public final class RecipeTreeView {
    public record Row(String nodeKey, int depth, boolean expanded, boolean hasChildren, boolean selected,
            boolean focused, RecipeTreeState.Availability availability, String labelKey) {
    }

    private final RecipeTreeState.ReadPort port;
    private RecipeTreeState state = RecipeTreeState.empty();

    public RecipeTreeView(RecipeTreeState.ReadPort port) {
        this.port = Objects.requireNonNull(port, "port");
    }

    public RecipeTreeState state() {
        return state;
    }

    /** Fresh read; loading/failure keeps previous nodes visible (stale marker), never flashes empty. */
    public RecipeTreeState refresh(RecipeViewState view) {
        RecipeTreeState.Snapshot snapshot;
        try {
            snapshot = port.read();
        } catch (RuntimeException failure) {
            snapshot = null;
        }
        RecipeTreeState merged = RecipeTreeState.merge(state, snapshot);
        Set<String> validKeys = new LinkedHashSet<>();
        for (RecipeTreeState.Node node : merged.nodes()) validKeys.add(node.nodeKey());
        if (!validKeys.isEmpty() || merged.unavailable()) {
            if (view != null) view.clearInvalidTreeKeys(validKeys);
        }
        if (view != null) {
            view.observeRevision(merged.revision());
            for (String nodeKey : validKeys) {
                if (state.find(nodeKey).isEmpty()) {
                    RecipeTreeState.Node node = merged.find(nodeKey).orElseThrow();
                    boolean root = node.parentKey() == null || node.parentKey().isBlank();
                    if (root && !view.collapsedKeys().contains(nodeKey) && !view.explicitlyExpanded(nodeKey)) {
                        // Root visibility defaults open; children stay collapsed until explicitly opened.
                    }
                }
            }
        }
        state = merged;
        return state;
    }

    /** Confirmed selection from readback/command result; never optimistically selected by clicking. */
    public void confirmSelected(RecipeViewState view, String nodeKey) {
        if (nodeKey != null && state.find(nodeKey).isPresent()) view.confirmSelection(nodeKey);
    }

    public List<Row> rows(RecipeViewState view) {
        return rows(view, 512);
    }

    public List<Row> rows(RecipeViewState view, int maxRows) {
        List<Row> out = new ArrayList<>();
        for (String root : state.rootKeys()) {
            RecipeTreeState.Node node = state.find(root).orElse(null);
            if (node == null) continue;
            boolean expanded = rootExpanded(view, root);
            out.add(row(view, node, 0, expanded));
            if (out.size() >= maxRows) return List.copyOf(out);
            if (expanded) addChildren(view, node, 1, out, maxRows);
            if (out.size() >= maxRows) return List.copyOf(out);
        }
        return List.copyOf(out);
    }

    private boolean rootExpanded(RecipeViewState view, String key) {
        return !view.collapsedKeys().contains(key);
    }

    private void addChildren(RecipeViewState view, RecipeTreeState.Node parent, int depth, List<Row> out, int maxRows) {
        if (depth > 64) return;
        for (String childKey : parent.childKeys()) {
            RecipeTreeState.Node child = state.find(childKey).orElse(null);
            if (child == null) continue;
            boolean expanded = view.expanded(childKey);
            out.add(row(view, child, depth, expanded));
            if (out.size() >= maxRows) return;
            if (expanded) addChildren(view, child, depth + 1, out, maxRows);
            if (out.size() >= maxRows) return;
        }
    }

    private Row row(RecipeViewState view, RecipeTreeState.Node node, int depth, boolean expanded) {
        String focus = view.focusedNodeKey().isEmpty() ? view.selectedNodeKey() : view.focusedNodeKey();
        return new Row(node.nodeKey(), depth, expanded, !node.childKeys().isEmpty(),
                node.nodeKey().equals(view.selectedNodeKey()), node.nodeKey().equals(focus),
                node.availability(), node.labelKey());
    }

    public RecipeTreeState.Node node(String nodeKey) {
        return state.find(nodeKey).orElse(null);
    }

    /** Mouse/keyboard selection moves only local focus; confirmed business selection comes from readback. */
    public void moveFocus(RecipeViewState view, int delta) {
        List<Row> rows = rows(view);
        if (rows.isEmpty()) return;
        int index = -1;
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).nodeKey().equals(view.focusedNodeKey())) index = i;
        if (index < 0) index = delta >= 0 ? 0 : rows.size() - 1;
        else index = Math.max(0, Math.min(rows.size() - 1, index + delta));
        view.focusNode(rows.get(index).nodeKey());
        view.setScrollAnchor(rows.get(index).nodeKey());
    }

    /** Returns true only for local expand/collapse/focus consumed inside the tree. No command sent. */
    public boolean handleKey(RecipeViewState view, int keyCode) {
        List<Row> rows = rows(view);
        if (rows.isEmpty()) return false;
        String current = view.focusedNodeKey().isEmpty() ? rows.get(0).nodeKey() : view.focusedNodeKey();
        RecipeTreeState.Node node = state.find(current).orElse(null);
        if (node == null) return false;
        switch (keyCode) {
            case Keyboard.KEY_UP -> { moveFocus(view, -1); return true; }
            case Keyboard.KEY_DOWN -> { moveFocus(view, 1); return true; }
            case Keyboard.KEY_PRIOR -> { moveFocus(view, -Math.max(1, rows.size() / 5)); return true; }
            case Keyboard.KEY_NEXT -> { moveFocus(view, Math.max(1, rows.size() / 5)); return true; }
            case Keyboard.KEY_HOME -> { view.focusNode(rows.get(0).nodeKey()); return true; }
            case Keyboard.KEY_END -> { view.focusNode(rows.get(rows.size() - 1).nodeKey()); return true; }
            case Keyboard.KEY_LEFT -> { // collapses or moves to parent
                if (!node.childKeys().isEmpty() && (rootExpanded(view, current) || view.expanded(current))) {
                    view.setExpanded(current, false, true);
                } else if (node.parentKey() != null && !node.parentKey().isBlank()) {
                    view.focusNode(node.parentKey());
                    view.setScrollAnchor(node.parentKey());
                }
                return true;
            }
            case Keyboard.KEY_RIGHT -> { // expands or moves to first child
                if (!node.childKeys().isEmpty() && !view.expanded(current) && !rootExpanded(view, current)) {
                    view.setExpanded(current, true, true);
                } else if (!node.childKeys().isEmpty()) {
                    view.focusNode(node.childKeys().get(0));
                    view.setScrollAnchor(node.childKeys().get(0));
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    public void toggle(RecipeViewState view, String nodeKey) {
        RecipeTreeState.Node node = state.find(nodeKey).orElse(null);
        if (node == null || node.childKeys().isEmpty()) return;
        boolean expanded = rootExpanded(view, nodeKey) || view.expanded(nodeKey);
        view.setExpanded(nodeKey, !expanded, true);
    }

    public boolean scroll(RecipeViewState view, int delta) {
        List<Row> rows = rows(view);
        if (rows.isEmpty() || delta == 0) return false;
        int index = 0;
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).nodeKey().equals(view.scrollAnchor())) index = i;
        index = Math.max(0, Math.min(rows.size() - 1, index + Integer.signum(delta)));
        view.setScrollAnchor(rows.get(index).nodeKey());
        return true;
    }
}
