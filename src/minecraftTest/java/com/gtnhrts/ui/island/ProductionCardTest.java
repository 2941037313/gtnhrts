package com.gtnhrts.ui.island;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.ProductionHud;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.production.execution.ProductionWork;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.screen.LiquidWidgets;
import com.gtnhrts.ui.screen.SlotBadge;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.mockito.Mockito.*;

import static org.junit.jupiter.api.Assertions.*;

class ProductionCardTest {
    @Test void smallPanelKeepsClockAndBagWithoutCreatingControlsOrDetailPages() {
        int saved = RtsConfig.uiIslandStyle;
        try {
            var panel = new TaskIslandPanel();
            for (String lang : new String[]{"en_US", "zh_CN"}) {
                RtsI18n.setLanguageOverrideForTest(lang);
                for (int style : new int[]{RtsConfig.ISLAND_COMPACT, RtsConfig.ISLAND_STANDARD}) {
                    RtsConfig.uiIslandStyle = style;
                    var data = new ProductionHud("Very long name ".repeat(20), 1234567, 2000000000, true, 4780,
                            TaskReport.State.WORKING, "Machine ".repeat(8), null, "Processing", 144, true, 320, true, hud(1000, 12, 2).work());
                    var summary = MuoniumIslandBridge.RtsSummarySnapshot.production(data, new String[]{"", ""});
                    assertEquals(1234567.0 / 2000000000, summary.progress);
                    assertSame(TaskHudDetails.EMPTY, TaskHudDetails.capture(null, summary, null));
                    assertTrue(summary.stages.isEmpty());
                    var fit = summary.production.fit(192, s -> s.length() * 7);
                    assertTrue(fit.column() + fit.count().length() * 7 < 192);
                    assertFalse(fit.orderTime().isBlank());
                    assertFalse(fit.batchTime().isBlank());
                    var slot = new IslandLayout.Slot(0, 0, 210, 120);
                    double height = panel.prepare(summary, TaskHudDetails.EMPTY, slot, "spam", "warn", true, "T");
                    assertEquals(120, height);
                    assertFalse(panel.click(198, 14, 1));
                    assertFalse(panel.click(196, (int) height - 8, 0));
                    assertEquals(0, panel.pageIndex());
                    assertFalse(panel.contains(20, (int) height + 1));
                }
            }
        } finally {
            RtsConfig.uiIslandStyle = saved;
            RtsI18n.setLanguageOverrideForTest(null);
        }
    }
    private static ProductionHud hud(long now, int progress, int delta) {
        var part = new ProductionWork.Material(ItemKey.of("test:ingot", 0, "Titanium Ingot"), 62, false);
        var circuit = new ProductionWork.Material(ItemKey.of("gregtech:gt.integrated_circuit", 1), 1, false);
        var input = new ProductionWork.Contents(true, List.of(part), circuit);
        var output = new ProductionWork.Contents(false, List.of(new ProductionWork.Material(ItemKey.of("test:plate"), 1, false)));
        var work = new ProductionWork(1, 0, 1, 5, 10, 10, input, output, 1200, 12000, progress * 50,
                now, delta > 0, -1, -1);
        return new ProductionHud("Titanium", 5, 10, false, 120, TaskReport.State.WORKING,
                "Bender", null, "Processing", 1, false, 24 - progress, delta > 0, work);
    }

    @Test void timeHasNoLanguageSuffixOrRoundingAndNeverLoopsPastTheLastReading() {
        for (String language : List.of("en_US", "zh_CN")) {
            RtsI18n.setLanguageOverrideForTest(language);
            try {
                var card = ProductionCard.of(hud(1000, 12, 2));
                assertEquals("0.6s/1.2s", card.clock(1000));
                assertEquals("10x 12s", card.batchTime());
                assertEquals("0.85s/1.2s", card.clock(1250));
                assertEquals("10x 12s", card.batchTime());
                assertEquals("1.1s/1.2s", card.clock(1599));
                assertEquals("1.1s/1.2s", card.clock(1600));
                assertEquals("—/~1.2s", card.clock(2501));
                assertEquals("0.6s/1.2s", ProductionCard.of(hud(1000, 12, 0)).clock(1250));
                assertEquals("0.05s", ProductionCard.time(1));
                assertEquals("~6s", card.orderTime());
            } finally { RtsI18n.setLanguageOverrideForTest(null); }
        }
    }

    @Test void runningMachineAndManualPickupShowSeparateReceiptLabelsAndPowerEvenWhilePaused() {
        var palette = RtsTheme.resolvedPalette();
        var font = mock(RtsTrueTypeFont.class);
        when(font.width(anyString())).thenAnswer(c -> 5f * c.<String>getArgument(0).length());
        when(font.trimLabel(anyString(), anyFloat())).thenAnswer(c -> c.getArgument(0));
        when(font.trim(anyString(), anyFloat())).thenAnswer(c -> c.getArgument(0));
        var flow = new ProductionFlow();
        var work = hud(1000, 12, 2).work();
        var key = work.recipeOutputs().items().get(0).key();
        try (var fonts = mockStatic(RtsTrueTypeFont.class); var glass = mockStatic(LiquidGlassRenderer.class);
             var game = mockStatic(Minecraft.class); var adapter = mockStatic(ItemKeyAdapter.class)) {
            RtsI18n.setLanguageOverrideForTest("zh_CN");
            fonts.when(() -> RtsTrueTypeFont.bold(anyFloat())).thenReturn(font);
            fonts.when(() -> RtsTrueTypeFont.regular(anyFloat())).thenReturn(font);
            fonts.when(() -> RtsTrueTypeFont.mono(anyFloat(), anyBoolean())).thenReturn(font);
            var card = ProductionCard.of(new ProductionHud(key.displayName, 5, 10, false, 120,
                    TaskReport.State.PAUSED, "真空冷冻机", null, "已暂停 · 正在加工", 1, false, 12, true,
                    work, null, "4A MV"));
            assertEquals("", card.count(), "The same output count is already shown on the receipt line");
            card.draw(palette, 0, 0, 296, card.textHeight(false, 296), flow, 1000);
            verify(font).draw(eq("实收 5"), anyDouble(), anyDouble(), anyInt());
            verify(font).draw(eq("应收 10"), anyDouble(), anyDouble(), anyInt());
            verify(font).draw(eq("4A MV"), anyDouble(), anyDouble(), anyInt());
            var move = new ProductionHud.Move(ProductionHud.Phase.LOAD, "背包 → 投料", key, 3, 10);
            var loading = ProductionCard.of(new ProductionHud("钛锭", 0, 10, false, 150, TaskReport.State.PAUSED,
                    "工业高炉", null, "投料", 0, false, -1, false, null, move, "4A MV"));
            loading.draw(palette, 0, 0, 296, loading.textHeight(false, 296), flow, 1200);
            verify(font).draw(eq("背包 → 投料"), anyDouble(), anyDouble(), anyInt());
            verify(font).draw(eq("3/10"), anyDouble(), anyDouble(), anyInt());
        } finally {
            RtsI18n.setLanguageOverrideForTest(null);
        }
    }

    @Test void actionDotsMoveThenFreezeWhilePausedCountsStillPulse() {
        var palette = RtsTheme.resolvedPalette();
        var font = mock(RtsTrueTypeFont.class);
        when(font.width(anyString())).thenAnswer(c -> 5f * c.<String>getArgument(0).length());
        when(font.trimLabel(anyString(), anyFloat())).thenAnswer(c -> c.getArgument(0));
        var flow = new ProductionFlow();
        var colors = new java.util.ArrayList<Integer>();
        try (var fonts = mockStatic(RtsTrueTypeFont.class); var glass = mockStatic(LiquidGlassRenderer.class)) {
            fonts.when(() -> RtsTrueTypeFont.bold(anyFloat())).thenReturn(font);
            fonts.when(() -> RtsTrueTypeFont.regular(anyFloat())).thenReturn(font);
            glass.when(() -> LiquidGlassRenderer.drawRoundedRect(anyDouble(), anyDouble(), eq(3d), eq(3d),
                    eq(1.5), anyInt())).thenAnswer(call -> colors.add(call.getArgument(5, Integer.class)));
            for (int i = 0; i < 5; i++) {
                var state = i < 2 ? TaskReport.State.WORKING : TaskReport.State.PAUSED;
                var card = ProductionCard.of(new ProductionHud("Plates", 0, 10, false, 120, state,
                        "", null, i == 4 ? "Fetch dust 8/10" : "Fetch dust 3/10", 0, false, -1, false));
                card.draw(palette, 0, 0, 296, 54, flow, 1000 + i * 100);
            }
            assertEquals(15, colors.size());
            assertNotEquals(colors.subList(0, 3), colors.subList(3, 6));
            assertEquals(colors.subList(6, 9), colors.subList(9, 12));
            assertEquals(colors.subList(6, 9), colors.subList(12, 15));
            glass.verify(() -> LiquidGlassRenderer.drawRoundedRect(anyDouble(), anyDouble(), eq(276d),
                    anyDouble(), eq(3d), anyInt()), times(1));
            verify(font).draw(eq("Fetch dust 8/10"), anyDouble(), anyDouble(), anyInt());
        }
    }

    @Test void productionActuallyDrawsAllSlotsCursorAndSelectedHotbarInsideMovedBounds() {
        int saved = RtsConfig.uiIslandStyle;
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        bag.currentItem = 8;
        var item = new Item() {};
        for (int i = 0; i < 36; i++) bag.mainInventory[i] = new ItemStack(item, i + 1);
        var cursor = new ItemStack(item, 62);
        bag.setItemStack(cursor);
        var palette = RtsTheme.resolvedPalette();
        var font = mock(RtsTrueTypeFont.class);
        when(font.width(anyString())).thenAnswer(c -> (float) c.<String>getArgument(0).length() * 5);
        when(font.trim(anyString(), anyFloat())).thenAnswer(c -> c.getArgument(0));
        when(font.trimLabel(anyString(), anyFloat())).thenAnswer(c -> c.getArgument(0));
        try (var game = mockStatic(Minecraft.class); var skin = mockStatic(CommanderSkin.class);
             var fonts = mockStatic(RtsTrueTypeFont.class); var glass = mockStatic(LiquidGlassRenderer.class);
             var widgets = mockStatic(LiquidWidgets.class); var badges = mockStatic(SlotBadge.class);
             var adapter = mockStatic(ItemKeyAdapter.class)) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            var icon = new ItemStack(item, 1);
            adapter.when(() -> ItemKeyAdapter.toStack(any(ItemKey.class))).thenReturn(icon);
            skin.when(CommanderSkin::palette).thenReturn(palette);
            fonts.when(() -> RtsTrueTypeFont.bold(anyFloat())).thenReturn(font);
            fonts.when(() -> RtsTrueTypeFont.regular(anyFloat())).thenReturn(font);
            fonts.when(() -> RtsTrueTypeFont.mono(anyFloat(), anyBoolean())).thenReturn(font);
            for (int style : new int[]{0, RtsConfig.ISLAND_STANDARD, RtsConfig.ISLAND_COMPACT}) {
                RtsConfig.uiIslandStyle = style;
                var summary = MuoniumIslandBridge.RtsSummarySnapshot.production(hud(System.currentTimeMillis(), 12, 2),
                        new String[]{"", ""});
                var panel = new TaskIslandPanel();
                var slot = new IslandLayout.Slot(2, 4, 296, 275);
                double height = panel.prepare(summary, TaskHudDetails.EMPTY, slot, "spam", "info");
                assertEquals(summary.production.textHeight(style == RtsConfig.ISLAND_COMPACT, 296) + 116 + TaskInventory.KEYS, height);
                panel.moveTo(50, 30);
                assertTrue(panel.contains(60, (int) height + 29));
                assertFalse(panel.contains(60, (int) height + 30));
                panel.draw(summary);
                skin.verify(() -> CommanderSkin.backpackSlot(any(), anyDouble(), anyDouble(), anyDouble(), anyDouble(),
                        eq(false), eq(true), eq(false)), times(1));
                widgets.verify(() -> LiquidWidgets.drawItemStack(eq(mc), any(), any(), anyInt(), anyInt(), eq(22)), times(37));
                widgets.verify(() -> LiquidWidgets.drawItemStack(eq(mc), any(), same(icon), anyInt(), anyInt(), anyInt()), times(3));
                verify(font, atLeastOnce()).draw(eq(RtsI18n.zhEn("配方电路 1", "Recipe #1")), anyDouble(), anyDouble(), anyInt());
                verify(font, atLeastOnce()).draw(eq("Titanium Ingot"), anyDouble(), anyDouble(), anyInt());
                verify(font, atLeastOnce()).draw(eq("×62"), anyDouble(), anyDouble(), anyInt());
                verify(font, atLeastOnce()).draw(eq("10x 12s"), anyDouble(), anyDouble(), anyInt());
                verify(font, atLeastOnce()).drawCentered(contains("[Shift+" + com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel()
                        + "]"), anyDouble(), anyDouble(), anyInt());
                widgets.verify(() -> LiquidWidgets.drawItemStack(eq(mc), any(), same(cursor), anyInt(), anyInt(), eq(22)));
                widgets.verify(() -> LiquidWidgets.drawItemStack(eq(mc), any(), same(bag.mainInventory[8]),
                        eq(314), eq((int) height + 2 - TaskInventory.KEYS), eq(22)));
                badges.verify(() -> SlotBadge.draw(eq("62"), anyInt(), anyInt(), eq(26)));
                glass.clearInvocations();
                mc.thePlayer.ticksExisted++;
                bag.mainInventory[10].stackSize++;
                panel.draw(summary);
                glass.verify(() -> LiquidGlassRenderer.drawRoundedOutline(eq(130d), anyDouble(), eq(26d), eq(26d),
                        eq(3d), eq(1.5f), eq(palette.trmAccentText())), times(1));
                widgets.clearInvocations();
                badges.clearInvocations();
                skin.clearInvocations();
            }
        } finally { RtsConfig.uiIslandStyle = saved; }
    }
}
