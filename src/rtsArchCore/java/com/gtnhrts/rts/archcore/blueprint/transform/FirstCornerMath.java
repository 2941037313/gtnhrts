package com.gtnhrts.rts.archcore.blueprint.transform;

import com.gtnhrts.rts.api.blueprint.Bounds;
import com.gtnhrts.rts.api.blueprint.FirstCorner;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** P006 FirstCorner.normalize() is the single A/B/size authority; this is a thin arithmetic adapter. */
public final class FirstCornerMath {
    private FirstCornerMath() { }
    public static Bounds normalize(FirstCorner corner) { return Objects.requireNonNull(corner, "corner").normalize(); }
    public static GridPos origin(FirstCorner corner) { return normalize(corner).min(); }
    public static boolean isReverse(FirstCorner corner) {
        Objects.requireNonNull(corner, "corner");
        return corner.first().x() > corner.second().x() || corner.first().y() > corner.second().y() || corner.first().z() > corner.second().z();
    }
    public static GridPos toLocal(GridPos world, GridPos origin) {
        Objects.requireNonNull(world, "world"); Objects.requireNonNull(origin, "origin");
        return new GridPos(exact((long)world.x()-origin.x()), exact((long)world.y()-origin.y()), exact((long)world.z()-origin.z()));
    }
    public static GridPos toWorld(GridPos local, GridPos origin) {
        Objects.requireNonNull(local, "local"); Objects.requireNonNull(origin, "origin");
        return new GridPos(exact((long)local.x()+origin.x()), exact((long)local.y()+origin.y()), exact((long)local.z()+origin.z()));
    }
    private static int exact(long value) { if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) throw new ArithmeticException("coordinate exceeds int range"); return (int) value; }
}
