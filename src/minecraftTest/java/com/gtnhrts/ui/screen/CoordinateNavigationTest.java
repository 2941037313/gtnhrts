package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.api.ui.WorldNavUiApi;
import com.gtnhrts.features.mining.ExplorationPreferences;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;
import org.lwjgl.input.Keyboard;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CoordinateNavigationTest {
    @Test void thirdTabFocusesInputAndSendsEachNewDestinationOnceWithoutASeed() {
        var pages = new LiquidCommanderPages(() -> {});
        var ui = new LiquidWidgets();
        pages.registerInputs(ui);
        pages.oreTab = ExplorationPreferences.COORDINATES;
        var nav = mock(WorldNavUiApi.class);
        when(nav.walkTo(any(), eq(1))).thenReturn(UiActionResult.ok("OK"));
        var palette = RtsTheme.resolvedPalette();
        try (var api = mockStatic(RtsUiApi.class);
             var skin = mockStatic(CommanderSkin.class);
             var renderer = mockStatic(LiquidGlassRenderer.class);
             var icons = mockStatic(RtsIcons.class);
             var fonts = mockStatic(RtsTrueTypeFont.class)) {
            api.when(RtsUiApi::world).thenReturn(nav);
            skin.when(CommanderSkin::palette).thenReturn(palette);
            var font = mock(RtsTrueTypeFont.class);
            when(font.width(anyString())).thenReturn(42f);
            fonts.when(() -> RtsTrueTypeFont.bold(anyFloat())).thenReturn(font);
            fonts.when(() -> RtsTrueTypeFont.regular(anyFloat())).thenReturn(font);
            Runnable render = () -> {
                ui.beginFrame();
                pages.renderOreSim(null, ui, 0, 0, 540, 400, -1, -1, 0, message -> {});
            };
            render.run();
            var field = pages.inWalkCoords;
            assertTrue(field.visibleThisFrame);
            assertTrue(ui.handleMouseClicked(90, 51, 0));
            assertEquals("oil", pages.oreTab);
            assertTrue(ui.handleMouseClicked(160, 51, 0));
            assertEquals(ExplorationPreferences.COORDINATES, pages.oreTab);
            render.run();
            assertEquals(field.id, ui.getFocusedInputId());
            field.value = "-12, -32";
            assertTrue(ui.handleKeyTyped('\r', Keyboard.KEY_RETURN, false, false));
            verify(nav, never()).walkTo(any(), anyInt());
            assertEquals(field.id, ui.getFocusedInputId());
            field.value = "-12，64，-32";
            assertTrue(ui.handleKeyTyped('\r', Keyboard.KEY_RETURN, false, false));
            assertNull(ui.getFocusedInputId());
            field.value = "240 70 120";
            assertTrue(ui.handleMouseClicked(field.lastX + field.lastW + 24, field.lastY + 16, 0));
            verify(nav).walkTo(new BlockPos3(-12, 64, -32), 1);
            verify(nav).walkTo(new BlockPos3(240, 70, 120), 1);
            verify(nav, times(2)).walkTo(any(), anyInt());
            api.verify(RtsUiApi::oresim, never());
        }
    }
}
