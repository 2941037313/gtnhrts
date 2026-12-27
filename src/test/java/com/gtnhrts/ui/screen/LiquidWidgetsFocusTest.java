package com.gtnhrts.ui.screen;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LiquidWidgetsFocusTest {
    private final LiquidWidgets ui = new LiquidWidgets();
    private final LiquidWidgets.TextInput search = ui.registerInput("settings_search", "", "", 64);

    // 模拟输入框绘制时登记的可见性和候选框位置，省去字体、纹理及 OpenGL 上下文。
    private void show(LiquidWidgets.TextInput field) {
        field.visibleThisFrame = true;
        field.blockedByModal = false;
        if (field.id.equals(ui.getFocusedInputId())) ui.compositionAnchor(field, 20, 20, 150, 16);
    }

    private void finishFrame() {
        ui.renderPopups(640, 480, 0, 0);
    }

    @Test void modalSearchKeepsTheImeAcrossFramesUntilTextIsCommitted() {
        ui.beginFrame();
        ui.beginModalLayer();
        show(search);
        finishFrame();
        ui.setFocusedInputId(search.id);
        for (int frame = 0; frame < 20; frame++) {
            ui.beginFrame();
            ui.beginModalLayer();
            assertTrue(ui.hasImeFocus(), "Re-registering the same field must not end composition");
            show(search);
            finishFrame();
            assertEquals(search.id, ui.getFocusedInputId());
            assertTrue(ui.hasImeFocus());
        }
        assertTrue(ui.handleKeyTyped('合', 0, false, true));
        assertTrue(ui.handleKeyTyped('成', 0, false, true));
        assertEquals("合成", search.value);
        ui.releaseImeFocus();
        assertFalse(ui.hasImeFocus());
    }

    @Test void coveringAFieldReleasesItBeforeTheNextKeyAndReturningDoesNotStealFocus() {
        ui.beginFrame();
        show(search);
        ui.setFocusedInputId(search.id);
        assertTrue(ui.hasImeFocus());
        ui.beginModalLayer();
        finishFrame();
        assertFalse(ui.hasImeFocus());
        assertNull(ui.getFocusedInputId());
        assertFalse(ui.handleKeyTyped('甲', 0, false, true));
        assertEquals("", search.value);

        ui.beginFrame();
        show(search);
        finishFrame();
        assertFalse(ui.hasImeFocus());
        ui.setFocusedInputId(search.id);
        assertTrue(ui.hasImeFocus());
        assertTrue(ui.handleKeyTyped('乙', 0, false, true));
        assertEquals("乙", search.value);
        ui.beginFrame();
        finishFrame();
        assertNull(ui.getFocusedInputId());
        assertFalse(ui.hasImeFocus(), "A hidden input must release the IME in the same frame");
    }

    @Test void switchingToANumericDialogDoesNotReenableTheBackgroundIme() {
        var quantity = ui.registerInput("quantity", "1", "", 10);
        quantity.imeEnabled = false;
        ui.beginFrame();
        show(search);
        ui.setFocusedInputId(search.id);
        ui.beginModalLayer();
        ui.setFocusedInputId(quantity.id);
        show(quantity);
        finishFrame();
        assertEquals(quantity.id, ui.getFocusedInputId());
        assertFalse(ui.hasImeFocus());
        ui.beginFrame();
        show(search);
        finishFrame();
        assertNull(ui.getFocusedInputId());
        assertFalse(ui.hasImeFocus());
    }
}
