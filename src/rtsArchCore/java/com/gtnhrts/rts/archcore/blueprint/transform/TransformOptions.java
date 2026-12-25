package com.gtnhrts.rts.archcore.blueprint.transform;

/** Mirror policy: false by default; multiblock mirroring needs an explicit policy opt-in. */
public record TransformOptions(boolean mirrorAllowed) {
    public static TransformOptions defaults() { return new TransformOptions(false); }
    public static TransformOptions allowMirror() { return new TransformOptions(true); }
}
