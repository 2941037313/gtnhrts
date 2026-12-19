package com.gtnhrts.ui.screen;

import com.gtnhrts.building.projection.AreaBoxSelection;
import com.gtnhrts.building.topdown.client.rendering.util.RtsCursorRayMath;
import com.gtnhrts.building.topdown.platform.math.EnumFacing;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AreaBoxHandlesTest {
    private final AreaBoxSelection box = new AreaBoxSelection();
    private final AreaBoxHandles handles = new AreaBoxHandles(box);

    private List<AreaBoxHandles.Handle> overhead(boolean farm) {
        double[] view = RtsCursorRayMath.buildMc1710ModelView(1.62, 0, 90, 0);
        double[] projection = RtsCursorRayMath.buildPerspective(70, 1.5, 0.05, 512);
        return handles.layout((x, y, z) -> RtsCursorRayMath.projectWorldToNdc(x, y, z, view,
                projection, 0.5, 160, 0.5), 900, 600, farm);
    }

    @Test
    void singleBlockOverheadHasSixDistinctTargetsAndBottomCanBePulledUnderground() {
        box.setCornerA(0, 64, 0);
        assertTrue(overhead(false).isEmpty());
        box.setCornerB(0, 64, 0);
        List<AreaBoxHandles.Handle> targets = overhead(false);
        assertEquals(6, targets.size());
        for (AreaBoxHandles.Handle h : targets) {
            assertSame(h, handles.at((int) Math.round(h.x()), (int) Math.round(h.y())));
        }
        assertTrue(handles.press(450, 318));
        assertEquals(EnumFacing.DOWN, handles.activeFace());
        handles.drag(470, 354);
        assertEquals(61, box.getMinY());
        assertEquals(64, box.getMaxY());
        overhead(false);
        handles.drag(470, 354);
        assertEquals(61, box.getMinY());
        handles.drag(450, 318);
        assertEquals(1, box.getHeight());
        handles.release();
        assertFalse(handles.drag(450, 354));
    }

    @Test
    void eachFaceChangesOnlyItsOwnBoundAndStopsAtTheOppositeFace() {
        for (EnumFacing face : EnumFacing.VALUES) {
            box.setCornerA(1, 65, 1);
            box.setCornerB(-1, 63, -1);
            AreaBoxHandles.Handle handle = overhead(false).stream().filter(h -> h.face() == face).findFirst().get();
            int x = (int) Math.round(handle.x()), y = (int) Math.round(handle.y());
            assertTrue(handles.press(x, y));
            int before = box.facePosition(face);
            handles.drag(x + (int) Math.round(handle.dx() * 24), y + (int) Math.round(handle.dy() * 24));
            assertEquals(before + 2 * face.getAxisDirection().getOffset(), box.facePosition(face));
            assertEquals(45L, box.getVolume());
            handles.drag(x - (int) Math.round(handle.dx() * 120), y - (int) Math.round(handle.dy() * 120));
            assertEquals(9L, box.getVolume());
            handles.release();
        }
    }

    @Test
    void farmIsFlatAndCancelStopsDrag() {
        box.setCornerA(-1, 64, -1);
        box.setCornerB(1, 64, 1);
        List<AreaBoxHandles.Handle> targets = overhead(true);
        assertEquals(4, targets.size());
        for (AreaBoxHandles.Handle h : targets) assertEquals(0, h.face().getYOffset());
        AreaBoxHandles.Handle first = targets.get(0);
        assertTrue(handles.press((int) first.x(), (int) first.y()));
        box.cancelOnRightClick(1);
        assertFalse(handles.drag(300, 400));
        assertTrue(overhead(true).isEmpty());
        assertNull(handles.activeFace());
    }
}
