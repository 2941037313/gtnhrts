package com.rtsforeman.legacy.production.execution.actions;

/** ItemRepo has no final-packet flag. A timeout is never proof of an empty network. */
final class Ae2SyncWindow {
    static final int MAX_TICKS = 120;
    private int size = -1;
    private int stable;
    private long signature;

    static long signature(java.util.List<com.rtsforeman.legacy.compat.UnifiedStorageBridge.StoredEntry> entries) {
        long result = 0;
        for (var entry : entries) {
            var stack = entry.template;
            if (stack == null) continue;
            int type = 31 * net.minecraft.item.Item.getIdFromItem(stack.getItem()) + stack.getItemDamage();
            result += 31L * type + java.util.Objects.hashCode(stack.getTagCompound());
        }
        return result;
    }

    void reset() {
        size = -1;
        stable = 0;
    }

    boolean ready(int ticks, int entries, long types) {
        if (entries <= 0 || entries != size || types != signature) {
            size = entries;
            signature = types;
            stable = 0;
            return false;
        }
        // Ignore fluctuating quantities on active networks, but reset for changed item types.
        return ++stable >= 16 && ticks >= 25;
    }
}
