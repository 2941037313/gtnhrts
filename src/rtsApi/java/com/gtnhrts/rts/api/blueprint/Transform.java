package com.gtnhrts.rts.api.blueprint;

import java.util.Objects;

/**
 * Rotation and mirror descriptor. {@code forward} is the image of local +Z and {@code up} the image
 * of local +Y; {@code mirrorMask} uses bit 1 for X, bit 2 for Y and bit 4 for Z, and mirroring is
 * applied before rotation ({@code T = R o F}). A valid descriptor belongs to the 24 rotations x 8
 * mirrors = 192 proper signed axis permutations. Orientation legality is validated by P080 so an
 * invalid descriptor can be reported as {@code RTS-BLD-002} instead of being guessed.
 */
public record Transform(Face forward, Face up, int mirrorMask) {

    public Transform {
        Objects.requireNonNull(forward, "forward");
        Objects.requireNonNull(up, "up");
    }
}
