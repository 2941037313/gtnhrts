package com.gtnhrts.rts.core.migrate.legacy;
import java.util.*;
/** Read-only decoder for legacy line/external-IO records. */
public final class LegacyLineCodec {
    private LegacyLineCodec() { }
    public static List<Map<String,String>> parse(String text) { return LegacyQueueCodec.parse(text); }
}
