package com.gtnhrts.rts.ui.core.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Per-layer focus lists with saved focus restoration across pushed layers and tab cycling. */
public final class FocusManager {
    private final Map<String, List<FocusTarget>> targets = new LinkedHashMap<>();
    private final Map<String, String> focusedByLayer = new LinkedHashMap<>();
    private final List<String> active = new ArrayList<>();

    public void setTargets(String layerId, List<FocusTarget> list) {
        Objects.requireNonNull(layerId, "layerId"); Objects.requireNonNull(list, "list");
        targets.put(layerId, List.copyOf(list));
        String focused = focusedByLayer.get(layerId);
        boolean valid = list.stream().anyMatch(t -> t.id().equals(focused) && t.focusable());
        if (!valid) {
            String first = list.stream().filter(FocusTarget::focusable).map(FocusTarget::id).findFirst().orElse(null);
            if (first == null) focusedByLayer.remove(layerId); else focusedByLayer.put(layerId, first);
        }
    }
    public void pushLayer(String layerId) {
        Objects.requireNonNull(layerId, "layerId");
        active.remove(layerId); active.add(layerId);
        String f = focusedByLayer.get(layerId);
        if (f == null) {
            String first = targets.getOrDefault(layerId, List.of()).stream().filter(FocusTarget::focusable).map(FocusTarget::id).findFirst().orElse(null);
            if (first != null) focusedByLayer.put(layerId, first);
        }
    }
    public void popLayer(String layerId) { active.remove(layerId); }
    public void removeLayer(String layerId) { active.remove(layerId); targets.remove(layerId); focusedByLayer.remove(layerId); }
    public void clearAll() { active.clear(); targets.clear(); focusedByLayer.clear(); }
    public Optional<String> activeLayer() { return active.isEmpty() ? Optional.empty() : Optional.of(active.get(active.size() - 1)); }
    public Optional<FocusTarget> focused() {
        if (active.isEmpty()) return Optional.empty();
        String layer = active.get(active.size() - 1); String id = focusedByLayer.get(layer);
        if (id == null) return Optional.empty();
        return targets.getOrDefault(layer, List.of()).stream().filter(t -> t.id().equals(id) && t.focusable()).findFirst();
    }
    public boolean isTextInputFocused() { return focused().map(FocusTarget::textInput).orElse(false); }
    public boolean clearFocus() {
        if (active.isEmpty()) return false;
        return focusedByLayer.remove(active.get(active.size() - 1)) != null;
    }
    public boolean focus(String layerId, String targetId) {
        if (targets.getOrDefault(layerId, List.of()).stream().anyMatch(t -> t.id().equals(targetId) && t.focusable())) {
            focusedByLayer.put(layerId, targetId); return true;
        }
        return false;
    }
    public boolean focusNext() { return cycle(true); }
    public boolean focusPrevious() { return cycle(false); }
    private boolean cycle(boolean forward) {
        if (active.isEmpty()) return false;
        String layer = active.get(active.size() - 1); List<FocusTarget> list = targets.getOrDefault(layer, List.of());
        List<FocusTarget> enabled = new ArrayList<>();
        for (FocusTarget t : list) if (t.focusable()) enabled.add(t);
        if (enabled.isEmpty()) return false;
        String cur = focusedByLayer.get(layer); int idx = 0;
        for (int i = 0; i < enabled.size(); i++) if (enabled.get(i).id().equals(cur)) { idx = i; break; }
        int next = forward ? (idx + 1) % enabled.size() : (idx - 1 + enabled.size()) % enabled.size();
        String before = cur; focusedByLayer.put(layer, enabled.get(next).id());
        return !enabled.get(next).id().equals(before);
    }
    public List<FocusTarget> targets(String layerId) { return targets.getOrDefault(layerId, List.of()); }
}
