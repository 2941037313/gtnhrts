package com.gtnhrts.rts.automation.input;

import java.util.Objects;

/** Left/right mouse button state only; never performs GUI clicks or opens windows. */
public final class SyntheticMouseSender {
    @FunctionalInterface
    public interface MouseSink {
        void setButtonDown(int button, boolean down);
    }

    private final MouseSink sink;

    public SyntheticMouseSender(MouseSink sink) {
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    public boolean press(int button) {
        if (button != 0 && button != 1) return false;
        sink.setButtonDown(button, true);
        return true;
    }

    public boolean release(int button) {
        if (button != 0 && button != 1) return false;
        sink.setButtonDown(button, false);
        return true;
    }
}
