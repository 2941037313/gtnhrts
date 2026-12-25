package com.gtnhrts.rts.addons.ai.http;

import java.util.*;

/** Per-token token bucket 4 rps burst 8 plus active 2 / queued 16 admission, driven only by injected milliseconds. */
public final class RateLimiter {
    public enum Admission { ALLOWED, QUEUED, RATE_LIMITED, OVERLOADED }
    public interface Permit extends AutoCloseable { @Override void close(); }
    private static final class Bucket { double tokens = BURST; long lastMs; int active; int queued; int promoted; }
    public static final double RATE_PER_SECOND = 4.0, BURST = 8.0; public static final int MAX_ACTIVE = 2, MAX_QUEUED = 16;
    private final Map<String, Bucket> buckets = new HashMap<>();
    public synchronized Admission tryAcquire(String tokenId, long nowMs) {
        if (tokenId == null || tokenId.isEmpty() || nowMs < 0) throw new IllegalArgumentException("invalid limiter key/time");
        Bucket b = buckets.computeIfAbsent(tokenId, ignored -> { Bucket x = new Bucket(); x.lastMs = nowMs; return x; });
        if (nowMs > b.lastMs) { b.tokens = Math.min(BURST, b.tokens + (nowMs - b.lastMs) * RATE_PER_SECOND / 1000.0); b.lastMs = nowMs; }
        if (b.tokens < 1.0) return Admission.RATE_LIMITED;
        if (b.active < MAX_ACTIVE) { b.tokens -= 1.0; b.active++; return Admission.ALLOWED; }
        if (b.queued < MAX_QUEUED) { b.tokens -= 1.0; b.queued++; return Admission.QUEUED; }
        return Admission.OVERLOADED;
    }
    /** Completes the oldest logical queued or active call; queued slots become active only when capacity is free. */
    public synchronized boolean release(String tokenId) {
        Bucket b = buckets.get(tokenId); if (b == null) return false;
        if (b.active > 0) b.active--; else return false;
        if (b.queued > 0) { b.queued--; b.active++; b.promoted++; }
        notifyAll();
        return true;
    }
    /** Called by a queued request after {@link #release(String)} promoted it to an active permit. */
    public synchronized boolean takePromoted(String tokenId) {
        Bucket b = buckets.get(tokenId); if (b == null || b.promoted <= 0) return false;
        b.promoted--; return true;
    }
    /** Waits inside the limiter monitor until a release promotes a queued caller or the bounded wait expires. */
    public synchronized void awaitPromotion(long millis) throws InterruptedException { if (millis > 0) wait(millis); }
    public synchronized void abandonQueued(String tokenId) {
        Bucket b = buckets.get(tokenId); if (b != null && b.queued > 0) b.queued--;
        notifyAll();
    }
    public synchronized int active(String tokenId) { Bucket b = buckets.get(tokenId); return b == null ? 0 : b.active; }
    public synchronized int queued(String tokenId) { Bucket b = buckets.get(tokenId); return b == null ? 0 : b.queued; }
    public synchronized double tokens(String tokenId) { Bucket b = buckets.get(tokenId); return b == null ? BURST : b.tokens; }
    public synchronized void reset() { buckets.clear(); }
}
