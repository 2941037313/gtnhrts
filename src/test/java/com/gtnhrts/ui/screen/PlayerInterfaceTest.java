package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.ui.core.settings.SettingsId;
import com.gtnhrts.ui.core.settings.SettingsSectionId;
import com.gtnhrts.ui.core.settings.SettingsUiReducer;
import org.junit.jupiter.api.Test;
import org.lwjgl.input.Keyboard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.gtnhrts.ui.screen.OrderMaterials.Status.*;
import static org.junit.jupiter.api.Assertions.*;

final class PlayerInterfaceTest {
    @Test void escapeProtectsEditedOrdersAndCancelRestoresTheDraftForItemsAndFluids() {
        for (var key : List.of(ItemKey.of("minecraft:paper"), ItemKey.fluid("water"))) {
            var ui = new LiquidWidgets();
            var picker = new LiquidOverlays();
            picker.openQuantityPickerHeadless(ui, key, null);
            picker.handleKeyTyped(ui, '7', Keyboard.KEY_7, false, false, null);
            picker.handleKeyTyped(ui, '3', Keyboard.KEY_3, false, false, null);
            assertEquals("73", picker.getQuantityInputValue());
            picker.handleKeyTyped(ui, '\0', Keyboard.KEY_ESCAPE, false, false, null);
            assertTrue(picker.isOpen());
            assertFalse(picker.isQuantityPickerOpen());
            picker.scroll(1, false, false);
            picker.handleKeyTyped(ui, '\r', Keyboard.KEY_RETURN, false, false, null);
            assertTrue(picker.isOpen());
            assertFalse(picker.isQuantityPickerOpen());
            picker.handleKeyTyped(ui, '\0', Keyboard.KEY_ESCAPE, false, false, null);
            assertTrue(picker.isQuantityPickerOpen());
            assertEquals("73", picker.getQuantityInputValue());
            assertEquals(OrderSheet.INPUT, ui.getFocusedInputId());
            picker.close(ui);
            picker.openQuantityPickerHeadless(ui, key, null);
            picker.handleKeyTyped(ui, '\0', Keyboard.KEY_ESCAPE, false, false, null);
            assertFalse(picker.isOpen());
        }
    }

    @Test void descriptionsAndSearchLabelsAreLocalizedInBothSupportedLanguages() throws IOException {
        assertEquals(12, SettingsSectionId.values().length);
        for (String locale : List.of("zh_CN", "en_US")) {
            var lines = Files.readAllLines(Path.of("src/main/resources/assets/gtnhrts/lang", locale + ".lang"));
            Map<String, String> labels = lines.stream().filter(l -> l.startsWith("gtnhrts.settings.") && l.contains("="))
                    .collect(Collectors.toMap(l -> l.substring(0,l.indexOf('=')),l -> l.substring(l.indexOf('=')+1)));
            for (var section : SettingsSectionId.values()) assertLabel(labels,locale,section.titleKey);
            for (var id : SettingsId.values()) {
                if (!id.labelKey.startsWith("gtnhrts.settings.")) continue;
                assertLabel(labels,locale,id.labelKey);
                if (!id.hintKey.isBlank()) assertLabel(labels,locale,id.hintKey);
            }
        }
    }

    private static void assertLabel(Map<String,String> labels,String locale,String key) {
        assertFalse(labels.getOrDefault(key,"").isBlank(), locale + " " + key);
    }

    @Test void mixedPlaceAndBreakChoicesArePreservedUntilAReplacementIsChosen() {
        for (int place = 0; place < 4; place++) for (int remove = 0; remove < 4; remove++) {
            boolean ghost = SettingsUiReducer.ghost(place), wire = SettingsUiReducer.wire(place);
            assertEquals(place, SettingsUiReducer.effect(ghost,wire));
            assertEquals(place == remove ? place : -1, SettingsUiReducer.effect(ghost,wire,
                    SettingsUiReducer.ghost(remove), SettingsUiReducer.wire(remove)));
        }
    }

    @Test void serverSettingsCanBeEditedOfflineAndInTheIntegratedWorldOnly() {
        assertFalse(SettingsServices.serverReadOnly(false,false));
        assertFalse(SettingsServices.serverReadOnly(true,true));
        assertTrue(SettingsServices.serverReadOnly(true,false));
        assertEquals(new CommanderBounds(0,0,514,320), CommanderSettings.bounds(514,320));
        assertEquals(new CommanderBounds(280,120,720,480), CommanderSettings.bounds(1280,720));
    }

    @Test void savedDensityOverridesTheNeiSizeExceptOnTheStandardPreset() {
        for (int w : new int[]{344,480,720,1280,1600}) {
            assertEquals(20,UiDensity.slotPitch(1280,w,true,UiDensity.COMPACT));
            assertEquals(24,UiDensity.slotPitch(1280,w,true,UiDensity.COMFORTABLE));
            assertEquals(22,UiDensity.slotPitch(1280,w,false,UiDensity.STANDARD));
        }
        assertEquals(24,UiDensity.slotPitch(1280,640,true,UiDensity.STANDARD));
        assertEquals(22,UiDensity.slotPitch(1280,1048,true,UiDensity.STANDARD));
        assertEquals(20,UiDensity.slotPitch(1280,1280,true,UiDensity.STANDARD));
    }

    @Test void builderTitleAndCoordinatesClearSidebarsAndTheAimPoint() {
        for (int width : new int[]{460, 568, 642, 810, 1120, 1280}) {
            for (int height : new int[]{480, 540, 640, 720, 950}) {
                int left = 128;
                var hud = BuilderHudLayout.fit(left, left + width, height, 46, 122);
                assertTrue(hud.actions()+36 <= height / 2 - 60 || hud.actions() >= height / 2 + 60);
                assertTrue(hud.titleWidth(320)/2 + 160 <= width/2);
                assertTrue(hud.hintRight() <= hud.right() - 10);
                assertTrue(hud.hintRight() - hud.hintLeft() >= 255);
                if (!hud.inlineCoordinates()) {
                    int total = hud.compact() ? 431 : 543;
                    assertTrue(total + hud.coordinates() + 24 <= width);
                }
            }
        }
    }

    @Test void chatLineWrappingPreservesOffsetsOfChineseSpacesAndSurrogatePairs() {
        ChatComposer.Measure one = (s,a,b) -> s.codePointCount(a,b);
        String s = "铜🔧 abcde\r\nfirst\n";
        var rows = ChatComposer.wrap(s,4,one);
        var fragments = rows.stream().map(r -> s.substring(r.from(), r.to())).toList();
        assertEquals(List.of("铜🔧 ","abcd","e","firs","t",""),fragments);
        assertEquals(1,ChatComposer.active(rows,4));
        assertEquals(2,ChatComposer.active(rows,s.indexOf('\r')));
        assertEquals(3,ChatComposer.active(rows,s.indexOf('f')));
        assertEquals(5,ChatComposer.active(rows,s.length()));
        assertEquals(List.of(new ChatComposer.Row(0,2),new ChatComposer.Row(2,3)), ChatComposer.wrap("🔧好",0,one));
        assertEquals(List.of(new ChatComposer.Row(0,0)),ChatComposer.wrap("",0,one));
    }

    @Test void hoveringNeedsAnUninterruptedDwellAndResetsBetweenScreens() {
        WheelHint hint = new WheelHint();
        assertFalse(hint.visible(true,0));
        assertFalse(hint.visible(true,299_000_000));
        assertTrue(hint.visible(true,300_000_000));
        assertFalse(hint.visible(false,301_000_000));
        assertFalse(hint.visible(true,302_000_000));
        assertFalse(hint.visible(true,900_000_000));
    }

    @Test void failuresSurviveOrdinaryFeedbackAndToastsHaveAFixedLifetime() {
        var notices = new PanelNotices();
        notices.add("failed",true,0);
        notices.add("failed",false,100);
        assertEquals(1,notices.visible(150).size());
        assertTrue(notices.visible(150).get(0).failure());
        for (int i = 1; i <= 8; i++) notices.add("normal " + i,false,200);
        assertEquals(2,notices.visible(3199).size());
        assertEquals(1,notices.visible(3200).size());
        assertEquals("failed",notices.visible(900_000).get(0).text());
        notices.add(" failed ",true,900_000);
        assertEquals(1,notices.visible(900_001).size());
    }

    @Test void feedbackNeverInterceptsTheFooterOrOverlapsAnotherNotice() {
        var window = new CommanderBounds(155, 44, 590, 510);
        var footer = window.bottom(60);
        var first = PanelNotices.bounds(window, 291, 0);
        var second = PanelNotices.bounds(window, 124, 1);
        assertFalse(first.contains(544, 523), "Resume on the small blood altar page");
        assertTrue(first.bottom() <= footer.y());
        assertTrue(second.bottom() < first.y());
        assertEquals(window.cx(), first.cx());
        assertEquals(window.cx(), second.cx());
    }

    @Test void orderReviewDifferentiatesUnavailableAndMissingIngredients() {
        var target = ItemKey.of("test:target");
        assertEquals(CHECKING,OrderMaterials.status(null,false));
        assertEquals(UNAVAILABLE,OrderMaterials.status(null,true));
        assertEquals(READY,OrderMaterials.status(ProductionPlan.ok(target,1,List.of(),Map.of(),Map.of(),null),false));
        assertEquals(SHORT,OrderMaterials.status(ProductionPlan.fail(target,2,Map.of(),
                List.of(new ProductionPlan.MissingRequirement(target,1,"")),null,""),false));
        assertEquals(UNAVAILABLE,OrderMaterials.status(ProductionPlan.fail(target,2,Map.of(),List.of(),null,""),false));
    }
}
