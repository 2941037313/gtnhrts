package com.gtnhrts.rts.automation.storage.modded;

import java.util.Objects;

/** Resolved location from P031 only: block coordinates or local-player item slot, never both. */
public record ModdedRef(String providerId, int dimension, int x, int y, int z, String playerUuid, int itemSlot) {
    public ModdedRef {
        Objects.requireNonNull(providerId, "providerId"); if (providerId.isEmpty() || providerId.length() > 64) throw new IllegalArgumentException("providerId");
        boolean bag = playerUuid != null && !playerUuid.isEmpty(); boolean block = !bag;
        if (bag) { if (playerUuid.length() > 128 || itemSlot < 0 || itemSlot > 1024) throw new IllegalArgumentException("invalid backpack ref"); }
        else if (itemSlot != -1) throw new IllegalArgumentException("block ref must not carry an item slot");
    }
    public static ModdedRef block(String providerId, int dimension, int x, int y, int z) { return new ModdedRef(providerId, dimension, x, y, z, null, -1); }
    public static ModdedRef bag(String providerId, String playerUuid, int itemSlot) { return new ModdedRef(providerId, 0, 0, 0, 0, playerUuid, itemSlot); }
    public boolean backpack() { return playerUuid != null; }
}
