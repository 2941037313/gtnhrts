package com.gtnhrts.rts.core.migrate.legacy;
import java.util.*;
/** Read-only decoder for legacy ore prediction history; no seed reconstruction or runtime cache writing. */
public final class LegacyOreSimCodec {
    private LegacyOreSimCodec() { }
    public static List<Map<String,String>> parse(String text) { return LegacyQueueCodec.parse(text); }
}
