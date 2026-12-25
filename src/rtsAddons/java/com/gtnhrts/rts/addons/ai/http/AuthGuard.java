package com.gtnhrts.rts.addons.ai.http;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Supplier;

/** Constant-time bearer/X-API-Key guard. Token is read per request for zero-downtime rotation and never retained. */
public final class AuthGuard {
    private final Supplier<String> tokenSource;
    public AuthGuard(Supplier<String> tokenSource) { this.tokenSource = Objects.requireNonNull(tokenSource, "tokenSource"); }
    /** At least 20 chars and 8 distinct chars: rejects empty/blank/repeated/short tokens without logging them. */
    public static boolean isStrongToken(String token) {
        if (token == null || token.length() < 20 || !token.equals(token.trim())) return false;
        return token.chars().distinct().count() >= 8;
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
