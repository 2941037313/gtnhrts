package com.gtnhrts.rts.architect.build.driver;

import com.gtnhrts.rts.api.build.BuildStepKind;

/** P090-frozen instruction kinds; P091/P096-P098 handlers must use these exact strings. */
public final class BuildInstructionKinds {
    public static final String PLACE = "build.place";
    public static final String REPLACE = "build.replace";
    public static final String CONFIGURE = "build.configure";
    public static final String REMOVE = "build.remove";
    public static final String WIRE = "build.wire";

    private BuildInstructionKinds() { }

    public static String of(BuildStepKind kind) {
        if (kind == null) throw new IllegalArgumentException("kind required");
        return switch (kind) {
            case PLACE -> PLACE;
            case REPLACE -> REPLACE;
            case CONFIGURE -> CONFIGURE;
            case REMOVE -> REMOVE;
            case WIRE -> WIRE;
            case VERIFY -> throw new IllegalArgumentException("VERIFY is a read-back step, not an instruction");
        };
    }
}
