package com.rtsforeman.legacy.ui.screen;

import com.rtsforeman.legacy.ui.glass.LiquidGlassRenderer;
import com.rtsforeman.legacy.ui.planner.TreeProcess;
import com.rtsforeman.legacy.production.recipe.*;
import com.rtsforeman.legacy.ui.glass.RtsIcons;
import com.rtsforeman.legacy.ui.glass.RtsTrueTypeFont;
import com.rtsforeman.legacy.ui.theme.RtsTheme;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static com.rtsforeman.legacy.client.RtsI18n.zhEn;

/** 配方索引展示一次的用料，可制作列表展示本单已分配的实际材料与总产量。 */
record RecipeMenuRow(RecipeStep.Kind kind, String station, String details, List<Cell> inputs, Cell output, boolean chance) {
    record Cell(ItemKey key, String badge, String tooltip) {
        static Cell item(ItemKey key, int count, boolean tool, String name) {
            boolean fluid = key != null && TerminalCatalog.fluid(key);
            String amount = fluid && count % 1000 == 0 ? count / 1000 + "B" : TerminalCatalog.compact(count);
            String badge = tool ? "◇" : count == 1 && !fluid ? "" : amount;
            String tooltip = name + (tool ? zhEn(" · 不消耗", " · Reusable") : fluid ? " " + count + " mB" : " ×" + count);
            return new Cell(key, badge, tooltip);
        }
    }

    static RecipeMenuRow of(RecipeStep step, ProductionPlan.PlannedStage stage) {
        List<Cell> inputs = new ArrayList<>();
        int circuit = step.requiredCircuit;
        if (stage == null) {
            for (IngredientSpec in : step.inputs) {
                if (in == null) continue;
                if (in.isProgrammedCircuit) {
                    circuit = in.circuitNumber;
                    continue;
                }
                ItemKey iron = in.plainIronAlternative();
                ItemKey key = iron != null ? iron : in.alternatives.isEmpty() ? null : in.alternatives.get(0);
                String name = key == null ? in.label : key.displayName;
                if (iron != null) name += zhEn(" · 选用时锁定", " · Fixed when selected");
                else if (in.alternatives.size() > 1) name += zhEn(" 等可替代材料", " or equivalent");
                inputs.add(Cell.item(key, in.count, in.nonConsumed, name));
            }
        } else {
            stage.consumedInputs.forEach((key, count) -> inputs.add(Cell.item(key, count, false, key.displayName)));
            for (ItemKey key : stage.requiredTools) inputs.add(Cell.item(key, 1, true, key.displayName));
        }
        if (circuit >= 0) inputs.add(0, new Cell(null, "#" + circuit,
                zhEn("编程电路 #", "Circuit #") + circuit));

        String machine = stage != null && stage.station != null ? stage.station.displayName : TreeProcess.of(step).name();
        if (step.minTier > 0) machine += " T" + step.minTier;
        int count = stage == null ? step.primaryOutputCount : stage.expectedOutputCount;
        Cell output = Cell.item(step.primaryOutput, count, false, step.primaryOutput.displayName);
        boolean chance = step.outputChance < 10000;
        String details = machine + " · " + (stage != null && stage.batches > 1 ? stage.batches + " × " : "")
                + step.durationTicks + " tick" + (chance ? " · " + step.outputChance / 100.0 + "%" : "");
        if (QuestRecipeHints.current().score(step) > 0) details += zhEn(" · 任务材料吻合", " · Quest materials match");
        return new RecipeMenuRow(step.kind, machine, details, List.copyOf(inputs), output, chance);
    }

    private static final int PITCH = 34;
    private static int stationWidth(int width) { return Math.min(102, width / 3); }
    private static int columns(int width) { return Math.max(1, (width - stationWidth(width) - 70) / PITCH); }

    int height(int width) {
        int cols = columns(width);
        return 8 + PITCH * Math.max(1, (inputs.size() + cols - 1) / cols);
    }

    // 只有可见行才解析物品图标。多余材料换行，避免两条配方因末尾用料被截断而无法区分。
    String draw(int x, int y, int width, int mx, int my, Function<ItemKey, ItemStack> icons) {
        var pal = RtsTheme.resolvedPalette();
        var font = RtsTrueTypeFont.regular(11.5f);
        int center = y + height(width) / 2;
        int left = stationWidth(width);
        int accent = RecipeTreeCanvas.processTint(pal);
        LiquidGlassRenderer.drawHexagon(x + 3, center - 12, 29, 24, 14.5, accent);
        LiquidGlassRenderer.drawHexagon(x + 5, center - 10, 25, 20, 12.5, pal.trmSurface());
        RtsIcons.draw(RecipeTreeCanvas.processIcon(kind), x + 17.5, center, 12, accent);
        font.draw(font.trim(station, Math.max(1, left - 40)), x + 36, center - font.height() / 2, pal.ink);
        int cols = columns(width);
        String label = output.tooltip;
        for (int i = 0; i < inputs.size(); i++) {
            Cell input = inputs.get(i);
            int sx = x + left + i % cols * PITCH;
            int sy = y + 4 + i / cols * PITCH;
            if (drawCell(input, sx, sy, mx, my, icons)) label = input.tooltip;
        }
        int ox = x + width - 48;
        RtsIcons.draw(RtsIcons.Icon.CHEVRON_RIGHT, ox - 10, center, 12, pal.muted);
        drawCell(output, ox, center - PITCH / 2, mx, my, icons);
        if (chance) RtsTrueTypeFont.bold(10).draw("%", ox + 1, center - 16, pal.trmDanger());
        return label;
    }

    private static boolean drawCell(Cell cell, int x, int y, int mx, int my, Function<ItemKey, ItemStack> icons) {
        ItemStack icon = cell.key == null ? null : icons.apply(cell.key);
        int n = PITCH - 2;
        boolean hover = mx >= x && mx < x + n && my >= y && my < y + n;
        var pal = RtsTheme.resolvedPalette();
        if (cell.key == null) {
            CraftTerminal.slot(x, y, PITCH, mx, my, icon, cell.badge, false);
        } else {
            var kind = RecipeTreeCanvas.materialKind(cell.key);
            int edge = RecipeTreeCanvas.tint(kind, pal);
            RecipeTreeCanvas.shape(kind, x, y, n, n, hover ? pal.accent : RtsTheme.withAlpha(edge, .65f));
            RecipeTreeCanvas.shape(kind, x + 1, y + 1, n - 2, n - 2,
                    RtsTheme.blendColor(pal.trmSurface(), edge, hover ? .28f : .09f));
            CraftTerminal.slotContents(x, y, n, icon, cell.badge, false);
        }
        if (icon == null) {
            var font = RtsTrueTypeFont.bold(10);
            String fallback = cell.badge.startsWith("#") ? "IC" : font.trim(cell.tooltip, PITCH - 4);
            font.drawCentered(fallback, x + 16, y + 4, RtsTheme.resolvedPalette().ink);
        }
        return hover;
    }
}
