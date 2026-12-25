package com.gtnhrts.rts.addons.ai.http;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Supplier;

/** Constant-time bearer/X-API-Key guard. Token is read per request for zero-downtime rotation and never retained. */
public final class AuthGuard {
    private final Supplier<String> tokenSource;
    public AuthGuard(Supplier<String> tokenSource) { this.tokenSource = Objects.requireNonNull(tokenSource, "tokenSource"); }
    /** Rejects empty/whitespace/control, short/highly repetitive tokens without logging them (>=128 estimated bits). */
    public static boolean isStrongToken(String token) {
        if (token == null || token.length() < 24 || token.length() > 4096 || !token.equals(token.trim())) return false;
        for (int i = 0; i < token.length(); i++) { char c = token.charAt(i); if (c <= 0x20 || c == 0x7f) return false; }
        if (token.chars().distinct().count() < 10) return false;
        if (isExactShortPatternRepeat(token)) return false;
        return estimatedEntropyBits(token) >= 128.0;
    }
    private static boolean isExactShortPatternRepeat(String token) {
        int n = token.length();
        for (int period = 1; period <= n / 2; period++) {
            if (n % period != 0) continue; boolean periodic = true;
            for (int i = period; i < n; i++) if (token.charAt(i) != token.charAt(i % period)) { periodic = false; break; }
            if (periodic) return true;
        }
        return false;
    }
    /** Frequency-based Shannon estimate for human-facing strength rejection; not a claim of cryptographic randomness. */
    static double estimatedEntropyBits(String token) {
        if (token == null || token.isEmpty()) return 0.0;
        Map<Integer, Integer> counts = new HashMap<>();
        token.codePoints().forEach(c -> counts.merge(c, 1, Integer::sum));
        double bits = 0.0;
        for (int count : counts.values()) { double p = (double) count / token.length(); bits -= count * (Math.log(p) / Math.log(2.0)); }
        return bits;
    }
    public boolean authorize(String authorizationHeader, String apiKeyHeader) {
        String expected;
        try { expected = tokenSource.get(); } catch (RuntimeException unavailable) { return false; }
        if (!isStrongToken(expected)) return false;
        String supplied = null;
        if (authorizationHeader != null && authorizationHeader.startsWith("Bearer ")) supplied = authorizationHeader.substring(7);
        else if (apiKeyHeader != null) supplied = apiKeyHeader;
        if (supplied == null || supplied.isEmpty()) return false;
        return MessageDigest.isEqual(digest(expected), digest(supplied));
    }
    private static byte[] digest(String value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)); }
        catch (Exception impossible) { throw new IllegalStateException(); }
    }
}
