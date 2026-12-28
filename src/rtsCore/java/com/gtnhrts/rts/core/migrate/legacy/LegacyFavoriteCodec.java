package com.gtnhrts.rts.core.migrate.legacy;
import java.util.*;
/** Read-only decoder for legacy pins/favorites JSON objects; never activates old recipe ids. */
public final class LegacyFavoriteCodec {
    private LegacyFavoriteCodec() { }
    public static List<Map<String,String>> parse(String text) { return LegacyQueueCodec.parse(text); }
}
