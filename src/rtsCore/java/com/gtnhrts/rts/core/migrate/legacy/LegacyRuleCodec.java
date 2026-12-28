package com.gtnhrts.rts.core.migrate.legacy;
import java.util.*;
/** Read-only decoder for legacy blacklist/whitelist/filter records. */
public final class LegacyRuleCodec {
    private LegacyRuleCodec() { }
    public static List<Map<String,String>> parse(String text) { return LegacyQueueCodec.parse(text); }
}
