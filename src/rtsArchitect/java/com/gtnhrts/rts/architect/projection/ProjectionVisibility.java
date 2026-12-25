package com.gtnhrts.rts.architect.projection;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.archcore.projection.ProjectionCell;
import com.gtnhrts.rts.archcore.projection.ProjectionReason;
import java.util.*;

/** Pure visibility/frustum/range/internal-face/backface predicates; no world reads or state. */
public final class ProjectionVisibility {
    private static final double EPSILON = 1.0e-6;
    private static final double FAR = 1.0e9;
    private static final double[] WORLD_UP = {0.0, 1.0, 0.0};
    public record FaceSelection(List<ProjectionFace> visibleFaces, int hiddenInternal, int backfaceCulled) {
        public FaceSelection {
            visibleFaces = List.copyOf(Objects.requireNonNull(visibleFaces, "visibleFaces"));
        }
    }
    private ProjectionVisibility() { }

    /** A camera is usable only with finite orientation/fov and a positive viewport. */
    public static boolean isCameraValid(ProjectionCamera camera) {
        if (camera == null || camera.eye() == null) return false;
        if (!Float.isFinite(camera.yaw()) || !Float.isFinite(camera.pitch()) || !Float.isFinite(camera.fovDegrees()))
            return false;
        if (camera.fovDegrees() <= 0f || camera.fovDegrees() >= 180f) return false;
        return camera.viewportW() > 0 && camera.viewportH() > 0;
    }
    /** Euclidean squared distance from the integer camera eye to the target cell center. */
    public static double squaredDistance(GridPos eye, GridPos target) {
        Objects.requireNonNull(eye, "eye"); Objects.requireNonNull(target, "target");
        double dx = eye.x() - (target.x() + 0.5);
        double dy = eye.y() - (target.y() + 0.5);
        double dz = eye.z() - (target.z() + 0.5);
        return dx * dx + dy * dy + dz * dz;
    }
    /** P088 literal range test: squared distance > maxRangeBlocks; negative is unlimited. */
    public static boolean isInDistance(GridPos target, ProjectionCamera camera, int maxRangeBlocks) {
        if (!isCameraValid(camera)) return false;
        if (maxRangeBlocks < 0) return true;
        return squaredDistance(camera.eye(), target) <= (double) maxRangeBlocks;
    }
    /** Conservative AABB (cube [x,x+1] etc.) test against six yaw/pitch/fov/aspect planes. */
    public static boolean isInFrustum(GridPos target, ProjectionCamera camera) {
        if (!isCameraValid(camera) || target == null) return false;
        double yaw = Math.toRadians(camera.yaw());
        double pitch = Math.toRadians(camera.pitch());
        double cosPitch = Math.cos(pitch);
        double[] forward = {-Math.sin(yaw) * cosPitch, -Math.sin(pitch), Math.cos(yaw) * cosPitch};
        // Horizontal right vector stays well-defined when looking straight up/down.
        double[] right = {-Math.cos(yaw), 0.0, -Math.sin(yaw)};
        double[] up = cross(right, forward);
        double tanV = Math.tan(Math.toRadians(camera.fovDegrees()) * 0.5);
        double aspect = (double) camera.viewportW() / (double) camera.viewportH();
        double tanH = tanV * aspect;
        double[][] planes = {
                normalize(plus(scale(forward, tanH), scale(right, -1.0))), // right boundary, inward normal
                normalize(plus(scale(forward, tanH), right)),             // left boundary
                normalize(plus(scale(forward, tanV), scale(up, -1.0))),   // top boundary
                normalize(plus(scale(forward, tanV), up)),                // bottom boundary
                forward,                                                  // near plane through eye
                scale(forward, -1.0)                                      // far plane, constant FAR below
        };
        double[] ex = {camera.eye().x(), camera.eye().y(), camera.eye().z()};
        double[] c = {0.0, 0.0, 0.0, 0.0, 0.0, FAR};
        double[] min = {target.x(), target.y(), target.z()};
        double[] max = {target.x() + 1.0, target.y() + 1.0, target.z() + 1.0};
        for (int i = 0; i < planes.length; i++) {
            double[] n = planes[i];
            // Maximum plane value over the AABB: cull only if every corner is outside.
            double maxX = n[0] >= 0.0 ? max[0] : min[0];
            double maxY = n[1] >= 0.0 ? max[1] : min[1];
            double maxZ = n[2] >= 0.0 ? max[2] : min[2];
            double maxDot = n[0] * maxX + n[1] * maxY + n[2] * maxZ;
            double eyeDot = n[0] * ex[0] + n[1] * ex[1] + n[2] * ex[2];
            if (maxDot - eyeDot + c[i] < -EPSILON) return false;
        }
        return true;
    }
    public static boolean isVisible(ProjectionCell cell, ProjectionCamera camera, ProjectionRenderConfig config) {
        return cellVisible(cell, camera, config);
    }
    public static boolean cellVisible(ProjectionCell cell, ProjectionCamera camera, ProjectionRenderConfig config) {
        if (cell == null) return false;
        ProjectionRenderConfig cfg = config == null ? ProjectionRenderConfig.defaults() : config;
        if (cell.reason() == ProjectionReason.CHUNK_UNLOADED) return false;
        if (cell.status() == ProjectionStatus.OUT_OF_RANGE && !cfg.renderOutOfRange()) return false;
        if (cell.status() == ProjectionStatus.ALREADY_MATCHED && !cfg.renderMatched()) return false;
        if (!isCameraValid(camera)) return false;
        if (!isInDistance(cell.target(), camera, cfg.maxRangeBlocks())) return false;
        return isInFrustum(cell.target(), camera);
    }
    public static boolean isFrontFacing(Face face, GridPos target, GridPos eye) {
        Objects.requireNonNull(face, "face"); Objects.requireNonNull(target, "target");
        if (eye == null) return false;
        double[] center = faceCenter(target, face);
        double[] normal = normal(face);
        double dx = eye.x() - center[0];
        double dy = eye.y() - center[1];
        double dz = eye.z() - center[2];
        return normal[0] * dx + normal[1] * dy + normal[2] * dz > 0.0;
    }
    public static List<ProjectionFace> visibleFaces(GridPos target, List<ProjectionFace> faces,
            Set<GridPos> visibleOpaqueTargets, GridPos eye) {
        return selectFaces(target, faces, visibleOpaqueTargets, eye).visibleFaces();
    }
    /** Internal faces against currently visible opaque cells first, then backfaces. */
    public static FaceSelection selectFaces(GridPos target, List<ProjectionFace> faces,
            Set<GridPos> visibleOpaqueTargets, GridPos eye) {
        if (target == null || faces == null || eye == null)
            return new FaceSelection(List.of(), 0, 0);
        List<ProjectionFace> visible = new ArrayList<>();
        int hidden = 0, backface = 0;
        Set<GridPos> opaque = visibleOpaqueTargets == null ? Set.of() : visibleOpaqueTargets;
        for (ProjectionFace face : faces) {
            if (face == null) continue;
            if (opaque.contains(neighbor(target, face.face()))) { hidden++; continue; }
            if (!isFrontFacing(face.face(), target, eye)) { backface++; continue; }
            visible.add(face);
        }
        return new FaceSelection(visible, hidden, backface);
    }
    public static GridPos neighbor(GridPos target, Face face) {
        Objects.requireNonNull(target, "target"); Objects.requireNonNull(face, "face");
        return switch (face) {
            case DOWN -> new GridPos(target.x(), target.y() - 1, target.z());
            case UP -> new GridPos(target.x(), target.y() + 1, target.z());
            case NORTH -> new GridPos(target.x(), target.y(), target.z() - 1);
            case SOUTH -> new GridPos(target.x(), target.y(), target.z() + 1);
            case WEST -> new GridPos(target.x() - 1, target.y(), target.z());
            case EAST -> new GridPos(target.x() + 1, target.y(), target.z());
        };
    }
    public static double[] normal(Face face) {
        return switch (face) {
            case DOWN -> new double[]{0.0, -1.0, 0.0};
            case UP -> new double[]{0.0, 1.0, 0.0};
            case NORTH -> new double[]{0.0, 0.0, -1.0};
            case SOUTH -> new double[]{0.0, 0.0, 1.0};
            case WEST -> new double[]{-1.0, 0.0, 0.0};
            case EAST -> new double[]{1.0, 0.0, 0.0};
        };
    }
    public static double[] faceCenter(GridPos target, Face face) {
        double x = target.x(), y = target.y(), z = target.z();
        return switch (face) {
            case DOWN -> new double[]{x + 0.5, y, z + 0.5};
            case UP -> new double[]{x + 0.5, y + 1.0, z + 0.5};
            case NORTH -> new double[]{x + 0.5, y + 0.5, z};
            case SOUTH -> new double[]{x + 0.5, y + 0.5, z + 1.0};
            case WEST -> new double[]{x, y + 0.5, z + 0.5};
            case EAST -> new double[]{x + 1.0, y + 0.5, z + 0.5};
        };
    }
    private static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }
    private static double[] plus(double[] a, double[] b) {
        return new double[]{a[0] + b[0], a[1] + b[1], a[2] + b[2]};
    }
    private static double[] scale(double[] a, double s) {
        return new double[]{a[0] * s, a[1] * s, a[2] * s};
    }
    private static double[] normalize(double[] v) {
        double len = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
        if (len <= 1.0e-12) return new double[]{0.0, 0.0, 0.0};
        return new double[]{v[0] / len, v[1] / len, v[2] / len};
    }
}
