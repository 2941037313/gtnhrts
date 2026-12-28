package com.gtnhrts.world;

/** Virtual crafting views never replace a backpack's storage descriptor or cache key. */
public enum PortableGrid {
    WORN(1), HALO(2), AUTO_HALO(3), BACKPACK(4);

    private static final int Y = -1200;
    public static final String BAG_WINDOW = "com.darkona.adventurebackpack.inventory.ContainerBackpack";
    public static final String HALO_WINDOW = "vazkii.botania.client.gui.crafting.ContainerCraftingHalo";
    private final int code;

    PortableGrid(int code) { this.code = code; }

    public static PortableGrid identify(String registry, boolean worn) {
        if ("adventurebackpack:adventureBackpack".equalsIgnoreCase(registry)) return worn ? WORN : BACKPACK;
        if (worn) return null;
        if ("Botania:craftingHalo".equalsIgnoreCase(registry)) return HALO;
        if ("Botania:autocraftingHalo".equalsIgnoreCase(registry)) return AUTO_HALO;
        return null;
    }

    public WorldStation station(int slot, String name) {
        return WorldStation.craftingStation(new BlockPos3(slot, Y, code), name);
    }

    public static PortableGrid at(BlockPos3 pos) {
        if (pos == null || pos.y != Y || pos.x < 0 || pos.x >= 36) return null;
        return switch (pos.z) {
            case 1 -> pos.x == 0 ? WORN : null;
            case 2 -> HALO;
            case 3 -> AUTO_HALO;
            case 4 -> BACKPACK;
            default -> null;
        };
    }

    public boolean backpack() { return this == BACKPACK || this == WORN; }

    public BlockPos3 storage(int slot) {
        return new BlockPos3(slot, WorldStation.VIRTUAL_BACKPACK_Y, this == WORN ? 1 : 0);
    }

    public boolean matchesWindow(String type) {
        return (backpack() ? BAG_WINDOW : HALO_WINDOW).equals(type);
    }

    // ContainerBackpack.findCraftMatrixEmulationIDs. Slots 90..98 mirror these and reject all clicks.
    public static int bagIndex(int cell) {
        return 29 + 8 * (cell / 3) + cell % 3;
    }

    public static boolean storageIndex(int index) {
        return index >= 0 && index < 48 && (index < 24 || index % 8 < 5);
    }

    public int inputSlot(int cell) { return backpack() ? 36 + bagIndex(cell) : 1 + cell; }
    public int resultSlot() { return backpack() ? 99 : 0; }

    /** Unselected halos store 720 - normalized(yaw + 90). Center of the workbench segment is 15°. */
    public static float haloYaw(float base) {
        if (!Float.isFinite(base) || base <= 360 || base > 720) return Float.NaN;
        float yaw = 630 - base;
        return yaw >= 180 ? yaw - 360 : yaw;
    }
}
