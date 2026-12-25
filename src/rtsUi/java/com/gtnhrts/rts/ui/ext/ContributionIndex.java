package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.ext.*;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.ui.OverlayKind;
import java.util.*;

/** Instance-local immutable-query contribution index ordered by priority, order, then stable id. */
public final class ContributionIndex {
    private static final class Entry {
        final Contribution<?> contribution; final String pointId, id; final int priority, order; final long seq;
        Entry(Contribution<?> contribution, String pointId, String id, int priority, int order, long seq) {
            this.contribution = contribution; this.pointId = pointId; this.id = id; this.priority = priority; this.order = order; this.seq = seq;
        }
    }
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private long seq;
    public static String idOf(Object value) {
        if (value instanceof UiPageContribution p) return p.page().value();
        if (value instanceof UiPanelContribution p) return p.id().value();
        if (value instanceof UiOverlayContribution o) return o.id();
        if (value instanceof UiCommandContribution c) return c.type();
        return null;
    }
    private static int orderOf(Object value) {
        if (value instanceof UiPageContribution p) return p.order();
        if (value instanceof UiPanelContribution p) return p.order();
        return 0;
    }
    public boolean add(Contribution<?> contribution) {
        if (contribution == null || !UiExtensionPoints.known(contribution.point())) return false;
        String id = idOf(contribution.value());
        if (id == null) return false;
        String key = contribution.point().id() + "|" + contribution.owner().value() + "|" + id;
        if (entries.containsKey(key)) return false;
        entries.put(key, new Entry(contribution, contribution.point().id(), id, contribution.priority(), orderOf(contribution.value()), seq++));
        return true;
    }
    private Entry entry(Contribution<?> c) {
        String id = idOf(c.value()); if (id == null) return null;
        return entries.get(c.point().id() + "|" + c.owner().value() + "|" + id);
    }
    @SuppressWarnings("unchecked")
    public <T> List<Contribution<T>> contributions(ExtensionPoint<T> point) {
        if (point == null) return List.of();
        List<Entry> list = new ArrayList<>();
        for (Entry e : entries.values()) if (e.pointId.equals(point.id()) && point.type().isInstance(e.contribution.value())) list.add(e);
        list.sort(Comparator.comparingInt((Entry e) -> -e.priority).thenComparingInt(e -> e.order).thenComparing(e -> e.id)
                .thenComparing(e -> e.contribution.owner().value()).thenComparingLong(e -> e.seq));
        List<Contribution<T>> result = new ArrayList<>();
        for (Entry e : list) result.add((Contribution<T>) e.contribution);
        return Collections.unmodifiableList(result);
    }
    public List<Contribution<UiPageContribution>> pages() { return contributions(UiExtensionPoints.PAGE); }
    public List<Contribution<UiPanelContribution>> panels() { return contributions(UiExtensionPoints.PANEL); }
    public List<Contribution<UiOverlayContribution>> overlays() { return contributions(UiExtensionPoints.OVERLAY); }
    public List<Contribution<UiCommandContribution>> commands() { return contributions(UiExtensionPoints.COMMAND); }
    public int size() { return entries.size(); }
    public boolean containsClaim(String pointId, String id) {
        return entries.values().stream().anyMatch(e -> e.pointId.equals(pointId) && e.id.equals(id));
    }
    public List<Contribution<?>> removeOwner(ModuleId owner) {
        if (owner == null) return List.of();
        List<Contribution<?>> removed = new ArrayList<>();
        Iterator<Map.Entry<String, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (e.contribution.owner().equals(owner)) { removed.add(e.contribution); it.remove(); }
        }
        return Collections.unmodifiableList(removed);
    }
}
