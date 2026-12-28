package com.gtnhrts.rts.addons.bees.driver;

/** Frozen task kind/mode names and parameter keys for the optional bees driver. */
public final class BeeTaskKinds {
    public static final String KIND = "bees.run";
    public static final String TITLE_KEY = "rts.bees.task.run";
    public static final String LANG_PREFIX = "rts.bees.driver.";
    public static final String MODE = "mode";
    public static final String HIVES = "hives";
    public static final String TARGET_SPECIES = "targetSpecies";
    public static final String TARGET_KIND = "targetKind";
    public static final String PRODUCT_KEY = "productKey";
    public static final String COUNT = "count";
    public static final String MAX_ROUNDS = "maxRounds";
    public static final String MAX_WAIT_TICKS = "maxWaitTicks";
    public static final String KEEP_LAST_PRINCESS = "keepLastPrincess";
    public static final String KEEP_LAST_DRONE = "keepLastDrone";
    public static final String ALLOW_USE_LAST_SOURCE = "allowUseLastSource";

    public enum Mode { BREED, COLLECT, CHECK }

    private BeeTaskKinds() { }
}
