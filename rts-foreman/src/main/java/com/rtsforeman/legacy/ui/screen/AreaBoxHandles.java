package com.rtsforeman.legacy.ui.screen;

import com.rtsforeman.legacy.building.projection.AreaBoxSelection;
import com.rtsforeman.legacy.building.topdown.client.rendering.util.RtsCursorRay.Projector;
import com.rtsforeman.legacy.building.topdown.platform.math.EnumFacing;

import java.util.ArrayList;
import java.util.List;

/** 手柄使用 HUD 像素，远处的小选区和被地面遮住的底面也能直接点选。 */
final class AreaBoxHandles {
    static final int RADIUS = 11;
    private static final int SPACING = 2 * RADIUS + 5;

    record Handle(EnumFacing face, double x, double y, double dx, double dy, double pixelsPerBlock) {}

    private final AreaBoxSelection box;
    private final List<Handle> handles = new ArrayList<>(6);
    private Handle active;
    private int startX, startY, startPosition;

    AreaBoxHandles(AreaBoxSelection box) {
        this.box = box;
    }

    void clear() {
        handles.clear();
        release();
    }

    List<Handle> layout(Projector camera, int width, int height, boolean flat) {
        handles.clear();
        if (!box.isReady() || camera == null) {
            release();
            return handles;
        }
        if (flat && active != null && active.face.getYOffset() != 0) release();
        double cx = box.getMinX() + box.getWidth() * 0.5;
        double cy = box.getMinY() + box.getHeight() * 0.5;
        double cz = box.getMinZ() + box.getDepth() * 0.5;
        double[] center = camera.project(cx, cy, cz);
        if (center == null) return handles;

        for (EnumFacing face : flat ? EnumFacing.HORIZONTALS : EnumFacing.VALUES) {
            double half = switch (face.getAxis()) {
                case X -> box.getWidth() * 0.5;
                case Y -> box.getHeight() * 0.5;
                case Z -> box.getDepth() * 0.5;
            };
            double[] point = camera.project(cx + half * face.getXOffset(),
                    cy + half * face.getYOffset(), cz + half * face.getZOffset());
            if (point == null) continue;
            double x = (1 + point[0]) * width * 0.5;
            double y = (1 - point[1]) * height * 0.5;
            double dx = (point[0] - center[0]) * width * 0.5;
            double dy = (center[1] - point[1]) * height * 0.5;
            double length = Math.hypot(dx, dy);
            if (!Double.isFinite(length)) continue;
            double scale = length / half;
            if (face.getYOffset() != 0) {
                // 正俯视时上下两个面投影重叠。始终允许向下拉底面、向上拉顶面。
                dx = 0;
                dy = -face.getYOffset();
                scale = Math.abs(center[1] - point[1]) * height * 0.5 / half;
            } else if (length < 0.5) {
                dx = face.getXOffset();
                dy = face.getZOffset();
            } else {
                dx /= length;
                dy /= length;
            }
            // 沿当前轴向外让位，避免单格或远距离框选时点到另一个面。
            x += dx * 18;
            y += dy * 18;
            while (near(x, y, SPACING) != null) {
                x += dx * SPACING;
                y += dy * SPACING;
            }
            handles.add(new Handle(face, x, y, dx, dy, Math.max(12, scale)));
        }
        return handles;
    }

    private Handle near(double x, double y, int radius) {
        for (Handle handle : handles) {
            if (Math.hypot(handle.x - x, handle.y - y) < radius) return handle;
        }
        return null;
    }

    Handle at(int x, int y) {
        return near(x, y, RADIUS + 2);
    }

    EnumFacing activeFace() {
        return active == null ? null : active.face;
    }

    boolean press(int x, int y) {
        if (!box.isReady()) return false;
        active = at(x, y);
        if (active == null) return false;
        startX = x;
        startY = y;
        startPosition = box.facePosition(active.face);
        return true;
    }

    boolean drag(int x, int y) {
        if (active == null || !box.isReady()) return false;
        // 按下时锁定方向和比例，拖回起点时恢复原值，预览重绘不会累积误差。
        double distance = (x - startX) * active.dx + (y - startY) * active.dy;
        int steps = (int) Math.round(distance / active.pixelsPerBlock);
        box.moveFaceTo(active.face, startPosition + steps * active.face.getAxisDirection().getOffset());
        return true;
    }

    void release() {
        active = null;
    }
}
