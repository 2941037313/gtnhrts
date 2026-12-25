package com.gtnhrts.rts.automation.storage.vanilla;

/** Stable vanilla storage kinds; providerId and containerType share the frozen "vanilla.*" token. */
public enum VanillaKind {
    CHEST("vanilla.chest", 27, 63),
    TRAPPED_CHEST("vanilla.trapped_chest", 27, 63),
    DOUBLE_CHEST("vanilla.double_chest", 54, 90),
    HOPPER("vanilla.hopper", 5, 41),
    FURNACE("vanilla.furnace", 3, 39),
    PLAYER("vanilla.player", 36, 36);

    private final String token;
    private final int storageSlots;
    private final int windowSlots;

    VanillaKind(String token, int storageSlots, int windowSlots) {
        this.token = token;
        this.storageSlots = storageSlots;
        this.windowSlots = windowSlots;
    }

    public String providerId() {
        return token;
    }

    public String containerType() {
        return token;
    }

    public int storageSlots() {
        return storageSlots;
    }

    public int windowSlots() {
        return windowSlots;
    }
}
