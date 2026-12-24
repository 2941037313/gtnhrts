package com.gtnhrts.rts.automation.world;

/** Pure state-key and canonical tag vocabulary shared by the classifier and snapshot assembler. */
public final class BlockStateKeys {

    public static final String AIR = "minecraft:air";
    public static final String TAG_AIR = "rts:air";
    public static final String TAG_LIQUID = "rts:liquid";
    public static final String TAG_REPLACEABLE = "rts:replaceable";
    public static final String TAG_DOOR = "rts:door";
    public static final String TAG_SLAB = "rts:slab";
    public static final String TAG_STAIRS = "rts:stairs";
    public static final String TAG_FENCE = "rts:fence";
    public static final String TAG_UNLOADED = "rts:unloaded";
    public static final String TAG_READ_FAILED = "rts:read-failed";

    private BlockStateKeys() {
    }

    /** The frozen state key for legacy 1.7.10 metadata. */
    public static String stateKey(int meta) {
        return "m" + meta;
    }
}
