package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;

import java.util.ArrayDeque;
import java.util.Map;

/** Only closed inventory cycles count. A long sweep can keep growing without a limit. */
final class TransferLoopGuard {
    private record Move(BlockPos3 chest, boolean fetch, Map<ItemKey, Integer> before, Map<ItemKey, Integer> after) {}
    private final ArrayDeque<Move> recent = new ArrayDeque<>();
    private int actions, alternating;

    void progress() {
        recent.clear();
        actions = alternating = 0;
    }

    String record(BlockPos3 chest, boolean fetch, Map<ItemKey, Integer> before, Map<ItemKey, Integer> after) {
        ItemKey changed = null;
        var larger = fetch ? after : before;
        var smaller = fetch ? before : after;
        for (var entry : larger.entrySet()) {
            if (entry.getValue() > smaller.getOrDefault(entry.getKey(), 0)) {
                changed = entry.getKey();
                break;
            }
        }
        if (changed == null) return null;
        Move previous = recent.peekLast();
        if (previous != null && !previous.after.equals(before)) {
            progress();
            previous = null;
        }
        actions++;
        alternating = previous != null && previous.fetch != fetch && previous.chest.equals(chest)
                && previous.before.equals(after) ? alternating + 1 : 1;
        boolean opposite = false, closed = false;
        if (actions > 12) {
            for (var it = recent.descendingIterator(); it.hasNext();) {
                Move prev = it.next();
                opposite |= prev.fetch != fetch;
                if (opposite && prev.before.equals(after)) {
                    closed = true;
                    break;
                }
            }
        }
        recent.addLast(new Move(chest, fetch, Map.copyOf(before), Map.copyOf(after)));
        if (recent.size() > 32) recent.removeFirst();
        if (alternating < 6 && !closed) return null;
        return "检测到仓储存取无进展循环（" + changed.displayName + "，" + chest
                + "，连续搬运 " + actions + " 次），已安全停止，请核对背包空位与容器";
    }
}
