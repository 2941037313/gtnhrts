package com.gtnhrts.ui.island;

import com.gtnhrts.ui.island.IslandLayout.Rect;
import com.gtnhrts.ui.island.IslandLayout.Slot;
import com.gtnhrts.ui.island.IslandLayout.Surface;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class IslandLayoutTest {
    @Test
    void tutorialAndMapShareTheRightEdgeWithoutDoublingTheClearance() {
        var notice = new Rect(960, 0, 1280, 64);
        var map = new Rect(1000, 0, 1280, 210);
        var free = IslandLayout.place(1280, 720, 2, 348, 132, null, null, null);
        var tutorial = IslandLayout.place(1280, 720, 2, 348, 132, null, null, null, notice);
        assertEquals(free.x(), tutorial.x());
        assertEquals(free.y() + notice.bottom(), tutorial.y());
        assertEquals(IslandLayout.place(1280, 720, 2, 348, 132, map, null, null),
                IslandLayout.place(1280, 720, 2, 348, 132, map, null, null, notice));
    }

    @Test void collapsedPillCapturesDragEvenWhenTheTaskPanelIsHidden() {
        var panel = org.mockito.Mockito.mock(TaskIslandPanel.class);
        var drag = new TaskPanelDrag();
        assertTrue(drag.handle(panel, 50, 60, 0, true, 30, 40, 300, 200, true));
        assertTrue(drag.handle(panel, 100, 90, -1, false, 30, 40, 300, 200, false));
        assertEquals(80, drag.x(300));
        assertEquals(70, drag.y(200));
        drag.reset();
        assertFalse(drag.handle(panel, 100, 90, 0, false, 30, 40, 300, 200, false));
        org.mockito.Mockito.verifyNoInteractions(panel);
    }

    @Test
    void dragThresholdAndRelativePositionStayInsideTheScreen() {
        var panel = org.mockito.Mockito.mock(TaskIslandPanel.class);
        org.mockito.Mockito.when(panel.contains(50, 60)).thenReturn(true);
        var drag = new TaskPanelDrag();
        assertFalse(drag.handle(panel, 0, 0, 0, true, 30, 40, 300, 200));
        assertFalse(drag.handle(panel, 50, 60, -1, false, 30, 40, 300, 200));
        assertTrue(drag.handle(panel, 50, 60, 0, true, 30, 40, 300, 200));
        assertTrue(drag.handle(panel, 54, 60, 0, false, 30, 40, 300, 200));
        org.mockito.Mockito.verify(panel).click(50, 60, 0);
        assertTrue(drag.handle(panel, 50, 60, 0, true, 30, 40, 300, 200));
        assertTrue(drag.handle(panel, 900, -1, -1, false, 30, 40, 300, 200));
        assertEquals(300, drag.x(300));
        assertEquals(0, drag.y(200));
        assertEquals(120, drag.x(120));
        assertEquals(0, drag.y(-1));
        int oldX = com.gtnhrts.RtsConfig.taskPanelX, oldY = com.gtnhrts.RtsConfig.taskPanelY;
        try (var config = org.mockito.Mockito.mockStatic(com.gtnhrts.RtsConfig.class)) {
            assertTrue(drag.handle(panel, 170, 120, 0, false, 30, 40, 300, 200));
            config.verify(com.gtnhrts.RtsConfig::save);
            assertEquals(60, drag.x(120));
            assertEquals(40, drag.y(80));
            org.mockito.Mockito.verify(panel, org.mockito.Mockito.times(1)).click(50, 60, 0);
        } finally {
            com.gtnhrts.RtsConfig.taskPanelX = oldX;
            com.gtnhrts.RtsConfig.taskPanelY = oldY;
        }
    }

    @Test
    void journeyMapUsesPhysicalEdgesIncludingLabelsWhileWailaUsesScaledGuiUnits() {
        var map = IslandLayout.minimap(true, new int[]{1614, 0, 1920, 354}, 1280, 720, 1.5);
        assertEquals(new Rect(1076, 0, 1280, 236), map);
        var tooltip = IslandLayout.tooltip(175, 1, 290, 40, .75 * 3 / 1.5);
        assertEquals(new Rect(262.5, 1.5, 697.5, 61.5), tooltip);
        var card = IslandLayout.place(1280, 720, 2, 426, 74, map, tooltip, null);
        assertTrue(card.x() + card.width() > 1260);
        assertTrue(card.y() > map.bottom());
        var taller = IslandLayout.minimap(true, new int[]{1520, 0, 1920, 489}, 1280, 720, 1.5);
        var next = IslandLayout.place(1280, 720, 2, 426, 74, taller, tooltip, null);
        assertEquals((489 - 354) / 1.5, next.y() - card.y());
        assertEquals(card.x(), next.x());
    }

    @Test
    void unavailableDisabledOrMovedMapDoesNotStrandHudAtOldPosition() {
        var disabled = IslandLayout.minimap(false, new int[]{600, 0, 800, 210}, 800, 480, 1);
        assertNull(disabled);
        var tooltip = new Rect(110, 0, 610, 79);
        var clear = IslandLayout.place(800, 480, 2, 374, 74, disabled, tooltip, null);
        assertTrue(clear.y() > tooltip.bottom());
        assertTrue(clear.x() > 400);
        assertEquals(clear, IslandLayout.place(800, 480, 2, 374, 74,
                new Rect(0, 0, 190, 220), tooltip, null));
        for (int[] bad : new int[][] {null, {}, {0, 0, 0, 0}, {300, 0, 200, 100}, {600, 0, 1280, 720}}) {
            var fallback = IslandLayout.minimap(true, bad, 800, 480, 1);
            var slot = IslandLayout.place(800, 480, 2, 374, 74, fallback, tooltip, null);
            assertTrue(slot.y() > clear.y());
            assertTrue(slot.availableHeight() >= 74);
        }
    }

    @Test
    void narrowWindowsAndOversizedMapsLeaveSpaceForCrosshairHotbarAndPlayer() {
        for (double width : new double[] {260, 492, 640, 950, 1280, 2048}) {
            for (double height : new double[] {240, 370, 540, 720, 1080}) {
                var map = new Rect(width * .7, 0, width, height * .65);
                var tooltip = new Rect(width * .55, height * .7, width, height);
                var music = new Rect(width * .32, 0, width * .68, height * .1);
                Slot slot = IslandLayout.place(width, height, 2, 426, 74, map, tooltip, music);
                assertTrue(slot.x() > 0 && slot.x() + slot.width() < width);
                assertTrue(slot.y() > 0 && slot.y() + slot.availableHeight() < height);
                assertClear(slot, map);
                assertClear(slot, tooltip);
                assertClear(slot, music);
                assertClear(slot, new Rect(width / 2 - 10, height / 2 - 10, width / 2 + 10, height / 2 + 10));
                if (width >= 492) assertTrue(slot.availableHeight() >= 74, slot.toString());
            }
        }
    }

    private static void assertClear(Slot slot, Rect rect) {
        if (slot.availableHeight() == 0) return;
        assertTrue(slot.x() + slot.width() < rect.left() || slot.x() > rect.right()
                || slot.y() + slot.availableHeight() < rect.top() || slot.y() > rect.bottom(), slot.toString());
    }

    @Test
    void noticesAndMusicNeverReplaceOrDuplicateActiveTask() {
        for (boolean music : new boolean[]{false, true}) {
            for (boolean notice : new boolean[]{false, true}) {
                assertEquals(Surface.TASK, IslandLayout.surface(true, notice, music, true));
                assertEquals(Surface.TASK, IslandLayout.surface(true, notice, music, false));
            }
        }
        assertEquals(Surface.HIDDEN, IslandLayout.surface(false, false, true, true));
        assertEquals(Surface.PILL, IslandLayout.surface(false, true, true, true));
        assertEquals(Surface.PILL, IslandLayout.surface(false, false, false, true));
    }

    @Test
    void statusLockNeverHidesWorkAndCompactReadingsRespectTheIndividualSwitches() {
        var previous = MuoniumIslandBridge.getLockedPage();
        try {
            MuoniumIslandBridge.setLockedPage(MuoniumIslandBridge.RotationPage.STATUS);
            assertEquals(MuoniumIslandBridge.RotationPage.RTS_QUEUE,
                    MuoniumIslandBridge.currentActivePage(0, false, true));
            assertEquals(MuoniumIslandBridge.RotationPage.STATUS,
                    MuoniumIslandBridge.currentActivePage(0, false, false));
        } finally {
            MuoniumIslandBridge.setLockedPage(previous);
        }
        assertEquals("60 FPS · 10:24", RtsDynamicIsland.Layout.statusLine(true, false, true, "60", "--", "10:24"));
        assertEquals("-- ms", RtsDynamicIsland.Layout.statusLine(false, true, false, "60", "--", "10:24"));
        assertEquals("", RtsDynamicIsland.Layout.statusLine(false, false, false, "60", "--", "10:24"));
    }
}
