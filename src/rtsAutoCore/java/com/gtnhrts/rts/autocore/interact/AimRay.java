package com.gtnhrts.rts.autocore.interact;

import com.gtnhrts.rts.api.world.BlockFace;
import java.util.List;
import java.util.Optional;

/** Pure normalized eye-to-click ray and slab intersection against absolute boxes. */
public record AimRay(double eyeX, double eyeY, double eyeZ, double aimX, double aimY, double aimZ) {
    private static final double EPS = 1.0e-9d;

    public record Hit(int boxIndex, Aabb box, double distance, BlockFace face) {
        public Hit {
            if (boxIndex < 0 || box == null || !Double.isFinite(distance) || distance < 0.0d) {
                throw new IllegalArgumentException("hit");
            }
        }
    }

    public AimRay {
        if (!Double.isFinite(eyeX) || !Double.isFinite(eyeY) || !Double.isFinite(eyeZ)
                || !Double.isFinite(aimX) || !Double.isFinite(aimY) || !Double.isFinite(aimZ)) {
            throw new IllegalArgumentException("ray coordinates");
        }
        double dx = aimX - eyeX;
        double dy = aimY - eyeY;
        double dz = aimZ - eyeZ;
        double squared = dx * dx + dy * dy + dz * dz;
        if (!(squared > 0.0d) || !Double.isFinite(Math.sqrt(squared))) {
            throw new IllegalArgumentException("ray requires distinct eye and aim");
        }
    }

    public double dx() {
        return (aimX - eyeX) / distance();
    }

    public double dy() {
        return (aimY - eyeY) / distance();
    }

    public double dz() {
        return (aimZ - eyeZ) / distance();
    }

    public double distance() {
        double x = aimX - eyeX;
        double y = aimY - eyeY;
        double z = aimZ - eyeZ;
        return Math.sqrt(x * x + y * y + z * z);
    }

    /** Nearest entry hit among boxes; ties keep the lowest list index. */
    public Optional<Hit> firstHit(List<Aabb> boxes) {
        if (boxes == null) return Optional.empty();
        Hit best = null;
        for (int i = 0; i < boxes.size(); i++) {
            Aabb box = boxes.get(i);
            if (box == null) continue;
            Hit hit = hit(i, box);
            if (hit != null && (best == null || hit.distance() < best.distance() - EPS)) best = hit;
        }
        return Optional.ofNullable(best);
    }

    public Optional<Hit> firstHit(BlockShape shape) {
        return shape == null ? Optional.empty() : firstHit(shape.clickBoxes());
    }

    private Hit hit(int index, Aabb box) {
        double distance = distance();
        double ox = eyeX;
        double oy = eyeY;
        double oz = eyeZ;
        double[] origin = {ox, oy, oz};
        double[] direction = {dx(), dy(), dz()};
        double[] lower = {box.minX(), box.minY(), box.minZ()};
        double[] upper = {box.maxX(), box.maxY(), box.maxZ()};
        double tEnter = 0.0d;
        double tExit = distance;
        int entryAxis = -1;
        int entrySign = 0;
        for (int axis = 0; axis < 3; axis++) {
            double o = origin[axis];
            double d = direction[axis];
            if (Math.abs(d) < EPS) {
                if (o < lower[axis] - EPS || o > upper[axis] + EPS) return null;
                continue;
            }
            double a = (lower[axis] - o) / d;
            double b = (upper[axis] - o) / d;
            double near = Math.min(a, b);
            double far = Math.max(a, b);
            if (near > tEnter + EPS) {
                tEnter = near;
                entryAxis = axis;
                entrySign = d > 0.0d ? -1 : 1;
            }
            if (far < tExit) tExit = far;
            if (tEnter > tExit + EPS) return null;
        }
        if (entryAxis < 0 || tEnter < -EPS || tEnter > distance + EPS) return null;
        BlockFace face = switch (entryAxis) {
            case 0 -> entrySign < 0 ? BlockFace.WEST : BlockFace.EAST;
            case 1 -> entrySign < 0 ? BlockFace.DOWN : BlockFace.UP;
            default -> entrySign < 0 ? BlockFace.NORTH : BlockFace.SOUTH;
        };
        return new Hit(index, box, Math.max(0.0d, tEnter), face);
    }
}
