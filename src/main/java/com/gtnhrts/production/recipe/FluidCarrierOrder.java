package com.gtnhrts.production.recipe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** A single list, including disabled rows. New compatible models join at the end. */
public final class FluidCarrierOrder {
    private static final Pattern MODEL = Pattern.compile("[^\\s!:@~]+:[^\\r\\n@~]+@[0-9]{1,5}(~[0-9]{1,10})?");
    private final List<String> models;
    private final Map<String, Integer> ranks;
    private final boolean disabled;

    public FluidCarrierOrder(String... saved) {
        var values = new LinkedHashMap<String, Integer>();
        for (var line : saved) {
            boolean off = line.startsWith("!");
            String id = off ? line.substring(1) : line;
            if (MODEL.matcher(id).matches()) values.putIfAbsent(id, off ? -1 : values.size());
        }
        models = List.copyOf(values.keySet());
        ranks = Map.copyOf(values);
        disabled = values.containsValue(-1);
    }

    public boolean customized() { return !models.isEmpty(); }
    public boolean hasDisabled() { return disabled; }

    public List<String> models() { return models; }

    public String[] save() {
        return models.stream().map(k -> enabled(k) ? k : "!" + k).toArray(String[]::new);
    }

    /** A newly discovered flask setting inherits its model until the user sorts it separately. */
    private Integer index(String id) {
        Integer value = ranks.get(id);
        int cap = id.indexOf('~');
        return value == null && cap > 0 ? ranks.get(id.substring(0, cap)) : value;
    }

    public boolean enabled(String id) {
        Integer value = index(id);
        return value == null || value >= 0;
    }

    public int priority(String id, int fallback) {
        Integer value = index(id);
        if (value == null) return fallback;
        return value < 0 ? -1 : 1_000_000 + models.size() - value;
    }

    public FluidCarrierOrder including(List<String> discovered) {
        var all = new ArrayList<>(List.of(save()));
        for (var id : discovered) {
            if (!ranks.containsKey(id)) all.add(enabled(id) ? id : "!" + id);
        }
        return new FluidCarrierOrder(all.toArray(String[]::new));
    }

    public FluidCarrierOrder toggle(String id) {
        var values = save();
        int i = models.indexOf(id);
        if (i < 0) return this;
        values[i] = enabled(id) ? "!" + id : id;
        return new FluidCarrierOrder(values);
    }

    public FluidCarrierOrder move(String id, String to) {
        int from = models.indexOf(id), target = models.indexOf(to);
        if (from < 0 || target < 0 || from == target || !enabled(id) || !enabled(to)) return this;
        var rows = new ArrayList<>(List.of(save()));
        rows.add(target, rows.remove(from));
        return new FluidCarrierOrder(rows.toArray(String[]::new));
    }
}
