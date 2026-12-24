package com.gtnhrts.rts.test.testkit;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Deterministic op-keyed failure budget. */
public final class FaultInjector {
    private final Map<String, Integer> remaining = new LinkedHashMap<>();
    private final Map<String, IOException> failures = new LinkedHashMap<>();
    private final Map<String, Integer> triggered = new LinkedHashMap<>();
    private final Map<String, Long> calls = new LinkedHashMap<>();

    public synchronized void failNext(String op, int times) {
        failNext(op, times, new IOException("injected:" + op));
    }

    public synchronized void failNext(String op, int times, IOException failure) {
        if (op == null || failure == null || times <= 0) {
            return;
        }
        remaining.put(op, times);
        failures.put(op, failure);
    }

    public synchronized boolean shouldFail(String op) {
        calls.merge(op, 1L, Long::sum);
        int left = remaining.getOrDefault(op, 0);
        if (left > 0) {
            if (left == 1) {
                remaining.remove(op);
            } else {
                remaining.put(op, left - 1);
            }
            triggered.merge(op, 1, Integer::sum);
            return true;
        }
        return false;
    }

    /** Failure to throw after shouldFail(op) returned true. */
    public synchronized IOException failureFor(String op) {
        IOException failure = failures.get(op);
        if (failure != null) {
            return new IOException(failure.getMessage(), failure);
        }
        return new IOException("injected:" + op);
    }

    public synchronized long calls(String op) { return calls.getOrDefault(op, 0L); }
    public synchronized Map<String, Long> calls() { return java.util.Collections.unmodifiableMap(new LinkedHashMap<>(calls)); }
    public synchronized int remaining(String op) { return remaining.getOrDefault(op, 0); }
    public synchronized int triggered(String op) { return triggered.getOrDefault(op, 0); }
    public synchronized void reset() { remaining.clear(); failures.clear(); triggered.clear(); calls.clear(); }
}
