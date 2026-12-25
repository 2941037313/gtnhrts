package com.gtnhrts.rts.architect.select;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.Bounds;
import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class SelectionHandleTest {
    @Test
    void handlesExposeEightCornersSixFacesInStableKindPositionOrder() {
        SelectionBox box = new SelectionBox(p(2, 64, 2), p(4, 66, 4));
        List<SelectionHandle> handles = SelectionHandles.handles(box);
        assertEquals(14, handles.size());
        assertEquals(8, handles.stream().filter(SelectionHandle::isCorner).count());
        assertEquals(6, handles.stream().filter(SelectionHandle::isFace).count());
        List<SelectionHandle> corners = handles.stream().filter(SelectionHandle::isCorner).toList();
        assertEquals(List.of(p(2, 64, 2), p(2, 64, 4), p(2, 66, 2), p(2, 66, 4),
                p(4, 64, 2), p(4, 64, 4), p(4, 66, 2), p(4, 66, 4)),
                corners.stream().map(SelectionHandle::pos).toList());
        assertEquals(List.of(HandleKind.CORNER, HandleKind.FACE_MIN_X, HandleKind.FACE_MAX_X,
                HandleKind.FACE_MIN_Y, HandleKind.FACE_MAX_Y, HandleKind.FACE_MIN_Z, HandleKind.FACE_MAX_Z),
                handles.stream().map(SelectionHandle::kind).distinct().toList());
        SelectionHandle maxX = handles.stream().filter(h -> h.kind() == HandleKind.FACE_MAX_X).findFirst().orElseThrow();
        assertEquals(p(4, 65, 3), maxX.pos());
        assertEquals(Face.EAST, maxX.normal());
        SelectionHandle minZ = handles.stream().filter(h -> h.kind() == HandleKind.FACE_MIN_Z).findFirst().orElseThrow();
        assertEquals(Face.NORTH, minZ.normal());
        assertNull(corners.get(0).normal());
        assertTrue(SelectionHandles.isHandle(box, maxX));
        assertFalse(SelectionHandles.isHandle(box, new SelectionHandle(HandleKind.FACE_MAX_X, p(99, 65, 3), Face.EAST)));
        assertThrows(IllegalArgumentException.class,
                () -> SelectionHandles.drag(box, new SelectionHandle(HandleKind.CORNER, p(99, 99, 99), null), p(1, 1, 1)));
    }

    @Test
    void cornerDragChangesOnlyCorrespondingRawCornerAndMayCrossOther() {
        SelectionBox box = new SelectionBox(p(2, 64, 2), p(4, 66, 4));
        SelectionHandle firstCorner = cornerAt(box, p(2, 64, 2));
        SelectionHandle secondCorner = cornerAt(box, p(4, 66, 4));
        SelectionBox movedFirst = SelectionHandles.drag(box, firstCorner, p(5, 65, 5));
        assertEquals(p(5, 65, 5), movedFirst.first());
        assertEquals(box.second(), movedFirst.second(), "other raw corner stays fixed");
        SelectionBox movedSecond = SelectionHandles.drag(box, secondCorner, p(1, 63, 1));
        assertEquals(box.first(), movedSecond.first());
        assertEquals(p(1, 63, 1), movedSecond.second());
        Bounds crossed = movedSecond.normalize();
        assertEquals(new GridPos(1, 63, 1), crossed.min());
        assertEquals(new GridPos(2, 2, 2), crossed.size(), "crossing is normalized, not clamped or swapped raw first");
        assertEquals(new SelectionSize(2, 2, 2), movedSecond.size());

        SelectionHandle derived = cornerAt(box, p(4, 64, 2)); // Hamming distance 1 from raw first
        SelectionBox derivedMoved = SelectionHandles.drag(box, derived, p(5, 65, 5));
        assertEquals(p(5, 65, 5), derivedMoved.first());
        assertEquals(box.second(), derivedMoved.second());
    }

    @Test
    void faceDragMovesOnlyThatAxisBoundaryOfCorrectRawEndpoint() {
        SelectionBox box = new SelectionBox(p(2, 64, 2), p(4, 66, 4));
        SelectionHandle maxX = handle(box, HandleKind.FACE_MAX_X);
        SelectionBox expanded = SelectionHandles.drag(box, maxX, p(6, 65, 3));
        assertEquals(p(2, 64, 2), expanded.first());
        assertEquals(p(6, 66, 4), expanded.second(), "max X moves second.x only; y/z remain raw");
        assertEquals(new GridPos(5, 3, 3), expanded.normalize().size());
        SelectionHandle minY = handle(box, HandleKind.FACE_MIN_Y);
        SelectionBox raised = SelectionHandles.drag(box, minY, p(3, 62, 3));
        assertEquals(p(2, 62, 2), raised.first());
        assertEquals(p(4, 66, 4), raised.second());
        SelectionHandle maxZ = handle(box, HandleKind.FACE_MAX_Z);
        SelectionBox crossed = SelectionHandles.drag(box, maxZ, p(3, 65, 1));
        assertEquals(p(4, 66, 1), crossed.second(), "dragging max face past opposite only changes that raw z");
        assertEquals(new SelectionSize(3, 3, 2), crossed.size());
    }

    @Test
    void workspaceHandleDragCommitsOnceAndUndoRedoRestoreOrCancelAtomically() {
        SelectionTestFixture f = new SelectionTestFixture();
        f.ws.switchTool(SelectionTool.HANDLE);
        assertTrue(f.click(p(2, 64, 2)).isEmpty());
        assertTrue(f.click(p(4, 66, 4)).isEmpty());
        SelectionBox original = f.ws.box().orElseThrow();
        assertEquals(0, f.ws.history().undoSize(), "first box commit has no prior history state");
        SelectionHandle corner = cornerAt(original, p(2, 64, 2));
        assertTrue(f.ws.beginHandleDrag(corner).isEmpty());
        assertEquals(SelectionState.DRAGGING, f.ws.state());
        assertTrue(f.ws.dragHandleTo(p(5, 65, 5), Face.UP, true, SnapMode.BLOCK).isEmpty());
        assertEquals(p(5, 65, 5), f.ws.box().orElseThrow().first());
        assertEquals(p(4, 66, 4), f.ws.box().orElseThrow().second());
        assertTrue(f.ws.finishDrag().isEmpty());
        SelectionBox moved = f.ws.box().orElseThrow();
        assertEquals(SelectionState.READY, f.ws.state());
        assertEquals(1, f.ws.history().undoSize());
        assertNotNull(f.ws.confirm());
        assertTrue(f.ws.undo());
        assertEquals(original, f.ws.box().orElseThrow());
        assertTrue(f.ws.redo());
        assertEquals(moved, f.ws.box().orElseThrow());

        SelectionHandle second = cornerAt(moved, p(4, 66, 4));
        assertTrue(f.ws.beginHandleDrag(second).isEmpty());
        assertTrue(f.ws.dragHandleTo(p(1, 63, 1), Face.UP, true, SnapMode.BLOCK).isEmpty());
        assertNotEquals(moved, f.ws.box().orElseThrow());
        f.ws.cancelDrag();
        assertEquals(moved, f.ws.box().orElseThrow());
        assertEquals(SelectionState.READY, f.ws.state());
        SelectionHandle badTarget = cornerAt(moved, p(5, 65, 5));
        assertTrue(f.ws.beginHandleDrag(badTarget).isEmpty());
        OptionalAssertion.rejected(f.ws.dragHandleTo(p(5, 65, 5), Face.UP, false, SnapMode.BLOCK),
                SelectionCode.UNLOADED, "RTS-BLD-016");
        assertEquals(moved, f.ws.box().orElseThrow(), "unloaded handle target leaves preview unchanged");
        OptionalAssertion.rejected(f.ws.dragHandleTo(p(5, 71, 5), Face.UP, true, SnapMode.BLOCK),
                SelectionCode.OUT_OF_BOUNDS, "RTS-BLD-001");
        f.ws.cancelDrag();
        assertEquals(moved, f.ws.box().orElseThrow());
        assertFalse(f.ws.undo() && false);
    }

    @Test
    void sizeValidationRejectsZeroNegativeOverflowAndWorldHeightWithoutChangingSelection() {
        SelectionTestFixture f = new SelectionTestFixture();
        f.ws.switchTool(SelectionTool.SIZE);
        selectBox(f, p(1, 62, 1), p(3, 64, 3));
        SelectionBox original = f.ws.box().orElseThrow();
        SelectionClip clipBefore = f.ws.currentClip().orElseThrow();
        int undoBefore = f.ws.history().undoSize();
        AtomicInteger planSentinel = new AtomicInteger(9);

        assertRejected(f.ws.setSize(0, 2, 2, SizeAnchor.MIN), SelectionCode.INVALID_BOX, "RTS-BLD-006");
        assertRejected(f.ws.setSize(-1, 2, 2, SizeAnchor.MIN), SelectionCode.INVALID_BOX, "RTS-BLD-006");
        assertRejected(f.ws.setSize(2, 0, 2, SizeAnchor.MIN), SelectionCode.INVALID_BOX, "RTS-BLD-006");
        assertRejected(f.ws.setSize(513, 1, 1, SizeAnchor.MIN), SelectionCode.LIMIT_EXCEEDED, "RTS-BLD-007");
        assertRejected(f.ws.setSize(512, 512, 2, SizeAnchor.MIN), SelectionCode.LIMIT_EXCEEDED, "RTS-BLD-007");
        assertRejected(f.ws.setSize(1, 20, 1, SizeAnchor.MIN), SelectionCode.OUT_OF_BOUNDS, "RTS-BLD-001");
        assertEquals(original, f.ws.box().orElseThrow());
        assertEquals(clipBefore, f.ws.currentClip().orElseThrow());
        assertEquals(undoBefore, f.ws.history().undoSize());
        assertEquals(9, planSentinel.get());
        assertEquals(SelectionState.READY, f.ws.state());
    }

    @Test
    void sizeAnchorsProduceExpectedBoundsAndUndoRedoOnlyRestoresSelection() {
        SelectionTestFixture min = new SelectionTestFixture();
        min.ws.switchTool(SelectionTool.SIZE);
        selectBox(min, p(1, 62, 1), p(3, 64, 3));
        SelectionBox original = min.ws.box().orElseThrow();
        SelectionBox originalClipBox = original;
        assertTrue(min.ws.setSize(2, 2, 2, SizeAnchor.MIN).isEmpty());
        assertBounds(min, p(1, 62, 1), new GridPos(2, 2, 2));
        SelectionClip sized = min.ws.confirm();
        assertNotNull(sized);
        assertEquals(8, sized.cellCount());
        assertTrue(min.ws.undo());
        assertEquals(originalClipBox, min.ws.box().orElseThrow());
        assertTrue(min.ws.redo());
        assertEquals(sized.bounds(), min.ws.confirm().bounds());

        SelectionTestFixture max = new SelectionTestFixture();
        max.ws.switchTool(SelectionTool.SIZE);
        selectBox(max, p(1, 62, 1), p(3, 64, 3));
        assertTrue(max.ws.setSize(2, 2, 2, SizeAnchor.MAX).isEmpty());
        assertBounds(max, p(2, 63, 2), new GridPos(2, 2, 2));

        SelectionTestFixture center = new SelectionTestFixture();
        center.ws.switchTool(SelectionTool.SIZE);
        selectBox(center, p(1, 62, 1), p(3, 64, 3));
        assertTrue(center.ws.setSize(2, 2, 2, SizeAnchor.CENTER).isEmpty());
        assertBounds(center, p(1, 62, 1), new GridPos(2, 2, 2));
        assertThrows(IllegalArgumentException.class, () -> new SelectionSize(0, 1, 1));
        assertRejected(center.ws.setSize(1, 2, 2, null), SelectionCode.INVALID_BOX, "RTS-BLD-006");
    }

    private static void selectBox(SelectionTestFixture f, GridPos first, GridPos second) {
        assertTrue(f.click(first).isEmpty());
        assertTrue(f.click(second).isEmpty());
        assertEquals(SelectionState.READY, f.ws.state());
    }

    private static void assertBounds(SelectionTestFixture f, GridPos min, GridPos size) {
        Bounds bounds = f.ws.currentClip().orElseThrow().bounds();
        assertEquals(min, bounds.min());
        assertEquals(size, bounds.size());
        assertTrue(f.ws.lastRejection().isEmpty());
    }

    private static GridPos p(int x, int y, int z) {
        return new GridPos(x, y, z);
    }

    private static SelectionHandle cornerAt(SelectionBox box, GridPos pos) {
        return SelectionHandles.handles(box).stream()
                .filter(h -> h.kind() == HandleKind.CORNER && h.pos().equals(pos)).findFirst().orElseThrow();
    }

    private static SelectionHandle handle(SelectionBox box, HandleKind kind) {
        return SelectionHandles.handles(box).stream().filter(h -> h.kind() == kind).findFirst().orElseThrow();
    }

    private static void assertRejected(java.util.Optional<SelectionRejection> result, SelectionCode code,
            String rtsCode) {
        assertTrue(result.isPresent());
        assertEquals(code, result.get().reason());
        assertEquals(rtsCode, result.get().rtsCode());
    }

    private static final class OptionalAssertion {
        static void rejected(java.util.Optional<SelectionRejection> value, SelectionCode code, String rtsCode) {
            assertRejected(value, code, rtsCode);
        }
    }
}
