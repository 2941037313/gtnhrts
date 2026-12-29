package com.gtnhrts.interaction.click;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;

/** 左键整堆、右键取半/放一。只在两个已选槽间搜索，允许暂取多件再退回。 */
public final class StackTransferPlan {
    private StackTransferPlan() {}

    public record Step(boolean fromSource, int button, int source, int target, int cursor) {}

    /** Every edge is one ordinary click. The cursor follows from conservation of the initial stock. */
    public static List<Step> shortest(int source, int target, int amount, int sourceLimit, int targetLimit) {
        return shortest(source, target, amount, sourceLimit, targetLimit, true);
    }

    static List<Step> shortest(int source, int target, int amount, int sourceLimit, int targetLimit, boolean canReturn) {
        if (sourceLimit > 64 || targetLimit > 64 || amount <= 0 || source < amount || source > sourceLimit
                || target < 0 || target + amount > targetLimit) return List.of();
        // 整叠或向上取半正好满足需求时，两次点击已是最短路径，无需分配搜索表。
        int half = (source + 1) / 2;
        if (amount == source || amount == half) {
            return List.of(new Step(true, amount == source ? 0 : 1, source, target, 0),
                    new Step(false, 0, source - amount, target, amount));
        }
        int total = source + target;
        int width = targetLimit - target + 1;
        int start = source * width;
        int goal = (source - amount) * width + amount;
        int[] parent = new int[(source + 1) * width];
        Arrays.fill(parent, -1);
        byte[] action = new byte[parent.length];
        int[] queue = new int[parent.length];
        int end = 0;
        queue[end++] = start;
        parent[start] = start;
        for (int i = 0; i < end && parent[goal] < 0; i++) {
            int state = queue[i], a = state / width, b = target + state % width;
            int held = total - a - b;
            for (byte click = 0; click < 4; click++) {
                boolean src = click < 2, left = click % 2 == 0;
                int n = src ? a : b;
                int limit = src ? sourceLimit : targetLimit;
                int delta = held == 0 ? -(left ? n : (n + 1) / 2)
                        : Math.min(left ? held : 1, limit - n);
                // An input bus or machine can consume a deposit immediately. Never take back from it.
                if (!canReturn && !src && (delta < 0 || b + delta > target + amount)) continue;
                // Never borrow the player's original stock or leave it in the source.
                if (delta == 0 || (src ? a + delta > source : b + delta < target)) continue;
                int next = state + (src ? delta * width : delta);
                if (parent[next] >= 0) continue;
                parent[next] = state;
                action[next] = click;
                queue[end++] = next;
            }
        }
        if (parent[goal] < 0) return List.of();
        var steps = new ArrayDeque<Step>();
        for (int at = goal; at != start; at = parent[at]) {
            int prev = parent[at], a = prev / width, b = target + prev % width;
            steps.addFirst(new Step(action[at] < 2, action[at] % 2, a, b, total - a - b));
        }
        return List.copyOf(steps);
    }
}
