package com.gtnhrts.rts.automation.input;

import java.util.Objects;
import java.util.Set;

/** Movement-key-only sender. The neutral KeySink is injected by the main-thread binding adapter. */
public final class SyntheticKeySender {
    @FunctionalInterface
    public interface KeySink {
        void setKeyDown(int keyCode, boolean down);
    }

    private final Set<Integer> allowedCodes;
    private final KeySink sink;

    public SyntheticKeySender(Set<Integer> allowedCodes, KeySink sink) {
        this.allowedCodes = Set.copyOf(Objects.requireNonNull(allowedCodes, "allowedCodes"));
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    public boolean press(int keyCode) {
        if (!allowedCodes.contains(keyCode)) return false;
        sink.setKeyDown(keyCode, true);
        return true;
    }

    public boolean release(int keyCode) {
        if (!allowedCodes.contains(keyCode)) return false;
        sink.setKeyDown(keyCode, false);
        return true;
    }

    public Set<Integer> allowedCodes() {
        return allowedCodes;
    }
}
