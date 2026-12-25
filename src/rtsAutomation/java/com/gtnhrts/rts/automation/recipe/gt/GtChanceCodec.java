package com.gtnhrts.rts.automation.recipe.gt;

public final class GtChanceCodec {
    private GtChanceCodec() { }
    /** GT raw 0 means guaranteed; 1..10000 are already basis points. */
    public static int decode(int raw) {
        if (raw == 0) return 10_000;
        if (raw >= 1 && raw <= 10_000) return raw;
        throw new IllegalArgumentException("chance must be 0 or in [1,10000]");
    }
    public static boolean valid(int raw) { return raw >= 0 && raw <= 10_000; }
}
