package com.rtsforeman.camera;

import com.rtsforeman.legacy.navigation.pathing.PathResult;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.client.renderer.Tessellator;

/** Foreman 导航带，几何数据只在执行器换路时重建。 */
final class GuideRibbon {
    private static final double HEIGHT = 0.05;
    private static final double FULL_DISTANCE = 15;
    private static final double FADE_DISTANCE = 20;
    private static final int SAMPLES_PER_STEP = 4; // 两轮 Chaikin 切角
    private final boolean straight;
    private final Point[] points;
    private final double[] arcLength;
    private final double[] sideX;
    private final double[] sideZ;

    private record Point(double x, double y, double z) {
        Point towards(Point other, double t) {
            return new Point(x + (other.x - x) * t, y + (other.y - y) * t, z + (other.z - z) * t);
        }

        double distanceSquared(double px, double py, double pz) {
            double dx = x - px, dy = y - py, dz = z - pz;
            return dx * dx + dy * dy + dz * dz;
        }
    }

    GuideRibbon(PathResult path) {
        straight = com.rtsforeman.legacy.navigation.NavigationEngine.get().straightWalk();
        var player = net.minecraft.client.Minecraft.getMinecraft().thePlayer;
        Point[] nodes = new Point[path.length()];
        Point start = new Point(player.posX, path.start().y + HEIGHT, player.posZ);
        Point end = new Point(path.dest().x + 0.5, path.dest().y + HEIGHT, path.dest().z + 0.5);
        for (int i = 0; i < nodes.length; i++) {
            BlockPos3 node = path.positions.get(i);
            nodes[i] = straight ? start.towards(end, (double) i / (nodes.length - 1))
                    : new Point(node.x + 0.5, node.y + HEIGHT, node.z + 0.5);
        }
        points = cutCorners(cutCorners(nodes));
        arcLength = new double[points.length];
        sideX = new double[points.length];
        sideZ = new double[points.length];
        for (int i = 0; i < points.length; i++) {
            Point a = points[Math.max(0, i - 1)];
            Point p = points[i];
            Point b = points[Math.min(i + 1, points.length - 1)];
            double dx = b.x - a.x, dz = b.z - a.z;
            double length = Math.hypot(dx, dz);
            if (length > 1e-6) {
                sideX[i] = -dz / length;
                sideZ[i] = dx / length;
            } else {
                sideX[i] = i == 0 ? 1 : sideX[i - 1];
                sideZ[i] = i == 0 ? 0 : sideZ[i - 1];
            }
            if (i > 0) arcLength[i] = arcLength[i - 1] + Math.sqrt(p.distanceSquared(a.x, a.y, a.z));
        }
    }

    private int directStep(double x, double z) {
        Point end = points[points.length - 1];
        double length = arcLength[points.length - 1];
        if (length < 1e-6) return 0;
        double fraction = 1 - Math.hypot(end.x - x, end.z - z) / length;
        return Math.max(0, (int) (fraction * (points.length / SAMPLES_PER_STEP - 1)));
    }

    private static Point[] cutCorners(Point[] input) {
        Point[] out = new Point[input.length * 2];
        out[0] = input[0];
        for (int i = 0; i < input.length - 1; i++) {
            out[2 * i + 1] = input[i].towards(input[i + 1], 0.25);
            out[2 * i + 2] = input[i].towards(input[i + 1], 0.75);
        }
        out[out.length - 1] = input[input.length - 1];
        return out;
    }

    void draw(Tessellator t, int step, double px, double py, double pz, double time) {
        // 只在当前步附近找带头，回头路和上下层交叉时不会跳到后半程。
        if (straight) step = directStep(px, pz);
        int first = Math.min(Math.max(0, step) * SAMPLES_PER_STEP, points.length - 1);
        int last = Math.min(first + SAMPLES_PER_STEP + 2, points.length - 1);
        int start = first;
        double closest = points[first].distanceSquared(px, py, pz);
        for (int i = first + 1; i <= last; i++) {
            double distance = points[i].distanceSquared(px, py, pz);
            if (distance < closest) {
                closest = distance;
                start = i;
            }
        }
        t.startDrawingQuads();
        double alpha = brightness(start, px, py, pz, time);
        for (int i = start; i < points.length - 1; i++) {
            double next = brightness(i + 1, px, py, pz, time);
            if (alpha > 0 || next > 0) {
                band(t, i, 0.22, 113, 199, 208, alpha * 0.35, next * 0.35);
                band(t, i, 0.07, 153, 230, 242, alpha, next);
            }
            alpha = next;
        }
        t.draw();
    }

    private double brightness(int i, double px, double py, double pz, double time) {
        double sq = points[i].distanceSquared(px, py, pz);
        if (sq >= FADE_DISTANCE * FADE_DISTANCE) return 0;
        double fade = sq <= FULL_DISTANCE * FULL_DISTANCE ? 1 :
                (FADE_DISTANCE - Math.sqrt(sq)) / (FADE_DISTANCE - FULL_DISTANCE);
        return fade * (0.65 + 0.35 * Math.sin(arcLength[i] * 0.35 - time * 0.15));
    }

    private void band(Tessellator t, int i, double width, int red, int green, int blue,
                      double alpha, double nextAlpha) {
        t.setColorRGBA(red, green, blue, (int) (255 * alpha));
        edge(t, i, -width);
        edge(t, i, width);
        t.setColorRGBA(red, green, blue, (int) (255 * nextAlpha));
        edge(t, i + 1, width);
        edge(t, i + 1, -width);
    }

    private void edge(Tessellator t, int i, double width) {
        Point p = points[i];
        t.addVertex(p.x + sideX[i] * width, p.y, p.z + sideZ[i] * width);
    }
}
