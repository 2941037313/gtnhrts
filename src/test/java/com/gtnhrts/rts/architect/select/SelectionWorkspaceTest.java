package com.gtnhrts.rts.architect.select;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.world.BlockPos;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class SelectionWorkspaceTest {
    @Test
    void inputGateAndEnterAcceptOnlyRealWorldInputWhileCameraActive() {
        InputEvent valid = new InputEvent(10L, InputKind.KEY, InputOwner.WORLD, 28, 0, 0, 0, false);
        InputEvent synthetic = new InputEvent(10L, InputKind.KEY, InputOwner.WORLD, 28, 0, 0, 0, true);
        assertTrue(SelectInputGate.accepts(valid, true));
        assertGateRejected(SelectInputGate.check(valid, false), SelectionCode.CAMERA_INACTIVE);
        assertGateRejected(SelectInputGate.check(synthetic, true), SelectionCode.SYNTHETIC_INPUT);
        assertGateRejected(SelectInputGate.check(null, true), SelectionCode.SYNTHETIC_INPUT);
        for (InputOwner owner : InputOwner.values()) {
            if (owner == InputOwner.WORLD) continue;
            InputEvent ui = new InputEvent(10L, InputKind.KEY, owner, 28, 0, 0, 0, false);
            assertGateRejected(SelectInputGate.check(ui, true), SelectionCode.UI_OWNED);
            assertFalse(SelectInputGate.accepts(ui, true), owner.name());
        }

        SelectionTestFixture f = new SelectionTestFixture();
        AtomicInteger planSentinel = new AtomicInteger(31);
        AtomicInteger taskSentinel = new AtomicInteger(47);
        f.ws.switchTool(SelectionTool.POINT);
        assertTrue(f.click(p(2, 60, 2)).isEmpty());
        SelectionClip expected = f.ws.currentClip().orElseThrow();
        SelectionClip fromEnter = f.ws.confirmFromInput(valid, true);
        assertNotNull(fromEnter);
        assertEquals(expected, fromEnter);
        assertTrue(f.ws.lastRejection().isEmpty());
        assertNull(f.ws.confirmFromInput(valid, false));
        assertEquals(SelectionCode.CAMERA_INACTIVE, f.ws.lastRejection().orElseThrow().reason());
        assertNull(f.ws.confirmFromInput(synthetic, true));
        assertEquals(SelectionCode.SYNTHETIC_INPUT, f.ws.lastRejection().orElseThrow().reason());
        InputEvent modal = new InputEvent(10L, InputKind.KEY, InputOwner.MODAL, 28, 0, 0, 0, false);
        assertNull(f.ws.confirmFromInput(modal, true));
        assertEquals(SelectionCode.UI_OWNED, f.ws.lastRejection().orElseThrow().reason());
        assertEquals(expected, f.ws.currentClip().orElseThrow(), "rejected Enter never changes selection");
        assertTrue(f.ws.confirmFromInput(valid, true) != null);
        assertEquals(31, planSentinel.get());
        assertEquals(47, taskSentinel.get());

        SelectionTestFixture none = new SelectionTestFixture();
        assertNull(none.ws.confirm());
        assertEquals(SelectionCode.NO_SELECTION, none.ws.lastRejection().orElseThrow().reason());
        assertNull(none.ws.lastRejection().orElseThrow().rtsCode());
        assertTrue(none.ws.snapshot().empty());
        assertFalse(none.ws.snapshot().hasSelection());
    }

    @Test
    void uiYieldOrCameraDeactivationCancelsUncommittedDragButKeepsCommittedSelection() {
        SelectionTestFixture f = new SelectionTestFixture();
        f.ws.switchTool(SelectionTool.BOX);
        assertTrue(f.click(p(1, 60, 1)).isEmpty());
        assertTrue(f.click(p(2, 61, 2)).isEmpty());
        SelectionBox committed = f.ws.box().orElseThrow();
        SelectionClip committedClip = f.ws.currentClip().orElseThrow();
        assertEquals(0, f.ws.history().undoSize(), "first committed box has no prior history state");

        assertTrue(f.click(p(5, 65, 5)).isEmpty()); // uncommitted new box
        assertEquals(SelectionState.PICKING, f.ws.state());
        f.ws.onUiYield();
        assertEquals(SelectionState.READY, f.ws.state());
        assertEquals(committed, f.ws.box().orElseThrow());
        assertEquals(committedClip, f.ws.currentClip().orElseThrow());
        assertEquals(0, f.ws.history().undoSize(), "cancelled drag does not enter history");

        SelectionHandle handle = SelectionHandles.handles(committed).stream()
                .filter(h -> h.kind() == HandleKind.CORNER && h.pos().equals(committed.first())).findFirst().orElseThrow();
        assertTrue(f.ws.beginHandleDrag(handle).isEmpty());
        assertTrue(f.ws.dragHandleTo(p(5, 66, 4), Face.UP, true, SnapMode.BLOCK).isEmpty());
        assertNotEquals(committed, f.ws.box().orElseThrow());
        f.ws.onCameraDeactivated();
        assertEquals(SelectionState.READY, f.ws.state());
        assertEquals(committed, f.ws.box().orElseThrow());
        assertNotNull(f.ws.confirm());

        SelectionTestFixture empty = new SelectionTestFixture();
        empty.ws.switchTool(SelectionTool.BOX);
        assertTrue(empty.click(p(1, 60, 1)).isEmpty());
        empty.ws.onUiYield();
        assertTrue(empty.ws.box().isEmpty());
        assertTrue(empty.ws.currentClip().isEmpty());
        assertEquals(SelectionState.IDLE, empty.ws.state());
        assertNull(empty.ws.confirm());
    }

    @Test
    void switchingToolsClearsThatToolsSelectionPinAndHistoryAndNeverInheritsOtherPins() {
        SelectionTestFixture f = new SelectionTestFixture();
        f.ws.switchTool(SelectionTool.BOX);
        assertTrue(f.click(p(1, 60, 1)).isEmpty());
        assertTrue(f.click(p(2, 61, 2)).isEmpty());
        assertTrue(f.ws.pinCurrent("pin-box", "source-box", p(1, 60, 1), new SelectionSize(2, 2, 2)).isEmpty());
        SelectionPin boxPin = f.ws.snapshot().pin();
        assertNotNull(boxPin);
        assertEquals(SelectionTool.BOX, boxPin.tool());
        assertEquals(p(1, 60, 1), boxPin.anchor());
        assertEquals(new SelectionSize(2, 2, 2), boxPin.size());

        f.ws.switchTool(SelectionTool.POINT);
        assertTrue(f.ws.box().isEmpty());
        assertTrue(f.ws.region().isEmpty());
        assertTrue(f.ws.currentClip().isEmpty());
        assertNull(f.ws.snapshot().pin(), "other tool pin is not inherited or shown as current");
        assertEquals(SelectionState.IDLE, f.ws.state());
        assertEquals(0, f.ws.history().undoSize());
        assertFalse(f.ws.undo());
        assertNull(f.ws.confirm());

        assertTrue(f.click(p(3, 60, 3)).isEmpty());
        assertTrue(f.ws.pinCurrent("pin-point", "source-point", p(3, 60, 3), new SelectionSize(1, 1, 1)).isEmpty());
        assertEquals(SelectionTool.POINT, f.ws.snapshot().pin().tool());
        f.ws.switchTool(SelectionTool.BOX);
        assertNull(f.ws.snapshot().pin());
        f.ws.switchTool(SelectionTool.POINT);
        assertNull(f.ws.snapshot().pin(), "re-entering cleared the old point pin");
        assertTrue(f.ws.box().isEmpty());

        SelectionTestFixture invalid = new SelectionTestFixture();
        assertRejected(invalid.ws.pinCurrent("p", "s", p(1, 60, 1), new SelectionSize(1, 1, 1)),
                SelectionCode.NO_SELECTION, null);
        invalid.ws.switchTool(SelectionTool.POINT);
        assertTrue(invalid.click(p(1, 60, 1)).isEmpty());
        assertRejected(invalid.ws.pinCurrent(" ", "source", p(1, 60, 1), new SelectionSize(1, 1, 1)),
                SelectionCode.INVALID_BOX, "RTS-BLD-006");
        assertRejected(invalid.ws.pinCurrent("p", "source", p(1, 71, 1), new SelectionSize(1, 1, 1)),
                SelectionCode.OUT_OF_BOUNDS, "RTS-BLD-001");
        assertRejected(invalid.ws.pinCurrent("p", "source", p(1, 60, 1), new SelectionSize(513, 1, 1)),
                SelectionCode.LIMIT_EXCEEDED, "RTS-BLD-007");
        assertNull(invalid.ws.snapshot().pin(), "invalid explicit pin leaves no pin");
    }

    @Test
    void revisionChangeMakesClipStaleAndConfirmRejectedUntilNewSelectionIsCommitted() {
        SelectionTestFixture f = new SelectionTestFixture();
        f.ws.switchTool(SelectionTool.BOX);
        assertTrue(f.click(p(1, 60, 1)).isEmpty());
        assertTrue(f.click(p(2, 61, 2)).isEmpty());
        assertEquals(SelectionState.READY, f.ws.state());
        assertFalse(f.ws.currentClip().orElseThrow().stale());
        SelectionClip originallyConsumed = f.ws.confirm();
        assertNotNull(originallyConsumed);
        assertFalse(originallyConsumed.stale());

        Optional<SelectionRejection> changed = f.ws.onWorldSnapshot(
                SelectionBoxTestSupport.snapshot(0, 8L, 101L, Set.of()));
        assertTrue(changed.isPresent());
        assertEquals(SelectionCode.STALE, changed.get().reason());
        assertEquals("SEL_STALE", changed.get().code());
        assertNull(changed.get().rtsCode());
        assertEquals(SelectionState.STALE, f.ws.state());
        assertEquals(8L, f.ws.worldRevision());
        assertTrue(f.ws.currentClip().isPresent());
        assertTrue(f.ws.currentClip().orElseThrow().stale(), "old selection clip must be marked stale");
        assertFalse(f.ws.currentClip().orElseThrow().empty());
        assertNull(f.ws.confirm(), "confirm must refuse stale clip");
        assertEquals(SelectionCode.STALE, f.ws.lastRejection().orElseThrow().reason());
        assertNull(f.ws.confirmFromInput(new InputEvent(11L, InputKind.KEY, InputOwner.WORLD, 28, 0, 0, 0, false),
                true));

        // Starting a new pick at the current revision clears staleness and commits a fresh valid clip.
        assertTrue(f.click(p(3, 61, 3)).isEmpty());
        assertTrue(f.click(p(4, 62, 4)).isEmpty());
        assertEquals(SelectionState.READY, f.ws.state());
        assertFalse(f.ws.currentClip().orElseThrow().stale());
        assertNotNull(f.ws.confirm());
    }

    @Test
    void unloadedSelectedCornerAndDimensionChangeClearOrStaleWithC06Codes() {
        SelectionTestFixture unloaded = new SelectionTestFixture();
        unloaded.ws.switchTool(SelectionTool.POINT);
        assertTrue(unloaded.click(p(2, 60, 2)).isEmpty());
        assertNotNull(unloaded.ws.confirm());
        Set<BlockPos> missing = Set.of(new BlockPos(2, 60, 2));
        Optional<SelectionRejection> changed = unloaded.ws.onWorldSnapshot(
                SelectionBoxTestSupport.snapshot(0, 7L, 101L, missing));
        assertTrue(changed.isPresent());
        assertEquals(SelectionCode.UNLOADED, changed.get().reason());
        assertEquals("RTS-BLD-016", changed.get().rtsCode());
        assertEquals(p(2, 60, 2), changed.get().at());
        assertEquals(SelectionState.STALE, unloaded.ws.state());
        assertTrue(unloaded.ws.currentClip().orElseThrow().stale());
        assertNull(unloaded.ws.confirm());
        assertEquals(SelectionCode.UNLOADED, unloaded.ws.lastRejection().orElseThrow().reason());

        SelectionTestFixture dimension = new SelectionTestFixture();
        dimension.ws.switchTool(SelectionTool.BOX);
        assertTrue(dimension.click(p(1, 60, 1)).isEmpty());
        assertTrue(dimension.click(p(2, 61, 2)).isEmpty());
        assertTrue(dimension.ws.pinCurrent("pin", "src", p(1, 60, 1), new SelectionSize(2, 2, 2)).isEmpty());
        Optional<SelectionRejection> moved = dimension.ws.onWorldSnapshot(
                SelectionBoxTestSupport.snapshot(1, 9L, 102L, Set.of()));
        assertTrue(moved.isPresent());
        assertEquals(SelectionCode.DIMENSION_MISMATCH, moved.get().reason());
        assertEquals("RTS-BLD-015", moved.get().rtsCode());
        assertEquals(1, dimension.ws.dimension());
        assertTrue(dimension.ws.box().isEmpty());
        assertTrue(dimension.ws.region().isEmpty());
        assertTrue(dimension.ws.currentClip().isEmpty());
        assertNull(dimension.ws.snapshot().pin());
        assertEquals(SelectionState.STALE, dimension.ws.state());
        assertFalse(dimension.ws.history().canUndo(), "dimension change clears selection history");
        assertNull(dimension.ws.confirm());
        assertEquals(SelectionCode.NO_SELECTION, dimension.ws.lastRejection().orElseThrow().reason());

        assertTrue(dimension.click(p(1, 60, 1)).isEmpty(), "new dimension accepts a fresh pick");
        assertTrue(dimension.click(p(2, 61, 2)).isEmpty());
        assertEquals(SelectionState.READY, dimension.ws.state());
        assertNotNull(dimension.ws.confirm());
    }

    @Test
    void fakeCameraPortProvidesHitsAndProjectionWithoutAnyCameraOrWorldReadInWorkspace() {
        SelectionTestFixture f = new SelectionTestFixture();
        AtomicInteger pickCalls = new AtomicInteger();
        AtomicInteger projectCalls = new AtomicInteger();
        SelectCameraPort port = new SelectCameraPort() {
            @Override
            public boolean selectionActive() {
                return true;
            }

            @Override
            public Optional<Hit> pick(double screenX, double screenY) {
                pickCalls.incrementAndGet();
                return Optional.of(new Hit(p(2, 60, 2), Face.UP, true));
            }

            @Override
            public Optional<ScreenPoint> project(GridPos pos) {
                projectCalls.incrementAndGet();
                return Optional.of(new ScreenPoint(10.5d, 20.5d));
            }
        };
        assertTrue(port.selectionActive());
        SelectCameraPort.Hit hit = port.pick(10.5d, 20.5d).orElseThrow();
        f.ws.switchTool(SelectionTool.POINT);
        assertTrue(f.ws.click(hit.pos(), hit.face(), hit.loaded(), SnapMode.BLOCK).isEmpty());
        SelectionClip clip = f.ws.confirm();
        assertNotNull(clip);
        assertEquals(p(2, 60, 2), clip.first());
        assertEquals(new SelectCameraPort.ScreenPoint(10.5d, 20.5d), port.project(clip.first()).orElseThrow());
        assertEquals(1, pickCalls.get());
        assertEquals(1, projectCalls.get());

        SelectionTestFixture unloaded = new SelectionTestFixture();
        unloaded.ws.switchTool(SelectionTool.POINT);
        SelectCameraPort.Hit unreal = new SelectCameraPort.Hit(p(2, 60, 2), Face.UP, false);
        Optional<SelectionRejection> rejection = unloaded.ws.click(unreal.pos(), unreal.face(), unreal.loaded(),
                SnapMode.BLOCK);
        assertTrue(rejection.isPresent());
        assertEquals(SelectionCode.UNLOADED, rejection.get().reason());
        assertTrue(unloaded.ws.box().isEmpty());
        assertTrue(unloaded.ws.currentClip().isEmpty());
    }

    private static GridPos p(int x, int y, int z) {
        return new GridPos(x, y, z);
    }

    private static void assertGateRejected(Optional<SelectionRejection> result, SelectionCode code) {
        assertTrue(result.isPresent());
        assertEquals(code, result.get().reason());
        assertNull(result.get().rtsCode(), "internal SEL_* gate token is not a C06 code");
    }

    private static void assertRejected(Optional<SelectionRejection> result, SelectionCode code, String rtsCode) {
        assertTrue(result.isPresent());
        assertEquals(code, result.get().reason());
        assertEquals(rtsCode, result.get().rtsCode());
    }
}
