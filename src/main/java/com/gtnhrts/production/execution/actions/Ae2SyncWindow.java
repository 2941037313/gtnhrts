package com.gtnhrts.production.execution.actions;

import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Snapshot;
import com.gtnhrts.compat.UnifiedStorageBridge.StoredEntry;
import net.minecraft.inventory.Container;
import net.minecraft.item.Item;

import java.util.List;
import java.util.Objects;

/** AE2 没有末包标志。观察同一窗口的已收数据，类型变化后重新等待，数量变化可继续刷新。 */
public final class Ae2SyncWindow {
    public static final int MAX_TICKS = 120;
    private static final int MIN_TICKS = 25;
    private static final int SETTLE_TICKS = 16;
    private Object window;
    private int windowId;
    private int firstTick;
    private int lastTick;
    private int stableSince;
    private int size;
    private long signature;
    private long revision;
    private boolean fluidChannel;

    static long signature(List<StoredEntry> entries) {
        long result = 0;
        for (StoredEntry entry : entries) {
            var stack = entry.template;
            if (stack == null) continue;
            long type = ((long) Item.getIdFromItem(stack.getItem()) << 32)
                    ^ ((long) stack.getItemDamage() << 16) ^ Objects.hashCode(stack.getTagCompound());
            // 先混合再做交换律求和，避免两种物品同时替换而 ID 和相同。
            type = (type ^ (type >>> 33)) * 0xff51afd7ed558ccdL;
            type = (type ^ (type >>> 33)) * 0xc4ceb9fe1a85ec53L;
            result += type ^ (type >>> 33);
        }
        return result;
    }

    public void reset() {
        window = null;
        revision = 0;
        size = -1;
    }

    public boolean ready(int ticks, Container open, Ae2Snapshot snapshot) {
        if (open == null || snapshot == null || !snapshot.available()) {
            reset();
            return false;
        }
        // 通道设置包可独立于库存包到达。通道改变时不能沿用同一库存版本的旧签名。
        if (fluidChannel != snapshot.fluidChannel()) {
            fluidChannel = snapshot.fluidChannel();
            size = -1;
            revision = 0;
        }
        long types = revision == snapshot.inventoryRevision() ? signature
                : signature(snapshot.entries()) ^ (snapshot.fluids().keySet().hashCode() * 0x9e3779b97f4a7c15L);
        boolean ready = observe(ticks, open, open.windowId, snapshot.entries().size() + snapshot.fluids().size(), types);
        revision = snapshot.inventoryRevision();
        return ready;
    }

    /** 旧接口只有条目数。没有实际包回执的空列表永远不能作为清空依据。 */
    boolean ready(int ticks, int entries, long types) {
        return observe(ticks, entries > 0 ? this : null, 1, entries, types);
    }

    boolean observe(int ticks, Object open, int id, int entries, long types) {
        if (open == null || id <= 0 || entries < 0) {
            reset();
            return false;
        }
        if (window != open || windowId != id || ticks < lastTick) {
            window = open;
            windowId = id;
            firstTick = ticks;
            size = -1;
        }
        lastTick = ticks;
        if (entries != size || types != signature) {
            size = entries;
            signature = types;
            stableSince = ticks;
        }
        return ticks - firstTick + 1 >= MIN_TICKS && ticks - stableSince >= SETTLE_TICKS;
    }
}
