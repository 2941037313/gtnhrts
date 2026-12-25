package com.gtnhrts.ui.planner;

import com.gtnhrts.production.recipe.RecipeTreeNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 改编自 NEI-RecipeTree TreeVolume 算法的同层无重叠水平树状布局。
 * 纯几何计算类（无 OpenGL 调用），支持在无头（headless）环境下进行单元测试。
 */
public final class RtsTreeLayout {
    public static final int NODE_W = 112;
    public static final int NODE_H = 40;
    public static final int H_GAP = 14;
    public static final int V_SPACING = 140;
    public static final int PROCESS_RX = 27;
    public static final int PROCESS_RY = 20;
    public static final int PROCESS_WIDTH = 104;
    private static final int MATERIAL_GAP = 46;
    private static final int PROCESS_GAP = 28;

    public static final class PositionedNode {
        public final RecipeTreeNode data;
        public PositionedNode parent;
        public int x;
        public int y;
        public final int width;
        public final int height;
        public final int depth;
        public final String path;
        public final boolean expandable;
        public final boolean collapsed;
        private boolean horizontal;

        public PositionedNode(RecipeTreeNode data, PositionedNode parent, int x, int y, int width, int height, int depth) {
            this(data, parent, x, y, width, height, depth, "0", data != null && !data.children.isEmpty(), false);
        }

        private PositionedNode(RecipeTreeNode data, PositionedNode parent, int x, int y, int width, int height, int depth,
                               String path, boolean expandable, boolean collapsed) {
            this.data = data;
            this.parent = parent;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.depth = depth;
            this.path = path;
            this.expandable = expandable;
            this.collapsed = collapsed;
        }

        public int centerX() {
            return x + width / 2;
        }

        public int bottomY() {
            return y + height;
        }

        public boolean hasProcess() {
            return !collapsed && data != null && data.recipe != null;
        }

        public int processY() { return horizontal ? y + height / 2 : bottomY() + 35; }
        public int processX() { return horizontal ? x - PROCESS_GAP - PROCESS_WIDTH / 2 : centerX(); }
        public int visualLeft() { return horizontal && hasProcess() ? processX() - PROCESS_WIDTH / 2 : x; }

        public int visualBottom() {
            return !horizontal && hasProcess() ? processY() + PROCESS_RY + 16 : bottomY();
        }

        public boolean containsProcess(double wx, double wy) {
            if (horizontal) return hasProcess() && Math.abs(wx - processX()) <= PROCESS_WIDTH / 2.0
                    && Math.abs(wy - processY()) <= PROCESS_RY;
            return hasProcess() && Math.abs(wx - centerX()) / PROCESS_RX
                    + Math.abs(wy - processY()) / PROCESS_RY <= 1;
        }

        public boolean contains(double wx, double wy) {
            return wx >= x && wx < x + width && wy >= y && wy < y + height;
        }
    }

    public static final class TreeVolume {
        public final List<PositionedNode> nodes = new ArrayList<>();
        private final List<int[]> depthBounds = new ArrayList<>();

        /** Only touch visible branches. Keep folds hidden by the shortage filter or another fold. */
        public boolean stepLayer(Set<String> collapsed, boolean expand) {
            int layer = expand ? Integer.MAX_VALUE : -1;
            for (PositionedNode n : nodes) {
                if (n.expandable && n.collapsed == expand)
                    layer = expand ? Math.min(layer, n.depth) : Math.max(layer, n.depth);
            }
            boolean changed = false;
            for (PositionedNode n : nodes) {
                if (n.depth == layer && n.expandable && n.collapsed == expand)
                    changed |= expand ? collapsed.remove(n.path) : collapsed.add(n.path);
            }
            return changed;
        }

        /** Cycle through repeated ingredients without merging their quantities or branch choices. */
        public PositionedNode nextOccurrence(PositionedNode start) {
            int index = nodes.indexOf(start);
            if (index < 0 || start.data.item == null) return null;
            for (int i = 1; i < nodes.size(); i++) {
                PositionedNode other = nodes.get((index + i) % nodes.size());
                if (start.data.item.equals(other.data.item)) return other;
            }
            return null;
        }

        public int getDepth() {
            return depthBounds.size();
        }

        public int getMinLeft() {
            int min = Integer.MAX_VALUE;
            for (int[] b : depthBounds) {
                if (b[0] < min) min = b[0];
            }
            return min == Integer.MAX_VALUE ? 0 : min;
        }

        public int getMaxRight() {
            int max = Integer.MIN_VALUE;
            for (int[] b : depthBounds) {
                if (b[1] > max) max = b[1];
            }
            return max == Integer.MIN_VALUE ? 0 : max;
        }

        public int getMaxBottom() {
            int max = 0;
            for (PositionedNode n : nodes) {
                max = Math.max(max, n.visualBottom());
            }
            return max;
        }

        private void ensureDepth(int depth) {
            while (depthBounds.size() <= depth) {
                depthBounds.add(new int[]{Integer.MAX_VALUE, Integer.MIN_VALUE});
            }
        }

        private void updateBounds(int depth, int left, int right) {
            ensureDepth(depth);
            int[] b = depthBounds.get(depth);
            b[0] = Math.min(b[0], left);
            b[1] = Math.max(b[1], right);
        }

        void addToRight(TreeVolume other, int spacing) {
            int offset = Integer.MIN_VALUE;
            int shared = Math.min(getDepth(), other.getDepth());
            for (int i = 0; i < shared; i++) {
                int r = depthBounds.get(i)[1];
                int l = other.depthBounds.get(i)[0];
                if (r != Integer.MIN_VALUE && l != Integer.MAX_VALUE) {
                    offset = Math.max(offset, r - l + spacing);
                }
            }
            if (offset == Integer.MIN_VALUE) {
                offset = spacing;
            }
            for (PositionedNode n : other.nodes) {
                n.x += offset;
            }
            for (int i = 0; i < other.getDepth(); i++) {
                int[] ob = other.depthBounds.get(i);
                if (ob[0] != Integer.MAX_VALUE) {
                    updateBounds(i, ob[0] + offset, ob[1] + offset);
                }
            }
            nodes.addAll(other.nodes);
        }

        void addHead(PositionedNode head, int depth) {
            nodes.add(0, head);
            updateBounds(depth, head.x, head.x + head.width);
        }

        private void centerRoot() {
            int offset = nodes.get(0).centerX();
            for (PositionedNode n : nodes) n.x -= offset;
            // 缩放和命中使用同一套坐标，平移时也要同步调整每一层的边界。
            for (int[] bounds : depthBounds) {
                bounds[0] -= offset;
                bounds[1] -= offset;
            }
        }
    }

    private RtsTreeLayout() {}

    public static TreeVolume layout(RecipeTreeNode root) {
        return layout(root, Set.of(), false);
    }

    public static TreeVolume layout(RecipeTreeNode root, Set<String> collapsed, boolean missingOnly) {
        if (root == null) return new TreeVolume();
        Set<RecipeTreeNode> missing = missingOnly ? new HashSet<>() : null;
        if (missingOnly) markMissing(root, missing);
        TreeVolume vol = layoutRecursive(root, 0, "0", collapsed, missing);
        vol.centerRoot();
        return vol;
    }

    /** Reuse branch packing and stable paths. Materials flow from left to right via explicit processes. */
    public static TreeVolume horizontal(RecipeTreeNode root, Set<String> collapsed, boolean missingOnly) {
        var result = layout(root, collapsed, missingOnly);
        int top = result.getMinLeft() + NODE_W / 2;
        result.depthBounds.clear();
        for (var node : result.nodes) {
            int lane = node.centerX() - top;
            node.x = -node.depth * (NODE_W + PROCESS_WIDTH + MATERIAL_GAP + PROCESS_GAP);
            node.y = (int) Math.round(lane * (NODE_H + 24.0) / (NODE_W + H_GAP));
            node.horizontal = true;
            result.updateBounds(node.depth, node.visualLeft(), node.x + node.width);
        }
        return result;
    }

    public static boolean directLink(PositionedNode child, PositionedNode focus) {
        return focus != null && child.parent != null && (child == focus || child.parent == focus);
    }

    /** 只遍历一遍诊断树，保留缺料节点到根之间的整条路径。 */
    private static boolean markMissing(RecipeTreeNode node, Set<RecipeTreeNode> missing) {
        boolean keep = node.missing;
        for (RecipeTreeNode child : node.children) {
            if (child != null && markMissing(child, missing)) keep = true;
        }
        if (keep) missing.add(node);
        return keep;
    }

    private static TreeVolume layoutRecursive(RecipeTreeNode node, int depth, String path, Set<String> collapsed,
                                              Set<RecipeTreeNode> missing) {
        boolean folded = collapsed != null && collapsed.contains(path);
        List<PositionedNode> children = new ArrayList<>();
        TreeVolume combined = null;
        boolean expandable = false;
        for (int i = 0; i < node.children.size(); i++) {
            RecipeTreeNode child = node.children.get(i);
            if (child == null || (missing != null && !missing.contains(child))) continue;
            expandable = true;
            if (folded) break;
            // 保留原始下标。切换“仅看缺料”后，折叠状态仍然对应原来的分支。
            TreeVolume branch = layoutRecursive(child, depth + 1, path + "/" + i, collapsed, missing);
            children.add(branch.nodes.get(0));
            if (combined == null) combined = branch;
            else combined.addToRight(branch, H_GAP);
        }
        int x = 0;
        if (combined == null) {
            combined = new TreeVolume();
        } else {
            // 子树宽度可能差别很大。父节点放在两个最外侧的直接子节点中间，单子节点正好垂直相连。
            x = (children.get(0).x + children.get(children.size() - 1).x) / 2;
        }
        PositionedNode head = new PositionedNode(node, null, x, depth * V_SPACING, NODE_W, NODE_H, depth,
                path, expandable, expandable && folded);
        for (PositionedNode child : children) child.parent = head;
        combined.addHead(head, depth);
        return combined;
    }

    /** 屏幕坐标相对于画布左上角。拖动和缩放只改视口，复用已排好的树。 */
    public static final class Viewport {
        private double offsetX;
        private double offsetY;
        private double scale = 1;
        private double minScale = 0.25;

        public void fit(TreeVolume tree, int width, int height) {
            int left = tree.getMinLeft();
            int right = tree.getMaxRight();
            int bottom = tree.getMaxBottom() + 20; // 折叠按钮在图标下方
            double scaleX = Math.max(1, width - 24) / (double) Math.max(1, right - left);
            double scaleY = Math.max(1, height - 24) / (double) bottom;
            scale = Math.min(1.25, Math.min(scaleX, scaleY));
            minScale = Math.min(0.25, scale);
            offsetX = (width - (left + right) * scale) / 2;
            offsetY = (height - bottom * scale) / 2;
        }

        public void pan(double dx, double dy) {
            offsetX += dx;
            offsetY += dy;
        }

        public void zoomAt(double anchorX, double anchorY, double factor) {
            double wx = worldX(anchorX);
            double wy = worldY(anchorY);
            scale = Math.max(minScale, Math.min(2.5, scale * factor));
            offsetX = anchorX - wx * scale;
            offsetY = anchorY - wy * scale;
        }

        public double scale() { return scale; }
        public int screenX(double worldX) { return (int) Math.round(offsetX + worldX * scale); }
        public int screenY(double worldY) { return (int) Math.round(offsetY + worldY * scale); }
        public double worldX(double sx) { return (sx - offsetX) / scale; }
        public double worldY(double sy) { return (sy - offsetY) / scale; }

        public PositionedNode hit(TreeVolume tree, double sx, double sy) {
            double wx = worldX(sx);
            double wy = worldY(sy);
            for (PositionedNode node : tree.nodes) {
                if (node.contains(wx, wy) || node.containsProcess(wx, wy)) return node;
            }
            return null;
        }
    }
}
