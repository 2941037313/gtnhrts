package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.MultiblockKitSpec.Part;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Sidebar rows are per set. Only manufacturing targets are scaled by the order quantity. */
public final class MultiblockKitState {
    private final MultiblockKitSpec spec;
    private final List<Part> rows = new ArrayList<>();
    private final int shell;
    private final int[] counts;
    private final ItemKey[] items;
    private final boolean[] selected;

    public MultiblockKitState(MultiblockKitSpec spec) {
        this.spec = spec;
        rows.add(Part.fixed("", List.of(spec.controller()), 1));
        var casing = spec.casingSlot();
        shell = casing == null ? -1 : rows.size();
        if (casing != null) rows.add(Part.fixed("", casing.variants(), casing.totalShellSlots()));
        rows.addAll(spec.parts());
        counts = rows.stream().mapToInt(Part::count).toArray();
        items = rows.stream().map(p -> p.variants().get(0)).toArray(ItemKey[]::new);
        selected = new boolean[size()];
        selected[0] = true;
    }

    public boolean approximate() { return spec.approximate(); }
    public int size() { return rows.size(); }
    public Part part(int i) { return rows.get(i); }
    public ItemKey item(int i) { return items[i]; }
    public boolean isShell(int i) { return i == shell; }
    public int count(int i) { return i == shell ? effectiveCasingCount() : counts[i]; }
    public boolean selected(int i) { return selected[i]; }
    public int minimumShell() { return shell < 0 ? 0 : spec.casingSlot().minCasingCount(); }

    public int effectiveCasingCount() {
        if (shell < 0) return 0;
        int total = spec.casingSlot().totalShellSlots();
        for (int i = 0; i < size(); i++) if (part(i).consumesCasing()) total -= counts[i];
        return total;
    }

    public boolean canAdjust(int i, int delta) {
        var p = part(i);
        if (delta > 0 && p.consumesCasing() && !fits(i, delta)) return false;
        long next = (long) counts[i] + delta;
        return !p.fixedCount() && next >= p.minCount() && next <= p.maxCount()
                && (!p.consumesCasing() || delta <= effectiveCasingCount() - minimumShell());
    }

    private boolean fits(int index, int delta) {
        for (var limit : spec.limits()) {
            if (!limit.roles().contains(part(index).role())) continue;
            long used = delta;
            for (int i = 0; i < size(); i++)
                if (part(i).consumesCasing() && limit.roles().contains(part(i).role())) used += counts[i];
            if (used > limit.slots()) return false;
        }
        return true;
    }

    public boolean adjust(int i, int delta) {
        if (!canAdjust(i, delta)) return false;
        counts[i] += delta;
        if (!targets().isEmpty()) return true;
        counts[i] -= delta;
        return false;
    }

    public boolean choose(int i, ItemKey item) {
        if (!part(i).variants().contains(item)) return false;
        items[i] = item;
        return true;
    }

    public boolean toggle(int i) {
        selected[i] = !selected[i];
        if (!targets().isEmpty()) return true;
        selected[i] = !selected[i];
        return false;
    }

    public boolean selectMissing(Map<ItemKey, Integer> stock, int sets) {
        var previous = selected.clone();
        var remaining = new LinkedHashMap<>(stock);
        for (int i = 0; i < size(); i++) {
            int need = Math.multiplyExact(count(i), sets);
            int have = remaining.getOrDefault(item(i), 0);
            selected[i] = have < need;
            remaining.put(item(i), Math.max(0, have - need));
        }
        if (!targets().isEmpty()) return true;
        System.arraycopy(previous, 0, selected, 0, selected.length);
        return false;
    }

    public void controllerOnly() {
        java.util.Arrays.fill(selected, false);
        selected[0] = true;
    }

    public Map<ItemKey, Integer> targets() {
        var result = new LinkedHashMap<ItemKey, Integer>();
        for (int i = 0; i < size(); i++)
            if (selected[i] && count(i) > 0) result.merge(item(i), count(i), Math::addExact);
        return result;
    }

    public void apply(QueueEntry entry) {
        var settings = new ArrayList<String>();
        for (int i = 0; i < size(); i++)
            settings.add((selected[i] ? "+" : "-") + counts[i] + ":" + item(i).canonicalKey());
        entry.setKit(targets(), settings);
    }

    /** Never silently substitute a changed mod's default for a saved order. */
    public static MultiblockKitState restore(MultiblockKitSpec spec, QueueEntry row) {
        if (spec != null) {
            var state = new MultiblockKitState(spec);
            if (row.kitSettings().size() == state.size() && state.load(row.kitSettings())
                    && state.targets().equals(row.manufacturingTargets())) return state;
            if (!row.isKit()) return new MultiblockKitState(spec);
        }
        if (!row.isKit()) return null;
        var parts = new ArrayList<Part>();
        row.kitTargets().forEach((key, n) -> {
            if (!key.equals(row.target)) parts.add(Part.fixed("", List.of(key), n));
        });
        var saved = new MultiblockKitState(new MultiblockKitSpec(row.target, null, parts, List.of(), true));
        java.util.Arrays.fill(saved.selected, true);
        saved.selected[0] = row.kitTargets().containsKey(row.target);
        return saved;
    }

    private boolean load(List<String> settings) {
        for (int i = 0; i < size(); i++) {
            String s = settings.get(i);
            if (s == null || s.indexOf(':') < 2) return false;
            int n;
            try { n = Integer.parseInt(s.substring(1, s.indexOf(':'))); }
            catch (NumberFormatException ex) { return false; }
            if (n < part(i).minCount() || n > part(i).maxCount()) return false;
            counts[i] = n;
            selected[i] = s.startsWith("+");
            String key = s.substring(s.indexOf(':') + 1);
            var variant = part(i).variants().stream().filter(v -> v.canonicalKey().equals(key)).findFirst();
            if (variant.isEmpty()) return false;
            items[i] = variant.get();
        }
        for (int i = 0; i < size(); i++) if (!fits(i, 0)) return false;
        return effectiveCasingCount() >= minimumShell();
    }
}
