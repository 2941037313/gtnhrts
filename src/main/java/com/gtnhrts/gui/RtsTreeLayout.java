package com.gtnhrts.gui;

import com.gtnhrts.recipe.RecipeTreeNode;

import java.util.ArrayList;
import java.util.List;

/**
 * Non-overlapping per-depth horizontal tree layout adapted from NEI-RecipeTree's TreeVolume algorithm.
 * Pure geometry class (no OpenGL calls) so it can also be unit-tested headlessly.
 */
public final class RtsTreeLayout {
    public static final int NODE_W = 96;
    public static final int NODE_H = 30;
    public static final int H_GAP = 10;
    public static final int V_SPACING = 46;

    public static final class PositionedNode {
        public final RecipeTreeNode data;
        public PositionedNode parent;
        public int x;
        public int y;
        public final int width;
        public final int height;
        public final int depth;

        public PositionedNode(RecipeTreeNode data, PositionedNode parent, int x, int y, int width, int height, int depth) {
            this.data = data;
            this.parent = parent;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.depth = depth;
        }

        public int centerX() {
            return x + width / 2;
        }

        public int bottomY() {
            return y + height;
        }

        public boolean contains(double wx, double wy) {
            return wx >= x && wx <= x + width && wy >= y && wy <= y + height;
        }
    }

    public static final class TreeVolume {
        public final List<PositionedNode> nodes = new ArrayList<>();
        private final List<int[]> depthBounds = new ArrayList<>();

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
                if (n.bottomY() > max) max = n.bottomY();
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
    }

    private RtsTreeLayout() {}

    public static TreeVolume layout(RecipeTreeNode root) {
        if (root == null) return new TreeVolume();
        TreeVolume vol = layoutRecursive(root, null, 0);
        int centerOffset = (vol.getMinLeft() + vol.getMaxRight()) / 2;
        for (PositionedNode n : vol.nodes) {
            n.x -= centerOffset;
        }
        return vol;
    }

    private static TreeVolume layoutRecursive(RecipeTreeNode node, PositionedNode parentPlaceholder, int depth) {
        int y = depth * V_SPACING;
        if (!node.children.isEmpty()) {
            // Lay out children first, then create parent centered above them and link parent refs
            List<TreeVolume> childVols = new ArrayList<>(node.children.size());
            TreeVolume combined = null;
            for (RecipeTreeNode child : node.children) {
                TreeVolume cv = layoutRecursive(child, null, depth + 1);
                childVols.add(cv);
                if (combined == null) {
                    combined = cv;
                } else {
                    combined.addToRight(cv, H_GAP);
                }
            }
            if (combined != null) {
                int headX = (combined.getMinLeft() + combined.getMaxRight()) / 2 - NODE_W / 2;
                PositionedNode head = new PositionedNode(node, parentPlaceholder, headX, y, NODE_W, NODE_H, depth);
                // Bind immediate child parent references in-place so grandchild references stay valid
                for (TreeVolume cv : childVols) {
                    if (!cv.nodes.isEmpty()) {
                        cv.nodes.get(0).parent = head;
                    }
                }
                combined.addHead(head, depth);
                return combined;
            }
        }

        TreeVolume leafVol = new TreeVolume();
        PositionedNode leaf = new PositionedNode(node, parentPlaceholder, 0, y, NODE_W, NODE_H, depth);
        leafVol.nodes.add(leaf);
        leafVol.updateBounds(depth, 0, NODE_W);
        return leafVol;
    }
}
