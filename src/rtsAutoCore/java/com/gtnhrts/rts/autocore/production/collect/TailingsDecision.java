package com.gtnhrts.rts.autocore.production.collect;

import com.gtnhrts.rts.api.plan.OutputPolicy;
import com.gtnhrts.rts.api.plan.TailingsDisposition;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Pure per-key disposition of observed tailings and catalysts; no disposition silently drops mass. */
public final class TailingsDecision {
    public enum Action { RETURN_TO_SOURCE, STORE_TO_OUTPUT, LEAVE_CONFIRMED, BLOCKED }

    public record Item(String key, int amount, Action action, String blockerCode) {
        public Item {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(blockerCode, "blockerCode");
            if (key.isBlank() || amount <= 0) throw new IllegalArgumentException("tailings key/amount");
            if (action == Action.BLOCKED && blockerCode.isEmpty()) {
                throw new IllegalArgumentException("blocked tailings needs a code");
            }
        }
    }

    public record Plan(List<Item> items, boolean resolved, String blockerCode) {
        public Plan {
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            Objects.requireNonNull(blockerCode, "blockerCode");
            if (resolved && !blockerCode.isEmpty()) throw new IllegalArgumentException("resolved carries no code");
            if (!resolved && blockerCode.isEmpty()) throw new IllegalArgumentException("unresolved needs a code");
        }

        public List<Item> actions() {
            return items.stream().filter(item -> item.action() != Action.LEAVE_CONFIRMED
                    && item.action() != Action.BLOCKED).toList();
        }
    }

    private TailingsDecision() {
    }

    public static Plan plan(Map<String, Integer> tailings, Map<String, Integer> catalysts, OutputPolicy policy,
            Set<String> leaveConfirmed) {
        Objects.requireNonNull(tailings, "tailings");
        Objects.requireNonNull(catalysts, "catalysts");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(leaveConfirmed, "leaveConfirmed");
        TreeMap<String, Integer> tail = positive(tailings, "tailings");
        TreeMap<String, Integer> cats = positive(catalysts, "catalysts");
        TreeSet<String> keys = new TreeSet<>();
        keys.addAll(tail.keySet());
        keys.addAll(cats.keySet());
        List<Item> items = new ArrayList<>();
        boolean pending = false;
        TailingsDisposition disposition = policy.tailings();
        for (String key : keys) {
            if (tail.containsKey(key) && cats.containsKey(key)) {
                items.add(new Item(key, Math.max(tail.get(key), cats.get(key)), Action.BLOCKED,
                        ReleaseGate.TAILINGS_UNRESOLVED));
                pending = true;
                continue;
            }
            if (cats.containsKey(key)) {
                // Catalysts are always recovered; LEAVE_CONFIRMED applies only to tailings.
                items.add(new Item(key, cats.get(key), Action.RETURN_TO_SOURCE, ""));
                pending = true;
                continue;
            }
            int amount = tail.get(key);
            switch (disposition) {
                case RETURN_TO_SOURCE -> {
                    items.add(new Item(key, amount, Action.RETURN_TO_SOURCE, ""));
                    pending = true;
                }
                case STORE_TO_OUTPUT -> {
                    items.add(new Item(key, amount, Action.STORE_TO_OUTPUT, ""));
                    pending = true;
                }
                case LEAVE_CONFIRMED -> {
                    if (leaveConfirmed.contains(key)) {
                        items.add(new Item(key, amount, Action.LEAVE_CONFIRMED, ""));
                    } else {
                        items.add(new Item(key, amount, Action.BLOCKED, ReleaseGate.TAILINGS_UNRESOLVED));
                        pending = true;
                    }
                }
            }
        }
        return new Plan(items, !pending, pending ? ReleaseGate.TAILINGS_UNRESOLVED : "");
    }

    private static TreeMap<String, Integer> positive(Map<String, Integer> source, String name) {
        TreeMap<String, Integer> copy = new TreeMap<>();
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), name + " key");
            Integer amount = Objects.requireNonNull(entry.getValue(), name + " value");
            if (key.isBlank() || amount < 0) throw new IllegalArgumentException(name + " key/amount");
            if (amount > 0) copy.put(key, amount);
        }
        return copy;
    }
}
