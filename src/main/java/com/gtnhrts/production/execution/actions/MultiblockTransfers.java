package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.TransferBalance;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** 每次只核对一个物理端口。方向约定为投料时玩家减少、机器增加，收货时相反。 */
final class MultiblockTransfers {
    private MultiblockTransfers() {}

    static final int WAIT_TICKS = 40;

    enum Port { INPUT_BUS, OUTPUT_BUS, INPUT_HATCH, OUTPUT_HATCH }

    static boolean sameWindow(Object link, Object currentLink, Object window, Object currentWindow,
                              int number, int currentNumber, boolean playerOwned) {
        return link != null && link == currentLink && window != null && window == currentWindow
                && number > 0 && number == currentNumber && !playerOwned;
    }

    static boolean attached(WorldStation member, BlockPos3 pos, Port port) {
        if (pos == null || pos.equals(member.pos)) return false;
        return switch (port) {
            case INPUT_BUS -> member.inputBuses.contains(pos);
            case OUTPUT_BUS -> member.outputBuses.contains(pos);
            case INPUT_HATCH -> member.inputHatches.contains(pos);
            case OUTPUT_HATCH -> member.outputHatches.contains(pos);
        };
    }

    static boolean verifiedOwners(List<WorldStation> members, BlockPos3 pos, Port port,
                                  Predicate<WorldStation> verify) {
        boolean found = false;
        for (WorldStation member : members) {
            if (member.pos.equals(pos)) return false;
            if (!attached(member, pos, port)) continue;
            if (!verify.test(member)) return false;
            found = true;
        }
        return found;
    }

    /** 四联高炉可在同一订单内共仓。只要有本单之外的控制器或无法确认空闲，就不抽走它的料。 */
    static boolean idleInputOwners(List<WorldStation> members, BlockPos3 hatch,
                                   java.util.Set<BlockPos3> bound, Predicate<WorldStation> idle) {
        return verifiedOwners(members, hatch, Port.INPUT_HATCH, idle)
                && bound.stream().allMatch(p -> members.stream().anyMatch(m ->
                        m.pos.equals(p) && attached(m, hatch, Port.INPUT_HATCH)));
    }

    /** 允许自动整理和消耗，不允许在另一条总线发现同种料就认作已投。 */
    static boolean accountedFor(Map<ItemKey, Integer> previous, Map<ItemKey, Integer> current) {
        for (var item : current.entrySet()) {
            if (item.getKey() == null || item.getValue() <= 0
                    || item.getValue() > previous.getOrDefault(item.getKey(), 0)) return false;
        }
        return true;
    }

    /** A fast recipe may start and finish before its activity flag reaches the client. */
    static boolean matched(int requested, int playerDelta, int portDelta, boolean witnessed, int batchSize) {
        return matched(requested, playerDelta, portDelta, witnessed, batchSize, 0);
    }

    static boolean matched(int requested, int playerDelta, int portDelta, boolean witnessed, int batchSize,
                           int confirmedTopUpLimit) {
        if (playerDelta > requested)
            return witnessed && requested > 0 && playerDelta <= confirmedTopUpLimit && portDelta <= requested;
        return new TransferBalance(requested, playerDelta, portDelta)
                .withProcessing(witnessed ? playerDelta : 0, batchSize) > 0;
    }

    static boolean matchedFluid(int requested, int amount, int witnessed, int movement, boolean pouring,
                                boolean shared, boolean active, int batchSize) {
        if (amount <= 0 || amount != witnessed) return false;
        // 私有输出仓只按已验证的容器装量变化记账，副产液可能没有固定批量。
        if (!shared && !pouring) return true;
        // 同一窗口的空满容器转换已证实投量，管道和其他控制器可同时改变仓内液位。
        if (pouring && (shared || active)) return amount <= requested;
        return matched(requested, amount, movement, !shared || active, batchSize);
    }

    static boolean mayBatchDrain(boolean planned, int stack, int room, int unitMb, int available, int needed) {
        // 并发产液可在发包后填满整叠，不能以此刻仓内存量替代可用空容器数上限。
        return planned && stack > 1 && stack <= room && unitMb > 0
                && (long) stack * unitMb <= Math.min(available, needed);
    }

    enum Circuit { READY, SEND, WAIT, HOLD }

    static Circuit circuit(int required, int actual, boolean hasSlot, boolean sent, int waited) {
        int target = required > 0 ? required : -1;
        if (target > 24 || (!hasSlot && (target > 0 || actual > 0 || sent))) return Circuit.HOLD;
        if ((actual > 0 ? actual : -1) == target) return Circuit.READY;
        if (!sent) return Circuit.SEND;
        return waited < WAIT_TICKS ? Circuit.WAIT : Circuit.HOLD;
    }
}
