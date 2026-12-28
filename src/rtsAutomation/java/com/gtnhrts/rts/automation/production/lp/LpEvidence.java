package com.gtnhrts.rts.automation.production.lp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Stable metadata-only evidence helpers. Never stores raw stack payload, paths or player data. */
public final class LpEvidence {
    private LpEvidence() { }
    public static Map<String,String> clean(Map<String,String> source) {
        LinkedHashMap<String,String> copy = new LinkedHashMap<>();
        for (Map.Entry<String,String> e : Objects.requireNonNull(source, "source").entrySet()) {
            String k = e.getKey(), v = e.getValue();
            if (k == null || !k.matches("[a-z][a-z0-9_]{0,47}") || v == null || v.length() > 128
                    || v.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("unsafe LP evidence");
            copy.put(k, v);
        }
        return Collections.unmodifiableMap(copy);
    }
    public static String dedupId(String orderId, long tick, long confirmedDelta) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((orderId + "\u0000" + tick + "\u0000" + confirmedDelta)
                    .getBytes(StandardCharsets.UTF_8));
            return "lp:" + HexFormat.of().formatHex(digest).substring(0, 32);
        } catch (java.security.NoSuchAlgorithmException unavailable) { throw new IllegalStateException("SHA-256 unavailable"); }
    }
    public static String codeFor(String state) {
        return "TIMEOUT".equals(state) ? "RTS-EXEC-022" : "WINDOW_INTERRUPTED".equals(state) ? "RTS-EXEC-021" : "RTS-EXEC-023";
    }
}
