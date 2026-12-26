package com.gtnhrts.building.topdown.client.input.overlay;

import org.junit.jupiter.api.Test;

import static com.gtnhrts.building.topdown.client.input.overlay.ContainerTools.*;
import static com.gtnhrts.building.topdown.client.input.overlay.OverlayLayoutHelper.*;
import static org.junit.jupiter.api.Assertions.*;

final class ContainerToolsTest {
    @Test void toolsAndExpandedOverlayUseFreeSpaceOnly() {
        for (int w : new int[]{320, 427, 480, 640, 960, 1920}) {
            int h = Math.max(240, w * 9 / 16);
            for (int cx : new int[]{0, (w - 176) / 2, w - 180}) {
                var inventory = new Bounds(cx, 32, cx + 176, 198);
                var buttons = fit(w,h,inventory,true,true);
                var home = buttons.home();
                var store = buttons.storage();
                for (var button : java.util.List.of(home, store)) {
                    assertEquals(20, button.width());
                    assertEquals(20, button.height());
                    assertFalse(inventory.overlaps(button.left(), button.top(), 20, 20));
                    assertTrue(button.right() < w && button.bottom() < h);
                    assertTrue(button.contains(button.left(), button.top()));
                    assertFalse(button.contains(button.right(), button.bottom() - 1));
                }
                assertFalse(store.overlaps(home.left(),home.top(),20,20));
                var space = buttons.panel();
                assertNotNull(space);
                assertFalse(inventory.overlaps(space.left(), space.top(), space.width(), space.height()));
                for (double scale : new double[]{1, .75, .5}) {
                    var compact = fitProfile(new OverlayProfile(3, scale, 3, false),space);
                    assertTrue(currentOverlayWidth(compact) * compact.renderScale() <= space.width());
                    assertTrue(overlayHeight(compact) * compact.renderScale() <= space.height());
                    assertEquals(15, overlayStoragePageCapacity(compact));
                }
            }
        }
    }

    @Test void noInvisibleTargetsWhenToolsAreOffOrSlotsOccupyTheScreen() {
        var slots = new Bounds(30, 40, 260, 208);
        assertNull(fit(320,240,slots,false,false).home());
        assertNull(fit(320,240,slots,true,false).storage());
        assertNull(fit(320,240,slots,false,true).home());
        assertNull(fit(320,240,new Bounds(0,0,320,240),true,true).storage());
        var top = fit(320,240,new Bounds(10,40,310,200),true,true);
        assertTrue(top.home().bottom() < 40 && top.storage().bottom() < 40);
    }
}
