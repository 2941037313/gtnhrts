package com.gtnhrts.rts.archcore.blueprint.diff;

/** Conservative by default: replacing other blocks is opt-in; reconfiguration is allowed. */
public record DiffPolicy(boolean allowReplaceOtherBlocks, boolean allowReplaceInventoryDevices,
        boolean allowReconfigure, boolean treatReplaceableAsAir, boolean configureConsumesBlockItem,
        int maxCells, int chunkSize) {
    public DiffPolicy {
        if (maxCells < 1 || chunkSize < 1) throw new IllegalArgumentException("maxCells and chunkSize must be positive");
    }
    public static DiffPolicy standard() { return new DiffPolicy(false,false,true,true,false,262144,4096); }
    public static DiffPolicy permissive() { return new DiffPolicy(true,false,true,true,false,262144,4096); }
    public DiffPolicy withMaxCells(int max) { return new DiffPolicy(allowReplaceOtherBlocks,allowReplaceInventoryDevices,allowReconfigure,treatReplaceableAsAir,configureConsumesBlockItem,max,chunkSize); }
}
