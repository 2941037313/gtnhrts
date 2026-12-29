package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * S4 P2：电源安培预占登记表（纯 Java、内存）。
 *
 * <p>按 {@code worldKey + dim + sourcePos → (ticketId, amps, expiresAt)} 记录。规划时把
 * {@link #reservedMap(String, int, String, long)} 作为 {@code alreadyReservedAmps} 传给
 * {@link PowerPlanner}，避免两张 ticket 同时把同一个电源的安培额度算成空闲。</p>
 *
 * <ul>
 *   <li>活跃 ticket 的预占有过期时间（{@link PowerTicket#RESERVATION_TTL_MS}），管理器每 tick 刷新；
 *       超过 expiresAt 未刷新即自动清除（{@link #expire(long)}），避免占死。</li>
 *   <li>{@link #commit(String)} 把 DONE ticket 的预占转成「已用电网」的永久额度（会话内有效），
 *       新 ticket 不会再把已送电的安培当空闲。</li>
 *   <li>{@link #release(String)} 在取消/失败/重规划前释放该 ticket 的全部预占。</li>
 * </ul>
 *
 * <p>线程安全：所有公开方法 synchronized。管理器只在客户端主线程使用，但工具测试/外部读取更安全。</p>
 */
public final class PowerReservationRegistry {
    /** 一条预占（只读快照）。 */
    public static final class Entry {
        public final String ticketId;
        public final String worldKey;
        public final int dim;
        public final BlockPos3 sourcePos;
        public final int amps;
        public final long expiresAt;
        public final boolean committed;

        Entry(String ticketId, String worldKey, int dim, BlockPos3 sourcePos, int amps, long expiresAt,
              boolean committed) {
            this.ticketId = ticketId;
            this.worldKey = worldKey == null ? "" : worldKey;
            this.dim = dim;
            this.sourcePos = sourcePos;
            this.amps = amps;
            this.expiresAt = expiresAt;
            this.committed = committed;
        }

        public Entry withExpires(long newExpiresAt) {
            return new Entry(ticketId, worldKey, dim, sourcePos, amps, newExpiresAt, committed);
        }

        @Override
        public String toString() {
            return "Reservation{" + ticketId + " @" + sourcePos + " " + amps + "A"
                    + (committed ? " committed" : " expiresAt=" + expiresAt) + "}";
        }
    }

    private static final class Slot {
        String ticketId;
        String worldKey;
        int dim;
        BlockPos3 sourcePos;
        int amps;
        long expiresAt;
        boolean committed;

        Entry toEntry() {
            return new Entry(ticketId, worldKey, dim, sourcePos, amps, expiresAt, committed);
        }
    }

    private final List<Slot> slots = new ArrayList<>();

    private static boolean sameSource(Slot s, String worldKey, int dim, BlockPos3 sourcePos) {
        return s.dim == dim && s.sourcePos.equals(sourcePos)
                && (worldKey == null ? "" : worldKey).equals(s.worldKey);
    }

    private boolean live(Slot s, long now) {
        return s.committed || s.expiresAt > now;
    }

    private void purgeExpired(long now) {
        for (int i = slots.size() - 1; i >= 0; i--) {
            Slot s = slots.get(i);
            if (!s.committed && s.expiresAt <= now) slots.remove(i);
        }
    }

    /** 清除所有已过期的未提交预占；返回清除条数。 */
    public synchronized int expire(long now) {
        int before = slots.size();
        purgeExpired(now);
        return before - slots.size();
    }

    public synchronized int releaseExpired(long now) {
        return expire(now);
    }

    /**
     * 为 ticket 预占某电源的安培数（不设容量上限；替换该 ticket 在同一电源上的旧预占）。
     * {@code expiresAt} 是绝对毫秒时间戳。
     */
    public synchronized boolean reserve(String worldKey, int dim, String ticketId, BlockPos3 sourcePos,
                                        int amps, long expiresAt, long now) {
        return reserve(worldKey, dim, ticketId, sourcePos, amps, expiresAt, 0, now);
    }

    /**
     * 带容量上限的预占：其它 ticket 在同一电源上的有效预占 + 本次 amps 不得超过 {@code capAmps}
     * （{@code capAmps <= 0} 表示不限）。同一 ticket 的旧预占会被替换（不重复计数）。
     *
     * @return true = 已预占；false = 参数无效或会超过 capAmps（不修改任何条目）
     */
    public synchronized boolean reserve(String worldKey, int dim, String ticketId, BlockPos3 sourcePos,
                                        int amps, long expiresAt, int capAmps, long now) {
        if (ticketId == null || ticketId.isEmpty() || sourcePos == null || amps <= 0) return false;
        String key = worldKey == null ? "" : worldKey;
        purgeExpired(now);
        int others = 0;
        for (Slot s : slots) {
            if (s.ticketId.equals(ticketId)) continue;
            if (!sameSource(s, key, dim, sourcePos)) continue;
            if (!live(s, now)) continue;
            others += s.amps;
        }
        if (capAmps > 0 && (long) others + (long) amps > (long) capAmps) return false;
        for (int i = slots.size() - 1; i >= 0; i--) {
            Slot s = slots.get(i);
            if (s.ticketId.equals(ticketId) && sameSource(s, key, dim, sourcePos)) slots.remove(i);
        }
        Slot slot = new Slot();
        slot.ticketId = ticketId;
        slot.worldKey = key;
        slot.dim = dim;
        slot.sourcePos = sourcePos;
        slot.amps = amps;
        slot.expiresAt = expiresAt;
        slot.committed = false;
        slots.add(slot);
        return true;
    }

    /** 该 ticket 的所有未提交预占续期到 {@code newExpiresAt}（已提交的不受影响）。 */
    public synchronized void refresh(String ticketId, long newExpiresAt) {
        if (ticketId == null) return;
        for (Slot s : slots) {
            if (!s.committed && s.ticketId.equals(ticketId)) s.expiresAt = newExpiresAt;
        }
    }

    /** 把 ticket 的所有预占转为永久（DONE：已是电网的一部分）。 */
    public synchronized void commit(String ticketId) {
        if (ticketId == null) return;
        for (Slot s : slots) {
            if (s.ticketId.equals(ticketId)) {
                s.committed = true;
                s.expiresAt = Long.MAX_VALUE;
            }
        }
    }

    /** 释放该 ticket 的全部预占（取消/失败/重规划前）。返回释放条数。 */
    public synchronized int release(String ticketId) {
        if (ticketId == null) return 0;
        int removed = 0;
        for (int i = slots.size() - 1; i >= 0; i--) {
            if (slots.get(i).ticketId.equals(ticketId)) {
                slots.remove(i);
                removed++;
            }
        }
        return removed;
    }

    public synchronized void clear() {
        slots.clear();
    }

    /** 某 ticket 名下当前有效的预占快照（工具/测试用）。 */
    public synchronized List<Entry> entriesFor(String ticketId, long now) {
        List<Entry> out = new ArrayList<>();
        if (ticketId == null) return out;
        purgeExpired(now);
        for (Slot s : slots) if (s.ticketId.equals(ticketId)) out.add(s.toEntry());
        return out;
    }

    /** 某电源上被其它 ticket 占用的安培数（包括已提交的 DONE 额度；过期条目不计）。 */
    public synchronized int reservedByOthers(String worldKey, int dim, BlockPos3 sourcePos,
                                            String excludingTicketId, long now) {
        purgeExpired(now);
        String key = worldKey == null ? "" : worldKey;
        int sum = 0;
        for (Slot s : slots) {
            if (excludingTicketId != null && excludingTicketId.equals(s.ticketId)) continue;
            if (sameSource(s, key, dim, sourcePos)) sum += s.amps;
        }
        return sum;
    }

    /**
     * 某 world/dim 的所有有效预占（按电源聚合，排除 {@code excludingTicketId}），交给
     * {@link PowerPlanRequest.Builder#alreadyReservedAmps(Map)}。
     */
    public synchronized Map<BlockPos3, Integer> reservedMap(String worldKey, int dim, String excludingTicketId,
                                                            long now) {
        purgeExpired(now);
        String key = worldKey == null ? "" : worldKey;
        Map<BlockPos3, Integer> out = new LinkedHashMap<>();
        for (Slot s : slots) {
            if (s.dim != dim || !s.worldKey.equals(key)) continue;
            if (excludingTicketId != null && excludingTicketId.equals(s.ticketId)) continue;
            Integer old = out.get(s.sourcePos);
            out.put(s.sourcePos, old == null ? s.amps : old + s.amps);
        }
        return out;
    }

    /** 全部有效预占快照（测试/调试）。 */
    public synchronized List<Entry> snapshot(long now) {
        purgeExpired(now);
        List<Entry> out = new ArrayList<>(slots.size());
        for (Slot s : slots) out.add(s.toEntry());
        return Collections.unmodifiableList(out);
    }

    public synchronized int size(long now) {
        purgeExpired(now);
        return slots.size();
    }
}
