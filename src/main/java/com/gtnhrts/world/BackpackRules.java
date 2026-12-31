package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemModelOrder;
import java.util.HashMap;
import java.util.Map;

/** Model order and independent use flags. Personal takes precedence and preserves the other choices. */
public final class BackpackRules {
    public static final int PRIVATE = 1, CRAFT = 2, MINE = 4;
    public final ItemModelOrder order;
    private final Map<String, Integer> uses;

    public BackpackRules(String... lines) {
        var flags = new HashMap<String, Integer>();
        var ids = new java.util.ArrayList<String>();
        for (String line : lines) {
            int split = line.lastIndexOf('|');
            if (split <= 0 || split != line.length() - 2) continue;
            int mask = Character.digit(line.charAt(split + 1), 8);
            if (mask < 0) continue;
            var id = line.substring(0, split);
            ids.add(id);
            flags.putIfAbsent(id.startsWith("!") ? id.substring(1) : id, mask);
        }
        order = new ItemModelOrder(ids.toArray(String[]::new));
        uses = Map.copyOf(flags);
    }

    private BackpackRules(ItemModelOrder order, Map<String, Integer> flags) {
        this.order = order;
        this.uses = Map.copyOf(flags);
    }

    public BackpackRules withOrder(ItemModelOrder next) { return new BackpackRules(next, uses); }

    public BackpackRules toggle(String id, int flag) {
        var flags = new HashMap<>(uses);
        flags.put(id, mask(id) ^ flag);
        return new BackpackRules(order.including(java.util.List.of(id)), flags);
    }

    public int mask(String id) { return uses.getOrDefault(id, CRAFT | MINE); }

    public boolean allows(String id, int use) {
        return id != null && !id.isBlank() && order.enabled(id) && (mask(id) & PRIVATE) == 0
                && (use == 0 || (mask(id) & use) != 0);
    }

    public String[] save() {
        String[] lines = order.save();
        for (int i = 0; i < lines.length; i++) lines[i] += "|" + mask(order.models().get(i));
        return lines;
    }
}
