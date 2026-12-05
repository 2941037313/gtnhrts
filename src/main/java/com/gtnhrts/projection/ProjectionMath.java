package com.gtnhrts.projection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure zero-Minecraft-dependency geometry, scheduling, camera-rotation, and layout math
 * shared across RTS Builder Ctrl+Mouse rotation, Ghost Projection scheduling, Baritone
 * GoalPlaceBlock reach rules, and GTNH Planner whole-line layout generation.
 */
public final class ProjectionMath {
    /**
     * Raw hardware mouse delta scale for Hold Ctrl + Mouse Move camera rotation.
     * Calibrated with CameraSensitivitySettings default rotate=5.0 and CameraMotionSolver
     * ROTATE_GAIN_X=0.24 so default speed is ~0.12 deg/raw-count (slightly calmer than
     * vanilla Minecraft's 0.15 deg/count, comfortable on 800-1600+ DPI mice).
     */
    public static final float CTRL_MOUSE_RAW_SCALE = 0.10F;

    public enum Facing {
        UNKNOWN(0, 0),
        NORTH(0, -1),
        EAST(1, 0),
        SOUTH(0, 1),
        WEST(-1, 0);

        public final int dx;
        public final int dz;

        Facing(int dx, int dz) {
            this.dx = dx;
            this.dz = dz;
        }
    }

    private static final Facing[] CLOCKWISE = { Facing.NORTH, Facing.EAST, Facing.SOUTH, Facing.WEST };

    private ProjectionMath() {}

    /**
     * Pure frame-rate-independent raw mouse delta -> camera rotation input math for Hold Ctrl + Mouse Move.
     * LWJGL {@code Mouse.getDY()} is positive upward; screen pitch is positive downward, so Y is inverted.
     */
    public static float[] computeCtrlMouseRotationDelta(int rawDx, int rawDy, float sensitivityScale) {
        float scale = sensitivityScale * CTRL_MOUSE_RAW_SCALE;
        return new float[]{ rawDx * scale, -rawDy * scale };
    }

    /**
     * Converts RTS Builder's quarter-turn rotation steps (0..3) relative to camera yaw
     * into the horizontal facing direction a machine's front should face.
     */
    public static Facing facingFromRotateSteps(int rotateSteps, float cameraYawDeg) {
        int baseIdx = Math.floorMod(Math.round(cameraYawDeg / 90.0F), 4);
        int idx = Math.floorMod(baseIdx + rotateSteps, 4);
        return CLOCKWISE[idx];
    }

    /**
     * Returns the Minecraft player yaw (degrees) that makes a newly placed directional block
     * (e.g. a GregTech machine whose front faces the placing player) face {@code desiredFacing}.
     */
    public static float playerYawForMachineFacing(Facing desiredFacing) {
        if (desiredFacing == null) return 0.0F;
        switch (desiredFacing) {
            case NORTH: return 0.0F;
            case EAST:  return 90.0F;
            case SOUTH: return 180.0F;
            case WEST:  return -90.0F;
            default:    return 0.0F;
        }
    }

    public static Facing rotateClockwise(Facing dir, int quarterTurns) {
        int base = 0; // NORTH default if dir is null or UNKNOWN
        if (dir != null && dir != Facing.UNKNOWN) {
            for (int i = 0; i < CLOCKWISE.length; i++) {
                if (CLOCKWISE[i] == dir) {
                    base = i;
                    break;
                }
            }
        }
        return CLOCKWISE[Math.floorMod(base + quarterTurns, 4)];
    }

    /** Zero-MC-dependency geometric guard (Bug #90): validates that an eye & hit point strike an AE2 Terminal panel face, not the center Glass Cable. */
    public static boolean isValidAe2TerminalPanelHit(double eyeX, double eyeY, double eyeZ,
                                                     int bx, int by, int bz,
                                                     double hitX, double hitY, double hitZ,
                                                     int sideHit, int faceNx, int faceNy, int faceNz, int faceOrdinal) {
        double eyeDot = (eyeX - (bx + 0.5)) * faceNx + (eyeY - (by + 0.5)) * faceNy + (eyeZ - (bz + 0.5)) * faceNz;
        if (eyeDot <= 0.25) return false;
        double lx = hitX - bx;
        double ly = hitY - by;
        double lz = hitZ - bz;
        double hitDot = (lx - 0.5) * faceNx + (ly - 0.5) * faceNy + (lz - 0.5) * faceNz;
        return hitDot >= 0.25 || (sideHit == faceOrdinal && hitDot >= 0.20);
    }

    /** Pure reach & non-overlap predicate for Baritone {@code GoalPlaceBlock} (Bug #12: allow dy=-4..2 from ground reach). */
    public static boolean isInPlaceGoal(int targetX, int targetY, int targetZ,
                                        int prefDx, int prefDz,
                                        int px, int py, int pz) {
        int dx = px - targetX;
        int dy = py - targetY;
        int dz = pz - targetZ;
        // Strictly outside target block hitbox (feet or head)
        if (dx == 0 && dz == 0 && (dy == 0 || dy == -1)) {
            return false;
        }
        if (dy < -4 || dy > 2) {
            return false;
        }
        // Eye-to-target distance check (player eye is at py + 1.62; vanilla reach is ~4.5, keep 4.0 margin -> 16.0)
        double eyeDy = (py + 1.62) - (targetY + 0.5);
        double eyeDistSq = dx * dx + eyeDy * eyeDy + dz * dz;
        if (eyeDistSq < 0.75 || eyeDistSq > 16.0) {
            return false;
        }
        if (prefDx != 0 || prefDz != 0) {
            int dot = dx * prefDx + dz * prefDz;
            if (dot <= 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Pure headless check whether a target block is immediately placeable in-place from the player's
     * current pose (no player 0.6x1.8 AABB overlap with {@code target}, unobstructed LOS, and within reach).
     */
    public static boolean canPlaceImmediatelyInPlace(double playerX, double playerFeetY, double playerZ,
                                                     double eyeHeight,
                                                     int targetX, int targetY, int targetZ,
                                                     double hitX, double hitY, double hitZ,
                                                     double maxReach,
                                                     boolean hasUnobstructedLos) {
        if (!hasUnobstructedLos || maxReach <= 0.0) {
            return false;
        }
        // Player 0.6 x 1.8 AABB must not intersect [target, target + 1]
        boolean overlapsX = (playerX + 0.3D > targetX) && (playerX - 0.3D < targetX + 1.0D);
        boolean overlapsY = (playerFeetY + 1.8D > targetY) && (playerFeetY < targetY + 1.0D);
        boolean overlapsZ = (playerZ + 0.3D > targetZ) && (playerZ - 0.3D < targetZ + 1.0D);
        if (overlapsX && overlapsY && overlapsZ) {
            return false;
        }
        double eyeY = playerFeetY + eyeHeight;
        double dx = hitX - playerX;
        double dy = hitY - eyeY;
        double dz = hitZ - playerZ;
        return (dx * dx + dy * dy + dz * dz) <= maxReach * maxReach;
    }

    /** Candidate record for deterministic bottom-up support-aware projection build ordering. */
    public static final class BuildCandidate {
        public final int index;
        public final int y;
        public final boolean hasSupport;
        public final boolean inInventory;
        public final double distSq;
        public final boolean inPlaceReady;

        public BuildCandidate(int index, int y, boolean hasSupport, boolean inInventory, double distSq) {
            this(index, y, hasSupport, inInventory, distSq, false);
        }

        public BuildCandidate(int index, int y, boolean hasSupport, boolean inInventory,
                              double distSq, boolean inPlaceReady) {
            this.index = index;
            this.y = y;
            this.hasSupport = hasSupport;
            this.inInventory = inInventory;
            this.distSq = distSq;
            this.inPlaceReady = inPlaceReady;
        }
    }

    public static int selectNextCandidateIndex(List<BuildCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return -1;
        BuildCandidate best = null;
        for (BuildCandidate c : candidates) {
            if (best == null || isBetter(c, best)) {
                best = c;
            }
        }
        return best != null ? best.index : -1;
    }

    private static boolean isBetter(BuildCandidate a, BuildCandidate b) {
        if (a.hasSupport != b.hasSupport) return a.hasSupport;
        if (a.y != b.y) return a.y < b.y;
        if (a.inInventory != b.inInventory) return a.inInventory;
        if (a.inPlaceReady != b.inPlaceReady) return a.inPlaceReady;
        return a.distSq < b.distSq;
    }

    /** Standard slab-method ray-AABB intersection; returns distance t >= 0 or -1 if no hit. */
    public static double intersectAabb(double ox, double oy, double oz,
                                       double dx, double dy, double dz,
                                       double minX, double minY, double minZ,
                                       double maxX, double maxY, double maxZ) {
        double tmin = 0.0;
        double tmax = Double.MAX_VALUE;

        if (Math.abs(dx) < 1e-9) {
            if (ox < minX || ox > maxX) return -1.0;
        } else {
            double inv = 1.0 / dx;
            double t1 = (minX - ox) * inv;
            double t2 = (maxX - ox) * inv;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            tmin = Math.max(tmin, t1);
            tmax = Math.min(tmax, t2);
            if (tmin > tmax) return -1.0;
        }

        if (Math.abs(dy) < 1e-9) {
            if (oy < minY || oy > maxY) return -1.0;
        } else {
            double inv = 1.0 / dy;
            double t1 = (minY - oy) * inv;
            double t2 = (maxY - oy) * inv;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            tmin = Math.max(tmin, t1);
            tmax = Math.min(tmax, t2);
            if (tmin > tmax) return -1.0;
        }

        if (Math.abs(dz) < 1e-9) {
            if (oz < minZ || oz > maxZ) return -1.0;
        } else {
            double inv = 1.0 / dz;
            double t1 = (minZ - oz) * inv;
            double t2 = (maxZ - oz) * inv;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            tmin = Math.max(tmin, t1);
            tmax = Math.min(tmax, t2);
            if (tmin > tmax) return -1.0;
        }

        return tmin >= 0.0 ? tmin : -1.0;
    }

    /** Zero-allocation clockwise Y-rotation X component matching {@code MultiblockStructureExtractor.PureMath.rotateOffset}. */
    public static int rotateOffsetX(int dx, int dz, int rotSteps) {
        switch (Math.floorMod(rotSteps, 4)) {
            case 1: return -dz;
            case 2: return -dx;
            case 3: return dz;
            default: return dx;
        }
    }

    /** Zero-allocation clockwise Y-rotation Z component matching {@code MultiblockStructureExtractor.PureMath.rotateOffset}. */
    public static int rotateOffsetZ(int dx, int dz, int rotSteps) {
        switch (Math.floorMod(rotSteps, 4)) {
            case 1: return dx;
            case 2: return -dz;
            case 3: return -dx;
            default: return dz;
        }
    }

    /** Pure node count entry for headless line-layout & aggregation calculation. */
    public static final class GridSlotOffset {
        public final int sourceIndex;
        public final int dx;
        public final int dy;
        public final int dz;

        public GridSlotOffset(int sourceIndex, int dx, int dy, int dz) {
            this.sourceIndex = sourceIndex;
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
        }
    }

    /** Pure rotatable grid layout for whole-line production-line stamping. */
    public static List<GridSlotOffset> computeRotatedGridOffsets(int[] countsPerNode,
                                                                 int spacing,
                                                                 int maxColumns,
                                                                 int quarterTurns) {
        if (countsPerNode == null || countsPerNode.length == 0) return Collections.emptyList();
        int step = Math.max(1, spacing);
        int cols = Math.max(1, maxColumns);
        int rot = Math.floorMod(quarterTurns, 4);

        List<GridSlotOffset> result = new ArrayList<>();
        int slotIdx = 0;
        for (int nodeIdx = 0; nodeIdx < countsPerNode.length; nodeIdx++) {
            int copies = Math.max(1, Math.min(64, countsPerNode[nodeIdx]));
            for (int c = 0; c < copies; c++) {
                int col = slotIdx % cols;
                int row = slotIdx / cols;
                int localX = col * step;
                int localZ = row * (step + 1);
                int rx = rotateOffsetX(localX, localZ, rot);
                int rz = rotateOffsetZ(localX, localZ, rot);
                result.add(new GridSlotOffset(nodeIdx, rx, 0, rz));
                slotIdx++;
            }
        }
        return result;
    }

    /** Pure key-sum aggregation helper for merging identical machines across flowchart nodes. */
    public static Map<String, Integer> aggregateCountsByKey(List<String> keys, int[] counts) {
        Map<String, Integer> map = new LinkedHashMap<>();
        if (keys == null || counts == null) return map;
        int n = Math.min(keys.size(), counts.length);
        for (int i = 0; i < n; i++) {
            String k = keys.get(i);
            if (k == null) continue;
            map.merge(k, Math.max(1, counts[i]), Integer::sum);
        }
        return map;
    }

    private static final double[] EMPTY_SEGMENTS = new double[0];

    /**
     * Zero-allocation overload writing the 18 coordinates of the single facing-face arrow directly into {@code out18}.
     *
     * @return {@code 18} when {@code (nx, ny, nz)} is a valid cardinal normal, or {@code 0} otherwise.
     */
    public static int computeFacingFaceArrowSegments(int bx, int by, int bz,
                                                     int nx, int ny, int nz,
                                                     double[] out18) {
        if (out18 == null || out18.length < 18 || Math.abs(nx) + Math.abs(ny) + Math.abs(nz) != 1) {
            return 0;
        }
        double rx;
        double ry;
        double rz;
        if (ny == 0) {
            rx = -nz;
            ry = 0.0D;
            rz = nx;
        } else {
            rx = 1.0D;
            ry = 0.0D;
            rz = 0.0D;
        }

        double baseX = bx + 0.5D + nx * 0.51D;
        double baseY = by + 0.5D + ny * 0.51D;
        double baseZ = bz + 0.5D + nz * 0.51D;
        double tipX = baseX + nx * 0.28D;
        double tipY = baseY + ny * 0.28D;
        double tipZ = baseZ + nz * 0.28D;
        double wing1X = baseX + nx * 0.11D + rx * 0.13D;
        double wing1Y = baseY + ny * 0.11D + ry * 0.13D;
        double wing1Z = baseZ + nz * 0.11D + rz * 0.13D;
        double wing2X = baseX + nx * 0.11D - rx * 0.13D;
        double wing2Y = baseY + ny * 0.11D - ry * 0.13D;
        double wing2Z = baseZ + nz * 0.11D - rz * 0.13D;

        // Shaft
        out18[0] = baseX; out18[1] = baseY; out18[2] = baseZ;
        out18[3] = tipX;  out18[4] = tipY;  out18[5] = tipZ;
        // Wing 1
        out18[6] = tipX;   out18[7] = tipY;   out18[8] = tipZ;
        out18[9] = wing1X; out18[10] = wing1Y; out18[11] = wing1Z;
        // Wing 2
        out18[12] = tipX;   out18[13] = tipY;   out18[14] = tipZ;
        out18[15] = wing2X; out18[16] = wing2Y; out18[17] = wing2Z;
        return 18;
    }

    /**
     * Pure geometry for the SINGLE directional arrow rendered exclusively on a ghost block's
     * {@code facing} face (no duplicate top-face helper arrow).
     */
    public static double[] computeFacingFaceArrowSegments(int bx, int by, int bz, int nx, int ny, int nz) {
        if (Math.abs(nx) + Math.abs(ny) + Math.abs(nz) != 1) {
            return EMPTY_SEGMENTS;
        }
        double[] out = new double[18];
        computeFacingFaceArrowSegments(bx, by, bz, nx, ny, nz, out);
        return out;
    }

    /** Pure headless-testable 3D world-hover / selection preview mode for each Builder3D tool. */
    public enum ToolPreviewKind {
        NONE,
        PLACEMENT_CYAN,
        DEMOLISH_RED,
        BLUEPRINT_CAPTURE_BLUE,
        CULLING_AMBER,
        REGION_WHITELIST_GREEN,
        REGION_BLACKLIST_RED,
        REGION_PASSIVE_ORANGE,
        REGION_LINE_PURPLE,
        WRENCH_GOLD,
        NAV_BLUE
    }

    /**
     * Resolves the exact 3D preview visual mode for the active 3D Builder tool.
     * Guarantees:
     * <ul>
     *   <li>Empty hotbar slot ({@code placementPreviewAllowed == false}) under {@code SINGLE}/{@code BOX} -&gt; {@link ToolPreviewKind#NONE}</li>
     *   <li>{@code DEMOLISH} -&gt; {@link ToolPreviewKind#DEMOLISH_RED} (never cyan, never facing arrow)</li>
     *   <li>Non-placement tools ({@code BLUEPRINT}/{@code CULLING}/{@code REGION}/{@code WRENCH}/{@code NAV}) -&gt; never {@link ToolPreviewKind#PLACEMENT_CYAN}</li>
     * </ul>
     */
    public static ToolPreviewKind resolveToolPreviewKind(String toolName,
                                                         boolean placementPreviewAllowed,
                                                         boolean blueprintCaptureActive,
                                                         String regionColorKind) {
        if (toolName == null || toolName.isEmpty()) {
            return ToolPreviewKind.NONE;
        }
        switch (toolName) {
            case "SINGLE":
            case "BOX":
                return placementPreviewAllowed ? ToolPreviewKind.PLACEMENT_CYAN : ToolPreviewKind.NONE;
            case "DEMOLISH":
                return ToolPreviewKind.DEMOLISH_RED;
            case "BLUEPRINT":
                return blueprintCaptureActive ? ToolPreviewKind.BLUEPRINT_CAPTURE_BLUE : ToolPreviewKind.NONE;
            case "CULLING":
                return ToolPreviewKind.CULLING_AMBER;
            case "REGION": {
                if ("blacklist".equalsIgnoreCase(regionColorKind)) return ToolPreviewKind.REGION_BLACKLIST_RED;
                if ("passive".equalsIgnoreCase(regionColorKind)) return ToolPreviewKind.REGION_PASSIVE_ORANGE;
                if ("line".equalsIgnoreCase(regionColorKind)) return ToolPreviewKind.REGION_LINE_PURPLE;
                return ToolPreviewKind.REGION_WHITELIST_GREEN;
            }
            case "WRENCH":
                return ToolPreviewKind.WRENCH_GOLD;
            case "NAV":
                return ToolPreviewKind.NAV_BLUE;
            default:
                return ToolPreviewKind.NONE;
        }
    }

    /** True only when the yellow directional facing-face arrow should be drawn. */
    public static boolean shouldRenderFacingArrow(ToolPreviewKind kind) {
        return kind == ToolPreviewKind.PLACEMENT_CYAN;
    }

    /** True only when the cursor-adjacent 3D floating block icon should be drawn. */
    public static boolean shouldRenderCursorBlockPreview(boolean placementPreviewAllowed, boolean hasSelectedBlock) {
        return placementPreviewAllowed && hasSelectedBlock;
    }

    /** Returns normalized {@code [r, g, b]} color for a {@link ToolPreviewKind}. */
    public static float[] previewRgb(ToolPreviewKind kind) {
        if (kind == null) return new float[]{ 0.35F, 0.92F, 1.00F };
        switch (kind) {
            case PLACEMENT_CYAN:         return new float[]{ 0.35F, 0.92F, 1.00F };
            case DEMOLISH_RED:           return new float[]{ 0.98F, 0.18F, 0.18F };
            case BLUEPRINT_CAPTURE_BLUE: return new float[]{ 0.18F, 0.72F, 1.00F };
            case CULLING_AMBER:          return new float[]{ 1.00F, 0.62F, 0.14F };
            case REGION_WHITELIST_GREEN: return new float[]{ 0.15F, 0.92F, 0.45F };
            case REGION_BLACKLIST_RED:   return new float[]{ 0.96F, 0.20F, 0.22F };
            case REGION_PASSIVE_ORANGE:  return new float[]{ 0.98F, 0.42F, 0.14F };
            case REGION_LINE_PURPLE:     return new float[]{ 0.56F, 0.38F, 1.00F };
            case WRENCH_GOLD:            return new float[]{ 1.00F, 0.82F, 0.24F };
            case NAV_BLUE:               return new float[]{ 0.38F, 0.78F, 1.00F };
            case NONE:
            default:                     return new float[]{ 0.00F, 0.00F, 0.00F };
        }
    }
}
