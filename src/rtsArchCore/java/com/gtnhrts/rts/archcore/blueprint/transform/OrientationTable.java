package com.gtnhrts.rts.archcore.blueprint.transform;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.Transform;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Exhaustive 24 proper orientations (forward, up); identity is (SOUTH, UP). */
public final class OrientationTable {
    public record Orientation(Face forward, Face up) {
        public Orientation { Objects.requireNonNull(forward); Objects.requireNonNull(up); }
    }
    private static final List<Orientation> ALL;
    static {
        List<Orientation> list = new ArrayList<>();
        for (Face f : Face.values()) for (Face u : Face.values()) if (TransformMath.isValid(new Transform(f,u,0))) list.add(new Orientation(f,u));
        ALL = Collections.unmodifiableList(list);
    }
    private OrientationTable() { }
    public static List<Orientation> all() { return ALL; }
    public static int size() { return ALL.size(); }
    public static Orientation identity() { return new Orientation(Face.SOUTH, Face.UP); }
    public static int indexOf(Face forward, Face up) { for (int i=0;i<ALL.size();i++) { Orientation o=ALL.get(i); if (o.forward()==forward && o.up()==up) return i; } return -1; }
    public static Orientation orientation(int index) { return ALL.get(index); }
    public static Transform transform(int index) { Orientation o = ALL.get(index); return new Transform(o.forward(), o.up(), 0); }
}
