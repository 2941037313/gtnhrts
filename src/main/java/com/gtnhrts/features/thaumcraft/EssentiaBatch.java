package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.AlembicSnapshot;
import com.gtnhrts.world.BlockPos3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 一份炼金炉投料。按蒸馏器坐标核对增量，保留未凑够本次注魔的源质。 */
final class EssentiaBatch {
    static final int MAX_VIS = 50;
    private final Map<BlockPos3, AlembicSnapshot> seen = new LinkedHashMap<>();
    private final Set<BlockPos3> protectedStock = new HashSet<>();
    private final Set<BlockPos3> previousColumn = new HashSet<>();
    private final Map<String, Integer> expected;
    private final Map<String, Integer> demand;
    private int idleTicks;

    private EssentiaBatch(Map<String, Integer> outputs, Map<String, Integer> demand) {
        this.expected = new HashMap<>(outputs);
        this.demand = new HashMap<>(demand);
    }

    static EssentiaBatch start(List<AlembicSnapshot> column, Map<String, Integer> outputs,
                               Map<String, Integer> demand, Map<BlockPos3, AlembicSnapshot> pooled) {
        if (column.isEmpty() || outputs.isEmpty()) return null;
        int total = 0;
        for (var part : outputs.entrySet()) {
            if (part.getKey().isEmpty() || part.getValue() <= 0 || part.getValue() > MAX_VIS - total) return null;
            total += part.getValue();
        }
        var batch = new EssentiaBatch(outputs, demand);
        boolean receiver = false;
        for (AlembicSnapshot a : column) {
            if (a.amount > a.maxAmount || batch.seen.put(a.pos, a) != null) return null;
            if (a.amount > 0 && !sameStock(pooled.get(a.pos), a)) {
                // 炉子先把同类源质送进未满的蒸馏器。空罐右键会把新旧两份一起抽走。
                if (a.amount < a.maxAmount && outputs.containsKey(a.aspectTag)) return null;
                batch.protectedStock.add(a.pos);
            } else if (a.amount < a.maxAmount && (a.aspectTag.isEmpty() || outputs.containsKey(a.aspectTag))) {
                receiver = true;
            }
        }
        return receiver ? batch : null;
    }

    static boolean sameStock(AlembicSnapshot a, AlembicSnapshot b) {
        return a != null && b != null && a.pos.equals(b.pos) && a.amount == b.amount
                && a.maxAmount == b.maxAmount && a.aspectTag.equals(b.aspectTag);
    }

    static boolean keepPooling(AlembicSnapshot pooled, AlembicSnapshot now, int needed, List<AlembicSnapshot> nearby) {
        if (!sameStock(pooled, now) || now.amount <= 0 || now.amount >= Math.min(needed, now.maxAmount)) return false;
        // 规划时会扣掉所有获准的蒸馏器。同种已经够用时，不能让多座炼金炉彼此等待。
        return Tc4InfusionAutoController.InfusionPlanner.amountInAlembics(nearby, now.aspectTag) < needed;
    }

    /** 换炉时连同前一座炉子凑下的余量一起收尾。另一座炉子新出的量不能记在当前投料上。 */
    void includeEarlier(AlembicSnapshot earlier) {
        if (seen.putIfAbsent(earlier.pos, earlier) == null) previousColumn.add(earlier.pos);
    }

    Iterable<BlockPos3> positions() {
        return seen.keySet();
    }

    /** 同一份原料的每一点只能登记一次。外部抽取、替换和额外投料都不计作本次产出。 */
    boolean observe(List<AlembicSnapshot> column) {
        if (column.size() != seen.size()) return false;
        idleTicks++;
        for (AlembicSnapshot a : column) {
            AlembicSnapshot old = seen.get(a.pos);
            if (sameStock(old, a)) continue;
            if (old == null || a.maxAmount != old.maxAmount || protectedStock.contains(a.pos) || previousColumn.contains(a.pos)
                    || a.amount > a.maxAmount || a.amount < old.amount
                    || old.amount > 0 && !old.aspectTag.equals(a.aspectTag)) return false;
            int increase = a.amount - old.amount;
            int left = expected.getOrDefault(a.aspectTag, 0);
            if (increase > left) return false;
            if (increase > 0) {
                if (left == increase) expected.remove(a.aspectTag);
                else expected.put(a.aspectTag, left - increase);
                idleTicks = 0;
            }
            seen.put(a.pos, a);
        }
        return true;
    }

    boolean needsJar(String aspect) {
        return demand.getOrDefault(aspect, 0) > 0;
    }

    /** 祭坛不能从玻璃安瓿吸取源质，给本批仍在积攒或尚未取出的主料各留一只罐。 */
    boolean reserveForMatrix(int emptyJars) {
        if (emptyJars <= 0) return false;
        int needed = 0;
        for (var entry : demand.entrySet()) {
            String tag = entry.getKey();
            if (entry.getValue() > 0 && (expected.containsKey(tag) || available(tag) > 0)) needed++;
        }
        return needed >= emptyJars;
    }

    private int available(String tag) {
        int total = 0;
        for (AlembicSnapshot a : seen.values()) {
            if (!protectedStock.contains(a.pos) && tag.equals(a.aspectTag)) total += a.amount;
        }
        return total;
    }

    private boolean stillAccumulating() {
        for (var need : demand.entrySet()) {
            int total = available(need.getKey()) + expected.getOrDefault(need.getKey(), 0);
            if (total > 0 && total < need.getValue()) return true;
        }
        return false;
    }

    /** 主料仍需下次蒸馏时，副产物也先攒整安瓿。最后一份、满载或堵塞时立即清出零头。 */
    AlembicSnapshot nextDraw(int bufferedVis) {
        AlembicSnapshot enough = null, blocked = null;
        // 正常输出最长间隔为 40 tick。剩余种类没有位置时，空出一个本任务的蒸馏器。
        boolean stalled = bufferedVis > 0 && !expected.isEmpty() && idleTicks >= 60;
        boolean pooling = !stalled && stillAccumulating();
        for (AlembicSnapshot a : seen.values()) {
            if (a.amount <= 0 || protectedStock.contains(a.pos)) continue;
            boolean full = a.amount >= a.maxAmount;
            if (!full && expected.containsKey(a.aspectTag)) continue;
            if (!needsJar(a.aspectTag)) {
                if (!pooling || full || EssentiaContainers.fitsPhials(a.amount, false)) return a;
                continue;
            }
            if (full || available(a.aspectTag) >= demand.get(a.aspectTag)) enough = a;
            else if (blocked == null || a.amount > blocked.amount) blocked = a;
        }
        if (enough != null) return enough;
        return stalled ? blocked : null;
    }

    /** 背包与方块两端均核对成功之后才入账。之后可在该位置接收另一种源质。 */
    void drawn(AlembicSnapshot before, int amount) {
        if (!sameStock(seen.get(before.pos), before) || protectedStock.contains(before.pos)
                || amount <= 0 || amount > before.amount) throw new IllegalStateException("Invalid alembic receipt");
        int left = before.amount - amount;
        seen.put(before.pos, new AlembicSnapshot(before.pos, left == 0 ? "" : before.aspectTag,
                left, before.maxAmount, before.aboveFurnace));
        demand.computeIfPresent(before.aspectTag, (tag, need) -> Math.max(0, need - amount));
        idleTicks = 0;
    }

    boolean finished(int bufferedVis) {
        return bufferedVis == 0 && expected.isEmpty() && nextDraw(bufferedVis) == null;
    }

    boolean timedOut() {
        // 50 点的单份物品本身可能就需要 500 tick 熔炼，不能按整单启动时刻截断后续出料。
        return idleTicks > 720;
    }

    void savePool(Map<BlockPos3, AlembicSnapshot> pooled) {
        for (AlembicSnapshot a : seen.values()) {
            if (a.amount > 0 && !protectedStock.contains(a.pos)) pooled.put(a.pos, a);
            else pooled.remove(a.pos);
        }
    }
}
