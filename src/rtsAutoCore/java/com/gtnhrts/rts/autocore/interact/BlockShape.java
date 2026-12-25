package com.gtnhrts.rts.autocore.interact;

import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Absolute target click/selection, collision and non-player entity occupancy boxes. */
public record BlockShape(WorldPos pos, List<Aabb> clickBoxes, List<Aabb> collisionBoxes,
        List<Aabb> entityBoxes) {
    public BlockShape {
        if (pos == null) throw new IllegalArgumentException("pos");
        clickBoxes = copy(clickBoxes, "clickBoxes");
        collisionBoxes = copy(collisionBoxes, "collisionBoxes");
        entityBoxes = copy(entityBoxes, "entityBoxes");
    }

    private static List<Aabb> copy(List<Aabb> boxes, String name) {
        if (boxes == null) throw new IllegalArgumentException(name);
        List<Aabb> out = new ArrayList<>();
        for (Aabb box : boxes) {
            if (box == null) throw new IllegalArgumentException(name);
            out.add(box);
        }
        return List.copyOf(out);
    }

    public boolean clickable() {
        return !clickBoxes.isEmpty();
    }
}
