package com.gtnhrts.rts.automation.interact.target;

import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.interact.Aabb;
import com.gtnhrts.rts.autocore.interact.BlockShape;
import com.gtnhrts.rts.automation.world.BlockCollision;
import com.gtnhrts.rts.automation.world.Box;
import com.gtnhrts.rts.automation.world.EntityOccupancy;
import com.gtnhrts.rts.automation.world.WorldCollisionQuery;
import com.gtnhrts.rts.automation.world.WorldEntityQuery;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Main-thread adapter over P029 read-only collision/selection and entity occupancy queries only.
 * No Minecraft import/world mutation/cross-tick cache; query failures are unavailable, never air.
 */
public final class P029TargetShapeSource implements TargetShapeSource {
    public static final int DEFAULT_ENTITY_RADIUS = 8;
    private final WorldCollisionQuery collisions;
    private final WorldEntityQuery entities;
    private final int entityRadius;

    public P029TargetShapeSource(WorldCollisionQuery collisions, WorldEntityQuery entities) {
        this(collisions, entities, DEFAULT_ENTITY_RADIUS);
    }

    public P029TargetShapeSource(WorldCollisionQuery collisions, WorldEntityQuery entities, int entityRadius) {
        if (collisions == null || entities == null || entityRadius < 0) {
            throw new IllegalArgumentException("shape query ports");
        }
        this.collisions = collisions;
        this.entities = entities;
        this.entityRadius = entityRadius;
    }

    @Override
    public Optional<BlockShape> read(WorldSnapshot view, WorldPos target) {
        if (view == null || target == null || target.dimension() != view.dimension()) return Optional.empty();
        try {
            long tick = view.tick();
            ViewScope targetScope = new ViewScope(view.dimension(), target, 0);
            BlockCollision found = null;
            for (BlockCollision collision : collisions.collisionsIn(targetScope, tick)) {
                if (collision != null && collision.pos().equals(target.pos())) {
                    found = collision;
                    break;
                }
            }
            if (found == null || !found.loaded()) return Optional.empty();
            List<Aabb> click = convert(found.selectionBoxes());
            if (click == null) return Optional.empty();
            List<Aabb> collision = convert(found.collisionBoxes());
            if (collision == null) return Optional.empty();
            List<Aabb> occupied = new ArrayList<>();
            ViewScope entityScope = new ViewScope(view.dimension(), target, entityRadius);
            for (EntityOccupancy entity : entities.entitiesIn(entityScope, tick)) {
                if (entity == null || entity.player()) continue;
                Aabb box = box(entity.box());
                if (box == null) return Optional.empty();
                occupied.add(box);
            }
            return Optional.of(new BlockShape(target, click, collision, occupied));
        } catch (RuntimeException unavailable) {
            return Optional.empty();
        }
    }

    private static List<Aabb> convert(List<Box> boxes) {
        if (boxes == null) return null;
        List<Aabb> out = new ArrayList<>();
        for (Box box : boxes) {
            Aabb converted = box(box);
            if (converted == null) return null;
            out.add(converted);
        }
        return out;
    }

    private static Aabb box(Box box) {
        if (box == null) return null;
        try {
            return new Aabb(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ());
        } catch (RuntimeException invalid) {
            return null;
        }
    }
}
