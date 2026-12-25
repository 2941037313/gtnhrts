package com.gtnhrts.rts.architect.select;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Pure 8-corner/6-face handles. A dragged corner updates whichever raw endpoint (first/second)
 * is within Hamming distance <=1 of that handle; other raw endpoint stays fixed and may be crossed.
 * Face handles move only that axis boundary of the raw endpoint holding it.
 */
public final class SelectionHandles {
    private static final Comparator<SelectionHandle> ORDER = Comparator.comparingInt(
            (SelectionHandle handle) -> handle.kind().ordinal())
            .thenComparingInt(handle -> handle.pos().x())
            .thenComparingInt(handle -> handle.pos().y())
            .thenComparingInt(handle -> handle.pos().z());

    private SelectionHandles() {
    }

    public static List<SelectionHandle> handles(SelectionBox box) {
        Objects.requireNonNull(box, "box");
        GridPos min = box.min();
        GridPos max = box.max();
        List<SelectionHandle> out = new ArrayList<>(14);
        int[] xs = {min.x(), max.x()};
        int[] ys = {min.y(), max.y()};
        int[] zs = {min.z(), max.z()};
        for (int x : xs) {
            for (int y : ys) {
                for (int z : zs) {
                    out.add(new SelectionHandle(HandleKind.CORNER, new GridPos(x, y, z), null));
                }
            }
        }
        int midY = midpoint(min.y(), max.y());
        int midX = midpoint(min.x(), max.x());
        int midZ = midpoint(min.z(), max.z());
        out.add(new SelectionHandle(HandleKind.FACE_MIN_X, new GridPos(min.x(), midY, midZ), Face.WEST));
        out.add(new SelectionHandle(HandleKind.FACE_MAX_X, new GridPos(max.x(), midY, midZ), Face.EAST));
        out.add(new SelectionHandle(HandleKind.FACE_MIN_Y, new GridPos(midX, min.y(), midZ), Face.DOWN));
        out.add(new SelectionHandle(HandleKind.FACE_MAX_Y, new GridPos(midX, max.y(), midZ), Face.UP));
        out.add(new SelectionHandle(HandleKind.FACE_MIN_Z, new GridPos(midX, midY, min.z()), Face.NORTH));
        out.add(new SelectionHandle(HandleKind.FACE_MAX_Z, new GridPos(midX, midY, max.z()), Face.SOUTH));
        out.sort(ORDER);
        return List.copyOf(out);
    }

    public static boolean isHandle(SelectionBox box, SelectionHandle handle) {
        if (box == null || handle == null) return false;
        return handles(box).contains(handle);
    }

    /**
     * Pure geometry move; world-height/limit/loaded validation belongs to SelectionWorkspace.
     * @throws IllegalArgumentException if handle does not belong to the supplied box.
     */
    public static SelectionBox drag(SelectionBox box, SelectionHandle handle, GridPos target) {
        Objects.requireNonNull(box, "box");
        Objects.requireNonNull(handle, "handle");
        Objects.requireNonNull(target, "target");
        if (!isHandle(box, handle)) {
            throw new IllegalArgumentException("handle does not belong to selection box");
        }
        GridPos first = box.first();
        GridPos second = box.second();
        if (handle.kind() == HandleKind.CORNER) {
            int toFirst = hamming(handle.pos(), first);
            int toSecond = hamming(handle.pos(), second);
            if (toFirst <= toSecond) {
                return new SelectionBox(target, second);
            }
            return new SelectionBox(first, target);
        }
        return dragFace(box, handle.kind(), target);
    }

    private static SelectionBox dragFace(SelectionBox box, HandleKind kind, GridPos target) {
        GridPos first = box.first();
        GridPos second = box.second();
        return switch (kind) {
            case FACE_MIN_X -> first.x() <= second.x()
                    ? new SelectionBox(new GridPos(target.x(), first.y(), first.z()), second)
                    : new SelectionBox(first, new GridPos(target.x(), second.y(), second.z()));
            case FACE_MAX_X -> first.x() >= second.x()
                    ? new SelectionBox(new GridPos(target.x(), first.y(), first.z()), second)
                    : new SelectionBox(first, new GridPos(target.x(), second.y(), second.z()));
            case FACE_MIN_Y -> first.y() <= second.y()
                    ? new SelectionBox(new GridPos(first.x(), target.y(), first.z()), second)
                    : new SelectionBox(first, new GridPos(second.x(), target.y(), second.z()));
            case FACE_MAX_Y -> first.y() >= second.y()
                    ? new SelectionBox(new GridPos(first.x(), target.y(), first.z()), second)
                    : new SelectionBox(first, new GridPos(second.x(), target.y(), second.z()));
            case FACE_MIN_Z -> first.z() <= second.z()
                    ? new SelectionBox(new GridPos(first.x(), first.y(), target.z()), second)
                    : new SelectionBox(first, new GridPos(second.x(), second.y(), target.z()));
            case FACE_MAX_Z -> first.z() >= second.z()
                    ? new SelectionBox(new GridPos(first.x(), first.y(), target.z()), second)
                    : new SelectionBox(first, new GridPos(second.x(), second.y(), target.z()));
            case CORNER -> throw new IllegalArgumentException("not a face handle");
        };
    }

    private static int hamming(GridPos a, GridPos b) {
        return (a.x() == b.x() ? 0 : 1) + (a.y() == b.y() ? 0 : 1) + (a.z() == b.z() ? 0 : 1);
    }

    private static int midpoint(int a, int b) {
        return a + (b - a) / 2;
    }
}
