package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.time.LocalTime;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Player-visible receipts. Client thread only, independent of diagnostic recording and of inventory accounting. */
public final class ItemMovements {
    private ItemMovements() {}

    public enum Status {
        PLANNED("计划", "Planned"), CONFIRMED("已确认", "Confirmed"), SKIPPED("跳过", "Skipped"),
        UNKNOWN("未确认", "Unconfirmed"), CANCELLED("已取消", "Cancelled");

        final String zh, en;
        Status(String zh, String en) { this.zh = zh; this.en = en; }
        public String label() { return zhEn(zh, en); }
    }

    public enum Action {
        FETCH("取料", "Fetch"), BORROW("借用", "Borrow"), USE("使用", "Use"), LOAD("投料", "Load"),
        TRANSFER("机器直送", "Machine transfer"), RECEIVE("收货", "Receive"), SUPPLY("玩家补齐", "Player supply"), PREVIOUS("旧产物", "Prior output"),
        FREE_SPACE("腾槽", "Make room"), STORE("归仓", "Store"),
        RESTORE("归还", "Return"), ORDER("订单", "Order");

        final String zh, en;
        Action(String zh, String en) { this.zh = zh; this.en = en; }
        public String label() { return zhEn(zh, en); }
    }

    public record Entry(LocalTime time, String order, String product, int stage, Status status, Action action,
                        ItemKey item, int amount, String from, String to, String detail) {
        boolean matches(String filter, String term) {
            if (filter != null && !filter.equals(order)) return false;
            return term.isEmpty() || contains(item.displayName, term) || contains(item.registryId, term)
                    || contains(order, term);
        }

        private static boolean contains(String value, String term) {
            return value != null && value.toLowerCase(Locale.ROOT).contains(term);
        }
    }

    static final int LIMIT = 4096;
    private static final ArrayDeque<Entry> entries = new ArrayDeque<>();
    private static long revision, confirmedRevision;
    private static Order current;

    static final class Order {
        final String id;
        final ItemKey product;
        final OrderTransfers transfers = new OrderTransfers();
        int stage = -1;
        java.util.List<com.gtnhrts.production.recipe.ProductionPlan.PlannedStage> stages = java.util.List.of();

        // 从订单累计账读取，避免历史明细轮换、别单投料或同单不相关工序改变本工序产量。
        long downstreamLoads(int source, ItemKey item) {
            long amount = 0;
            for (var row : transfers.totals.entrySet()) {
                var k = row.getKey();
                if (k.action() != Action.LOAD || k.stage() < 0 || k.stage() >= stages.size()
                        || !item.equals(k.item())) continue;
                var next = stages.get(k.stage());
                if (next.dependsOn.contains(source) && next.consumedInputs.containsKey(item))
                    amount += row.getValue();
            }
            return amount;
        }

        Order(String id, ItemKey product) {
            this.id = id == null ? "" : id;
            this.product = product;
        }

        /** 故障摘要先列当前工序的累计实收，再附最近几笔明细。即使点击记录已轮换，累计数仍在。 */
        String diagnostic() {
            if (stage < 0) return "";
            var out = new StringBuilder();
            for (var row : transfers.totals.entrySet()) {
                var k = row.getKey();
                if (out.length() >= 2400) break;
                if (k.stage() != stage) continue;
                out.append("工序 ").append(stage + 1).append(" 已确认合计 ").append(k.action())
                        .append(" @").append(k.pos()).append(' ').append(k.item().canonicalKey())
                        .append(' ').append(row.getValue()).append(k.item().isFluid() ? "L" : "件").append('\n');
            }
            if (id.isEmpty()) return out.toString();
            int count = 0;
            for (var row : entries) {
                if (row.stage != stage || !id.equals(row.order) || row.status != Status.CONFIRMED
                        || row.amount <= 0) continue;
                out.append("订单明细 ").append(row.time).append(' ').append(row.action).append(' ')
                        .append(row.item.canonicalKey()).append(' ').append(row.amount)
                        .append(row.item.isFluid() ? "L " : "件 ").append(row.from).append(" -> ").append(row.to)
                        .append(' ').append(row.detail).append('\n');
                if (++count == 6) break;
            }
            return out.toString();
        }

        static Action manualAction(BlockPos3 port, boolean input) {
            return input ? Action.LOAD : port == null ? Action.SUPPLY : Action.RECEIVE;
        }

        void machineTransfer(ActiveMachineRun from, ActiveMachineRun to, int amount) {
            var key = from.stage.recipe.primaryOutput;
            int previous = stage;
            stage = from.stage.stageIndex;
            try {
                transfers.add(stage, Action.TRANSFER, to.assignedStation.pos, key, amount);
                append(this, Status.CONFIRMED, Action.TRANSFER, key, amount, at(from.assignedStation.pos, -1),
                        at(to.assignedStation.pos, -1), to.assignedStation.displayName);
            } finally {
                stage = previous;
            }
        }

        void playerTransfer(int index, BlockPos3 port, ItemKey item, int amount, boolean input) {
            String source = port == null ? zhEn("玩家补齐", "Supplied by player") : at(port, -1);
            int previous = stage;
            stage = index;
            try {
                append(this, Status.CONFIRMED, manualAction(port, input), item, amount,
                        input ? bag(-1) : source, input ? source : bag(-1), zhEn("玩家操作", "Player action"));
            } finally {
                stage = previous;
            }
        }

        void cancel() {
            append(this, Status.CANCELLED, Action.ORDER, product, 0, "", "",
                    zhEn("取消后机器可能继续运行，尚未收货的物品未作归仓确认",
                            "Machines may keep running. Uncollected outputs are not counted as returns."));
        }
    }

    static Order activeOrder() { return current; }

    static Order enter(Order order) {
        var previous = current;
        current = order;
        return previous;
    }

    static void clear() {
        current = null;
        entries.clear();
        lastSpent.clear();
        received.clear();
        loaded.clear();
        revision++;
    }

    public static long revision() { return revision; }
    public static long confirmedRevision() { return confirmedRevision; }

    // Machine custody may outlive the display journal, including during large multiblock runs.
    private static final java.util.Map<ItemKey, Long> lastSpent = new java.util.HashMap<>();
    private static final java.util.Map<ItemKey, Long> received = new java.util.HashMap<>();

    private static final java.util.Map<ItemKey, Long> loaded = new java.util.HashMap<>();
    static long loadedTotal(ItemKey item) { return loaded.getOrDefault(item, 0L); }

    /** Include other jobs, manual receipts, withdrawals and previous batches, even after the log rotates. */
    public static long receivedTotal(ItemKey item) { return received.getOrDefault(item, 0L); }
    private static long spentRevision;
    public static long spentRevision() { return spentRevision; }

    private static boolean spends(Action action) {
        return action == Action.LOAD || action == Action.USE || action == Action.STORE || action == Action.RESTORE;
    }

    /** 只数已确认支出，取货改记借用时不会把更早的支出再次算入。 */
    public static boolean spentSince(long since, ItemKey item) {
        return lastSpent.getOrDefault(item, 0L) > since;
    }

    /** Newest first. Search is performed on a snapshot when building the list, never per frame. */
    public static List<Entry> rows(String order, String query) {
        var term = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        return entries.stream().filter(e -> e.matches(order, term)).toList();
    }

    /** Latest acknowledged destination for the selected item. Intentions and canceled orders never move it. */
    public static Entry lastConfirmed(List<Entry> rows, ItemKey item) {
        if (item == null) return null;
        for (var entry : rows)
            if (entry.status == Status.CONFIRMED && entry.amount > 0 && !entry.to.isBlank()
                    && entry.item.equals(item)) return entry;
        return null;
    }

    public static String slot(String place, int slot) {
        return slot < 0 ? place : place + " #" + (slot + 1);
    }

    public static String bag(int slot) { return slot(zhEn("背包", "Inventory"), slot); }

    public static String at(BlockPos3 pos, int index) {
        if (pos == null) return zhEn("随身合成", "Hand crafting");
        if (WorldStation.AE2_WIRELESS_POS.equals(pos)) return zhEn("AE 无线终端", "Wireless ME terminal");
        if (WorldStation.isVirtualBackpackPos(pos)) return zhEn("便携背包", "Portable storage");
        return slot(pos.toString(), index);
    }

    /** A loan annotates the withdrawal just acknowledged. It is not a second physical transfer. */
    static void loan(ItemKey item, int amount, BlockPos3 pos, int source, int destination) {
        var last = entries.peekFirst();
        var from = at(pos, source);
        if (last != null && last.status == Status.CONFIRMED && last.action == Action.FETCH
                && last.from.equals(from) && last.item.matches(item) && last.amount == amount
                && current != null && last.order.equals(current.id)) entries.removeFirst();
        move(Action.BORROW, item, amount, from, bag(destination));
    }

    public static void machine(Action action, ItemKey item, int amount, boolean loading, BlockPos3 pos, int slot, int player) {
        if (amount > 0 && pos != null && item != null)
            com.gtnhrts.world.StationRegistry.get().rememberMove(pos, item, loading ? amount : -amount, true);
        confirmedAt(action, pos, item, amount);
        String machine = at(pos, slot);
        String bag = bag(player);
        move(action, item, amount, loading ? bag : machine, loading ? machine : bag);
    }

    public static void confirmedAt(Action action, BlockPos3 pos, ItemKey item, int amount) {
        if (current != null) current.transfers.add(current.stage, action, pos, item, amount);
    }

    public static void move(Action action, ItemKey item, int amount, String from, String to) {
        if (amount > 0) record(Status.CONFIRMED, action, item, amount, from, to, "");
    }

    public static void record(Status status, Action action, ItemKey item, int amount, String from, String to, String detail) {
        append(current, status, action, item, amount, from, to, detail);
    }

    private static void append(Order order, Status status, Action action, ItemKey item, int amount,
                               String from, String to, String detail) {
        if (item == null) return;
        if (status == Status.CONFIRMED && amount > 0) {
            confirmedRevision++;
            if (action == Action.LOAD) loaded.merge(item, (long) amount, Long::sum);
            if (spends(action)) lastSpent.put(item, ++spentRevision);
            else if (action == Action.FETCH || action == Action.RECEIVE || action == Action.SUPPLY || action == Action.PREVIOUS
                    || action == Action.BORROW) received.merge(item, (long) amount, Long::sum);
        }
        if (entries.size() == LIMIT) entries.removeLast();
        entries.addFirst(new Entry(LocalTime.now(), order == null ? "" : order.id,
                order == null || order.product == null ? "" : order.product.displayName,
                order == null ? -1 : order.stage, status, action, item, amount, from, to, detail));
        revision++;
    }
}
