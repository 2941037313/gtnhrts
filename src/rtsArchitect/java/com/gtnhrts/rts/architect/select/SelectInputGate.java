package com.gtnhrts.rts.architect.select;

import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputOwner;
import java.util.Optional;

/** P094/P107 route real input here only for WORLD, non-synthetic events while camera selection is active. */
public final class SelectInputGate {
    private SelectInputGate() {
    }

    public static Optional<SelectionRejection> check(InputEvent event, boolean cameraActive) {
        if (event == null) {
            return Optional.of(SelectionRejection.of(SelectionCode.SYNTHETIC_INPUT, null, "null-event"));
        }
        if (event.synthetic()) {
            return Optional.of(SelectionRejection.of(SelectionCode.SYNTHETIC_INPUT, null, "synthetic-event"));
        }
        if (event.owner() != InputOwner.WORLD) {
            return Optional.of(SelectionRejection.of(SelectionCode.UI_OWNED, null, "owner-not-world"));
        }
        if (!cameraActive) {
            return Optional.of(SelectionRejection.of(SelectionCode.CAMERA_INACTIVE, null, "camera-inactive"));
        }
        return Optional.empty();
    }

    public static boolean accepts(InputEvent event, boolean cameraActive) {
        return check(event, cameraActive).isEmpty();
    }
}
