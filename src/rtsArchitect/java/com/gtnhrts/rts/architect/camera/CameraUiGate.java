package com.gtnhrts.rts.architect.camera;

import java.util.Objects;

/**
 * Neutral UI/input availability oracle. Main/P107 injects observed screen/chat/pause/RTS-panel
 * facts plus availability of the camera input route; no Screen/UI class is opened, closed or read.
 */
public final class CameraUiGate {
    public record Observation(boolean screenOpen, boolean chatOpen, boolean paused, boolean rtsPanelOpen,
            boolean cameraInputAvailable, int dimension, long revision, long atTick) {
        public Observation {
            if (dimension < 0 || revision < 0 || atTick < 0) {
                throw new IllegalArgumentException("invalid camera observation");
            }
        }

        public static Observation available(int dimension, long revision, long atTick) {
            return new Observation(false, false, false, false, true, dimension, revision, atTick);
        }

        public static Observation ui(int dimension, long revision, long atTick, boolean screenOpen,
                boolean chatOpen, boolean paused, boolean rtsPanelOpen, boolean inputAvailable) {
            return new Observation(screenOpen, chatOpen, paused, rtsPanelOpen, inputAvailable, dimension, revision,
                    atTick);
        }

        public static Observation inputUnavailable(int dimension, long revision, long atTick) {
            return new Observation(false, false, false, false, false, dimension, revision, atTick);
        }

        public boolean uiBlocksCamera() {
            return screenOpen || chatOpen || paused || rtsPanelOpen;
        }
    }

    public enum Decision {
        CAMERA_ALLOWED,
        UI_OPEN,
        INPUT_UNAVAILABLE
    }

    public Decision evaluate(Observation observation) {
        if (observation == null) {
            return Decision.INPUT_UNAVAILABLE;
        }
        if (observation.uiBlocksCamera()) {
            return Decision.UI_OPEN;
        }
        if (!observation.cameraInputAvailable()) {
            return Decision.INPUT_UNAVAILABLE;
        }
        return Decision.CAMERA_ALLOWED;
    }

    public boolean cameraInputAllowed(Observation observation) {
        return evaluate(observation) == Decision.CAMERA_ALLOWED;
    }

    public boolean uiBlocks(Observation observation) {
        return observation != null && observation.uiBlocksCamera();
    }
}
