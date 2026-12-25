package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.GtCraftTools.Role;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.recipe.GtCraftToolsTest.*;
import static org.junit.jupiter.api.Assertions.*;

class ToolMaterialPickerTest {
    @Test void ordinaryMaterialsShowStockAndSaveExactlyOnce() {
        var choices = ToolMaterialPicker.options(Role.HARD_HAMMER, List.of(IRON_TOOL, PLATE, BRONZE_TOOL, IRON_TOOL),
                Map.of(IRON, 3, BRONZE, 8));
        assertEquals(2, choices.size());
        assertEquals("Bronze", choices.get(0).material());
        assertTrue(choices.get(0).supplies().contains("8/6"));
        assertEquals(3, choices.get(1).missing());
        var calls = new ArrayList<String>();
        var picker = new ToolMaterialPicker(Role.HARD_HAMMER, true, calls::add, choices);
        assertFalse(picker.finish("Steel"));
        assertTrue(picker.finish("Bronze"));
        assertTrue(picker.finish(null));
        assertEquals(List.of("Bronze"), calls);
    }

    @Test void failedSaveKeepsPickerAndClosingTwiceOnlyPausesOnce() {
        var choices = ToolMaterialPicker.options(Role.HARD_HAMMER, List.of(IRON_TOOL), Map.of());
        var calls = new ArrayList<String>();
        var picker = new ToolMaterialPicker(Role.HARD_HAMMER, true, selected -> {
            calls.add(selected);
            return selected == null;
        }, choices);
        assertFalse(picker.finish("Iron"));
        assertTrue(picker.finish(null));
        assertTrue(picker.finish(null));
        assertEquals(2, calls.size());
        assertNull(calls.get(1));
    }

    @Test void escapeClosesThePromptAndLeavesChoiceUnset() {
        var calls = new ArrayList<String>();
        var overlays = new LiquidOverlays();
        var ui = new LiquidWidgets();
        var options = ToolMaterialPicker.options(Role.HARD_HAMMER, List.of(IRON_TOOL), Map.of(IRON, 6));
        overlays.openToolPicker(new ToolMaterialPicker(Role.HARD_HAMMER, true, calls::add, options));
        assertTrue(overlays.handleKeyTyped(ui, '\0', org.lwjgl.input.Keyboard.KEY_ESCAPE, false, false, null));
        assertFalse(overlays.isOpen());
        overlays.close();
        assertEquals(1, calls.size());
        assertNull(calls.get(0));
    }
}
