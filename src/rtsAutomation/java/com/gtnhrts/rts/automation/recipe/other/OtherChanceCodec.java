package com.gtnhrts.rts.automation.recipe.other;

public final class OtherChanceCodec {
    private OtherChanceCodec() { }
    /** 0 => guaranteed 10000 bp; 1..10000 => verbatim basis points; otherwise invalid. */
    public static int decode(int raw) {
        if (raw == 0) return 10_000;
        if (raw >= 1 && raw <= 10_000) return raw;
        throw new IllegalArgumentException("chance must be 0 or in [1,10000]");
    }
    public static boolean valid(int raw) { return raw >= 0 && raw <= 10_000; }
}
