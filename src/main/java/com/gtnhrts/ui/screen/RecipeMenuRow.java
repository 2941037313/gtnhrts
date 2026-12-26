package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.planner.TreeProcess;
import com.gtnhrts.production.recipe.*;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 配方索引展示一次的用料，可制作列表展示本单已分配的实际材料与总产量。 */
record RecipeMenuRow(RecipeStep.Kind kind, String station, String details, List<Cell> inputs, Cell output,
                     boolean chance, Equipment equipment) {
    enum Equipment { HIDDEN, MATCHED, MISSING }

    static String handLabel(RecipeStep.Kind kind) {
        return kind == RecipeStep.Kind.CHISEL ? zhEn("随身雕刻", "By hand") : zhEn("随身合成", "By hand");
    }

    private String equipmentLabel() {
        if (equipment == Equipment.MISSING) return zhEn("缺设备", "No match");
        if (ProductionPlanner.canRunByHand(kind)) return handLabel(kind);
        return zhEn("设备匹配", "Matched");
    }
    record Cell(ItemKey key, String badge, String tooltip) {
        static Cell item(ItemKey key, int count, boolean tool, String name) {
            boolean fluid = key != null && TerminalCatalog.fluid(key);
            String amount = TerminalCatalog.badge(key, count);
            String badge = tool ? "◇" : count == 1 && !fluid ? "" : amount;
            String tooltip = name + (tool ? zhEn(" · 不消耗", " · Reusable") : fluid ? " " + count + " L" : " ×" + count);
            return new Cell(key, badge, tooltip);
        }
    }

    static RecipeMenuRow of(RecipeStep step, ProductionPlan.PlannedStage stage) {
        return of(step, stage, Equipment.HIDDEN);
    }

    static RecipeMenuRow of(RecipeStep step, ProductionPlan.PlannedStage stage, Equipment equipment) {
        List<Cell> inputs = new ArrayList<>();
        int circuit = step.requiredCircuit;
        if (stage == null) {
            for (IngredientSpec in : step.inputs) {
                if (in == null) continue;
                if (in.isProgrammedCircuit) {
                    circuit = in.circuitNumber;
                    continue;
                }
                ItemKey key = in.displayAlternative();
                String name = key == null ? in.label : key.displayName;
                if (in.plainIronAlternative() != null) name += zhEn(" · 选用时锁定", " · Fixed when selected");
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
        if (equipment == Equipment.MISSING) details += zhEn(" · 工作区无匹配设备", " · No matching station in range");
        return new RecipeMenuRow(step.kind, machine, details, List.copyOf(inputs), output, chance, equipment);
    }

    private static final int PITCH = 30;
    private static int stationWidth(int width) { return Math.min(102, width / 3); }
    private static int columns(int width) { return Math.max(1, (width - stationWidth(width) - 62) / PITCH); }

    int height(int width) {
        int cols = columns(width);
        return 8 + PITCH * Math.max(1, (inputs.size() + cols - 1) / cols);
    }

    // 只有可见行才解析物品图标。多余材料换行，避免两条配方因末尾用料被截断而无法区分。
    String draw(int x, int y, int width, int mx, int my, Function<ItemKey, ItemStack> icons) {
        var pal = CommanderSkin.palette();
        var font = RtsTrueTypeFont.regular(11.5f);
        int center = y + height(width) / 2;
        int left = stationWidth(width);
        int accent = switch (equipment) {
            case HIDDEN -> RecipeTreeCanvas.processTint(pal);
            case MATCHED -> pal.trmOk();
            case MISSING -> pal.trmWarn();
        };
        LiquidGlassRenderer.drawHexagon(x + 3, center - 12, 29, 24, 14.5, accent);
        LiquidGlassRenderer.drawHexagon(x + 5, center - 10, 25, 20, 12.5, pal.trmSurface());
        RtsIcons.draw(RecipeTreeCanvas.processIcon(kind), x + 17.5, center, 12, accent);
        boolean labeled = equipment != Equipment.HIDDEN;
        int space = Math.max(1, left - 40);
        font.draw(font.trim(station, space), x + 36, center - font.height() / 2 - (labeled ? 7 : 0), pal.ink);
        if (labeled) {
            var status = RtsTrueTypeFont.bold(10.5f);
            status.draw(status.trim(equipmentLabel(), space), x + 36, center + 7 - status.height() / 2, accent);
        }
        int cols = columns(width);
        String label = output.tooltip;
        for (int i = 0; i < inputs.size(); i++) {
            Cell input = inputs.get(i);
            int sx = x + left + i % cols * PITCH;
            int sy = y + 4 + i / cols * PITCH;
            if (drawCell(input, sx, sy, mx, my, icons)) label = input.tooltip;
        }
        int ox = x + width - 40;
        RtsIcons.draw(RtsIcons.Icon.CHEVRON_RIGHT, ox - 10, center, 12, pal.muted);
        drawCell(output, ox, center - PITCH / 2, mx, my, icons);
        if (chance) RtsTrueTypeFont.bold(10).draw("%", ox + 1, center - 16, pal.trmDanger());
        return label;
    }

    private static boolean drawCell(Cell cell, int x, int y, int mx, int my, Function<ItemKey, ItemStack> icons) {
        ItemStack icon = cell.key == null ? null : icons.apply(cell.key);
        int n = PITCH - 2;
        boolean hover = mx >= x && mx < x + n && my >= y && my < y + n;
        var pal = CommanderSkin.palette();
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
            font.drawCentered(fallback, x + n / 2d, y + 1, CommanderSkin.palette().ink);
        }
        return hover;
    }
}
