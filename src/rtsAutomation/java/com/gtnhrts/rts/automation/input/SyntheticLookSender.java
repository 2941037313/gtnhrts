package com.gtnhrts.rts.automation.input;

import java.util.Objects;

/** Applies bounded yaw/pitch delta through an injected view sink; never moves the real mouse. */
public final class SyntheticLookSender {
    @FunctionalInterface
    public interface LookSink {
        void applyLook(double yawDelta, double pitchDelta);
    }

    private final double maxYaw;
    private final double maxPitch;
    private final LookSink sink;

    public SyntheticLookSender(double maxYaw, double maxPitch, LookSink sink) {
        if (!Double.isFinite(maxYaw) || !Double.isFinite(maxPitch) || maxYaw <= 0 || maxPitch <= 0) {
            throw new IllegalArgumentException("look limits must be finite positive");
        }
        this.maxYaw = maxYaw;
        this.maxPitch = maxPitch;
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    public void apply(double yawDelta, double pitchDelta) {
        if (!Double.isFinite(yawDelta) || !Double.isFinite(pitchDelta)) {
            throw new IllegalArgumentException("look deltas must be finite");
        }
        double yaw = Math.max(-maxYaw, Math.min(maxYaw, yawDelta));
        double pitch = Math.max(-maxPitch, Math.min(maxPitch, pitchDelta));
        sink.applyLook(yaw, pitch);
    }
}
