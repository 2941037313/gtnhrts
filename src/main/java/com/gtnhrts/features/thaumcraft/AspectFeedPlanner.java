package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.production.recipe.ItemKey;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/** 已扣掉现有源质的缺口 → 按实际投放顺序排列的完整用料。每件物品只消耗一次库存。 */
public final class AspectFeedPlanner {
    private AspectFeedPlanner() {}

    // 搜索发生在客户端线程。超出预算时只返回已验证完整可执行的方案，绝不执行半份计划。
    private static final int MAX_TRANSITIONS = 60_000;
    private static final int MAX_STATES = 8_192;
    private static final int MAX_ITEMS = 4_096;

    /** 授权仅针对还缺少的要素，副产物可以抵扣，不能反过来成为投料理由。 */
    static boolean allows(ItemKey key, Map<String, Integer> yields, Map<String, Integer> deficit,
                          Map<String, Set<ItemKey>> selections) {
        if (key == null || yields == null || deficit == null || selections == null) return false;
        for (var e : deficit.entrySet()) {
            if (positive(e.getValue()) > 0 && positive(yields.get(e.getKey())) > 0
                    && selections.getOrDefault(e.getKey(), Set.of()).contains(key)) return true;
        }
        return false;
    }

    /**
     * 先最小化实际消耗件数，再最小化未用要素总点数（含配方以外的要素）。
     * 以库存上限、各要素最大单件产量和单件总产量剪枝。相同缺口但稀缺物品剩余不同，不能合并状态。
     */
    public static List<ItemKey> plan(Map<String, Integer> deficit, Map<ItemKey, Integer> stock,
                                     Map<ItemKey, Map<String, Integer>> aspects, Map<String, Set<ItemKey>> selections) {
        if (deficit == null || stock == null || aspects == null || selections == null || selections.isEmpty()) {
            return List.of();
        }
        List<String> tags = deficit.keySet().stream()
                .filter(t -> t != null && !t.isEmpty() && positive(deficit.get(t)) > 0).sorted().toList();
        if (tags.isEmpty()) return List.of();
        int n = tags.size();
        int[] need = tags.stream().mapToInt(deficit::get).toArray();
        int[] best = new int[n];
        long[] capacity = new long[n];
        long bestTotal = 0;
        List<Candidate> choices = new ArrayList<>();
        List<Integer> limited = new ArrayList<>();
        for (var e : stock.entrySet()) {
            ItemKey key = e.getKey();
            int count = positive(e.getValue());
            if (count == 0 || !AspectSelectionStore.concrete(key)
                    || Tc4CrucibleAutoController.CruciblePlanner.isProtectedFeedItem(key, null)) continue;
            Map<String, Integer> values = aspects.get(key);
            if (!allows(key, values, deficit, selections)) continue;
            int[] amounts = new int[n];
            boolean[] enabled = new boolean[n];
            int maxUses = 0;
            long useful = 0;
            for (int i = 0; i < n; i++) {
                String tag = tags.get(i);
                int amount = amounts[i] = positive(values.get(tag));
                if (amount == 0) continue;
                useful += Math.min(amount, need[i]);
                best[i] = Math.max(best[i], amount);
                if (selections.getOrDefault(tag, Set.of()).contains(key)) {
                    enabled[i] = true;
                    maxUses = Math.max(maxUses, ceil(need[i], amount));
                }
            }
            bestTotal = Math.max(bestTotal, useful);
            for (int i = 0; i < n; i++) {
                capacity[i] = Math.min(need[i], capacity[i] + (long) amounts[i] * Math.min(maxUses, count));
            }
            // 即使只用这一种材料，达到上限后它的所有已授权要素也一定满足了。
            int slot = -1;
            if (count < maxUses) {
                slot = n + limited.size();
                limited.add(count);
            }
            long total = values.values().stream().mapToLong(AspectFeedPlanner::positive).sum();
            choices.add(new Candidate(key, amounts, enabled, total, slot));
        }
        if (choices.isEmpty()) return List.of();
        for (int i = 0; i < n; i++) if (capacity[i] < need[i]) return List.of();
        choices.sort(Comparator.comparing(c -> c.key.canonicalKey()));
        int[] initial = Arrays.copyOf(need, n + limited.size());
        for (int i = 0; i < limited.size(); i++) initial[n + i] = limited.get(i);
        return search(choices, initial, best, bestTotal);
    }

    private record Candidate(ItemKey key, int[] amounts, boolean[] enabled, long total, int slot) {
        long gain(int[] left) {
            if (slot >= 0 && left[slot] == 0) return 0;
            boolean allowed = false;
            long used = 0;
            for (int i = 0; i < amounts.length; i++) {
                if (left[i] > 0 && enabled[i]) allowed = true;
                used += Math.min(left[i], amounts[i]);
            }
            return allowed ? used : 0;
        }

        State consume(int[] left) {
            int[] next = left.clone();
            for (int i = 0; i < amounts.length; i++) next[i] = Math.max(0, left[i] - amounts[i]);
            if (slot >= 0) next[slot]--;
            return new State(next);
        }
    }

    private record State(int[] left) {
        @Override public boolean equals(Object obj) { return obj instanceof State s && Arrays.equals(left, s.left); }
        @Override public int hashCode() { return Arrays.hashCode(left); }
    }

    private record Node(State state, Node parent, ItemKey item, int count, long waste,
                        long bound, long missing, int sequence) {
        boolean betterThan(Node other) {
            return other == null || count < other.count || count == other.count && waste < other.waste;
        }

        List<ItemKey> result() {
            List<ItemKey> result = new ArrayList<>(count);
            for (Node p = this; p.parent != null; p = p.parent) result.add(p.item);
            Collections.reverse(result);
            return List.copyOf(result);
        }
    }

    /** A* 的件数下界不高估，浪费只增不减；预算内首个出队的完整方案即为最优。 */
    private static List<ItemKey> search(List<Candidate> choices, int[] initial, int[] best, long bestTotal) {
        long missing = 0;
        for (int i = 0; i < best.length; i++) missing += initial[i];
        Node start = new Node(new State(initial), null, null, 0, 0,
                lowerBound(initial, missing, best, bestTotal), missing, 0);
        if (start.bound > MAX_ITEMS) return List.of();
        PriorityQueue<Node> queue = new PriorityQueue<>(Comparator.comparingLong(Node::bound)
                .thenComparingLong(Node::waste).thenComparingLong(Node::missing).thenComparingInt(Node::sequence));
        queue.add(start);
        Map<State, Node> seen = new HashMap<>();
        seen.put(start.state, start);
        int limit = Math.min(MAX_STATES, 1_000_000 / initial.length);
        int attempts = 0;
        Node complete = null;
        while (!queue.isEmpty()) {
            Node cur = queue.remove();
            if (cur.missing == 0) return cur.result();
            if (seen.get(cur.state) != cur) continue;
            for (Candidate choice : choices) {
                if (++attempts > MAX_TRANSITIONS || seen.size() >= limit) {
                    return complete != null ? complete.result() : greedy(choices, initial, missing);
                }
                long used = choice.gain(cur.state.left);
                if (used == 0) continue;
                State next = choice.consume(cur.state.left);
                long remaining = cur.missing - used;
                long bound = cur.count + 1L + lowerBound(next.left, remaining, best, bestTotal);
                if (bound > MAX_ITEMS || complete != null && bound > complete.count) continue;
                Node child = new Node(next, cur, choice.key, cur.count + 1,
                        cur.waste + choice.total - used, bound, remaining, attempts);
                if (!child.betterThan(seen.get(next))) continue;
                if (remaining == 0 && child.betterThan(complete)) complete = child;
                seen.put(next, child);
                queue.add(child);
            }
        }
        return List.of();
    }

    private static long lowerBound(int[] left, long missing, int[] best, long bestTotal) {
        long required = (missing + bestTotal - 1) / bestTotal;
        for (int i = 0; i < best.length; i++) required = Math.max(required, ceil(left[i], best[i]));
        return required;
    }

    private static List<ItemKey> greedy(List<Candidate> choices, int[] left, long missing) {
        List<ItemKey> result = new ArrayList<>();
        int attempts = 0;
        while (missing > 0 && result.size() < MAX_ITEMS) {
            Candidate winner = null;
            long most = 0;
            for (Candidate choice : choices) {
                if (++attempts > MAX_TRANSITIONS) return List.of();
                long gain = choice.gain(left);
                if (gain > most || gain == most && winner != null && choice.total < winner.total) {
                    winner = choice;
                    most = gain;
                }
            }
            if (winner == null) return List.of();
            left = winner.consume(left).left;
            missing -= most;
            result.add(winner.key);
        }
        return missing == 0 ? List.copyOf(result) : List.of();
    }

    private static int ceil(int value, int per) { return (int) ((value + (long) per - 1) / per); }
    private static int positive(Integer value) { return value == null ? 0 : Math.max(0, value); }
}
