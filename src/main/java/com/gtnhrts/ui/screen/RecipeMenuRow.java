package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.ui.planner.TreeProcess;
import com.gtnhrts.production.recipe.*;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** One tile per recipe. The inspector shows its full bill, including tools, circuit and fluid amounts. */
record RecipeMenuRow(RecipeStep.Kind kind, String station, String details, List<Cell> inputs, Cell output,
                     boolean chance, Equipment equipment, RecipeStep recipe, WorldStation matched, RecipeStock.Bill bill) {
    enum Equipment { HIDDEN, MATCHED, MISSING }

    static String handLabel(RecipeStep.Kind kind) {
        return kind == RecipeStep.Kind.CHISEL ? zhEn("随身雕刻", "By hand") : zhEn("随身合成", "By hand");
    }

    private String equipmentLabel() {
        if (equipment == Equipment.MISSING) return zhEn("缺设备", "No match");
        if (ProductionPlanner.canRunByHand(kind)) return handLabel(kind);
        return zhEn("设备匹配", "Matched");
    }
    record Cell(ItemKey key, String badge, String tooltip, RecipeStock.Material material) {
        Cell(ItemKey key, String badge, String tooltip) { this(key, badge, tooltip, null); }

        static Cell circuit(int number) {
            String name = zhEn("编程电路 ", "Programmed circuit ") + number;
            return new Cell(ItemKey.of("gregtech:gt.integrated_circuit", number, name), "", name);
        }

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
        return of(step, stage, equipment, stage == null ? null : stage.station);
    }

    static RecipeMenuRow of(RecipeStep step, ProductionPlan.PlannedStage stage, Equipment equipment, WorldStation matched) {
        return build(step, stage, equipment, matched, null);
    }

    static RecipeMenuRow compare(RecipeStep step, Equipment equipment, WorldStation station, RecipeStock stock, int demand) {
        return build(step, null, equipment, station, stock.bill(step, demand));
    }

    private static RecipeMenuRow build(RecipeStep step, ProductionPlan.PlannedStage stage, Equipment equipment,
                                       WorldStation matched, RecipeStock.Bill bill) {
        List<Cell> inputs = new ArrayList<>();
        int circuit = step.requiredCircuit;
        if (stage == null) {
            for (IngredientSpec in : step.inputs) {
                if (in == null) continue;
                if (in.isProgrammedCircuit) {
                    circuit = in.circuitNumber;
                    continue;
                }
                var amount = bill == null ? null : bill.inputs().get(inputs.size());
                ItemKey key = amount == null ? in.displayAlternative() : amount.key();
                String name = key == null ? in.label : RecipeLabels.name(key);
                if (amount != null) {
                    String unit = key != null && key.isFluid() ? " L" : "";
                    if (in.alternatives.size() > 1) name += zhEn(" 等", " or equivalent");
                    if (in.nonConsumed) name += zhEn("（不消耗）", " (reusable)");
                    String tip = name + zhEn(" · 现有 ", " · Have ") + amount.available() + unit
                            + zhEn(" / 需要 ", " / Need ") + amount.needed() + unit;
                    inputs.add(new Cell(key, in.nonConsumed ? "◇" : "", tip, amount));
                    continue;
                }
                if (in.plainIronAlternative() != null) name += zhEn(" · 选用时锁定", " · Fixed when selected");
                else if (in.alternatives.size() > 1) name += zhEn(" 等可替代材料", " or equivalent");
                inputs.add(Cell.item(key, in.count, in.nonConsumed, name));
            }
        } else {
            stage.consumedInputs.forEach((key, count) -> inputs.add(Cell.item(key, count, false, RecipeLabels.name(key))));
            for (ItemKey key : stage.requiredTools) inputs.add(Cell.item(key, 1, true, RecipeLabels.name(key)));
        }
        if (circuit >= 0) inputs.add(0, Cell.circuit(circuit));

        String machine = matched != null && matched.displayName != null && !matched.displayName.isBlank()
                ? matched.displayName : TreeProcess.of(step).name();
        if (matched == null && step.minTier > 0) machine += " T" + step.minTier;
        int count = stage == null ? step.primaryOutputCount : stage.expectedOutputCount;
        if (bill != null) count = RecipeStock.multiply(count, bill.batches());
        Cell output = Cell.item(step.primaryOutput, count, false, RecipeLabels.name(step.primaryOutput));
        boolean chance = step.outputChance < 10000;
        int runs = bill != null ? bill.batches() : stage == null ? 1 : stage.batches;
        long ticks = ProductionTimeline.duration(step, matched, runs, 1);
        String details = machine + " · " + OrderTiming.duration(ticks)
                + (chance ? " · " + step.outputChance / 100.0 + "%" : "");
        if (QuestRecipeHints.current().score(step) > 0) details += zhEn(" · 任务材料吻合", " · Quest materials match");
        if (equipment == Equipment.MISSING) details += zhEn(" · 工作区无匹配设备", " · No matching station in range");
        return new RecipeMenuRow(step.kind, machine, details, List.copyOf(inputs), output, chance, equipment, step, matched, bill);
    }

    static final int QUANTITY_HEIGHT = 14;

    private static int pitch() { return UiDensity.current().slot; }
    private int rowHeight() { return pitch() + (bill == null ? 0 : QUANTITY_HEIGHT); }

    static int columns(int width) {
        return Math.max(1, (width - pitch() - 28) / pitch());
    }

    int height(int width) {
        int cols = columns(width);
        return 26 + rowHeight() * Math.max(1, (inputs.size() + cols - 1) / cols);
    }

    String stationLabel() {
        String label = equipment == Equipment.HIDDEN ? station : station + " · " + equipmentLabel();
        if (bill != null && !bill.inputs().isEmpty()) label += bill.supply() == RecipeStock.Supply.ENOUGH
                ? zhEn(" · 材料齐全", " · Materials ready") : zhEn(" · 缺材料", " · Missing materials");
        return label;
    }

    String explanation() {
        return details;
    }

    String inputSummary() {
        var list = new java.util.StringJoiner("  +  ");
        for (Cell cell : inputs) list.add(cell.tooltip);
        return list + "  →  " + output.tooltip;
    }

    /** The recipe remains readable when many variants use the very same machine. */
    void drawMachine(int x, int y, int side, ItemStack machine, boolean hover, boolean selected,
                     Function<ItemKey, ItemStack> icons) {
        var p = CommanderSkin.palette();
        boolean missing = equipment == Equipment.MISSING;
        int edge = missing ? p.trmWarn() : p.accent;
        CommanderSkin.deviceTile(p, x, y, side, side, hover, selected, missing, 0);
        int art = side - 10;
        if (machine != null) CraftTerminal.drawStack(machine, x + 4, y + 4, art);
        else RtsIcons.draw(RecipeTreeCanvas.processIcon(kind), x + side / 2d, y + side / 2d,
                Math.max(14, art - 3), missing ? p.muted : p.ink);
        if (!inputs.isEmpty()) {
            var preview = bill == null ? null : bill.preview();
            var first = inputs.get(0);
            if (preview != null) {
                for (var cell : inputs) if (cell.material == preview) { first = cell; break; }
                drawQuantity(preview, x, y + side, side);
            }
            int badge = Math.max(14, side * 2 / 5);
            if (first.key == null) SlotBadge.draw(first.badge, x, y, side - 1, 0xFFFFFFFF);
            else {
                var item = icons.apply(first.key);
                if (item != null) {
                    int bx = x + side - badge - 1, by = y + side - badge - 1;
                    CommanderWidgets.inventorySlot(p, bx, by, badge, badge, false, false);
                    CraftTerminal.drawStack(item, bx + 1, by + 1, badge - 2);
                }
            }
        }
        if (selected || missing) {
            int size = Math.min(15, side / 3);
            CommanderSkin.tile(p, x, y, size, size, false, selected);
            RtsIcons.draw(selected ? RtsIcons.Icon.CHECK : RtsIcons.Icon.WARNING,
                    x + size / 2d, y + size / 2d, size - 2, selected ? p.accent : edge);
        }
    }

    private static void drawQuantity(RecipeStock.Material item, int x, int y, int width) {
        var p = CommanderSkin.palette();
        int color = item.enough() ? p.trmOk() : item.available() > 0 ? p.trmWarn() : p.trmDanger();
        var font = RtsTrueTypeFont.quantity(10);
        String label = item.quantity();
        float size = font.width(label);
        if (size <= width) {
            font.drawCentered(label, x + width / 2d, y + (QUANTITY_HEIGHT - font.height()) / 2, color);
        } else {
            float scale = width / size;
            var small = new RtsTrueTypeFont.Label(label, x, y + (QUANTITY_HEIGHT - font.height() * scale) / 2, scale, color);
            font.drawLabels(new RtsTrueTypeFont.Label[]{small}, 0);
        }
    }

    /** Always keep the output in view. Long bills can be paged from the detail strip. */
    String draw(int x, int y, int width, int rows, int page, int mx, int my, Function<ItemKey, ItemStack> icons) {
        int pitch = pitch(), cols = columns(width);
        int count = rows * cols, first = page * count;
        String hovered = null;
        for (int i = first; i < Math.min(inputs.size(), first + count); i++) {
            Cell cell = inputs.get(i);
            int sx = x + (i - first) % cols * pitch, sy = y + (i - first) / cols * rowHeight();
            if (drawCell(cell, sx, sy, mx, my, icons)) hovered = cell.tooltip;
            if (cell.material != null) {
                drawQuantity(cell.material, sx, sy + pitch, pitch - 2);
                if (mx >= sx && mx < sx + pitch && my >= sy + pitch && my < sy + rowHeight()) hovered = cell.tooltip;
            }
        }
        int ox = x + width - pitch;
        int center = y + ((rows - 1) * rowHeight() + pitch) / 2;
        var pal = CommanderSkin.palette();
        RtsIcons.draw(RtsIcons.Icon.CHEVRON_RIGHT, ox - 14, center, 14, pal.muted);
        if (drawCell(output, ox, center - pitch / 2, mx, my, icons)) hovered = output.tooltip;
        if (chance) RtsTrueTypeFont.bold(10).draw("%", ox + 1, center - pitch / 2, pal.trmDanger());
        return hovered;
    }

    private static boolean drawCell(Cell cell, int x, int y, int mx, int my, Function<ItemKey, ItemStack> icons) {
        var icon = cell.key == null ? null : icons.apply(cell.key);
        int pitch = pitch();
        boolean hover = CraftTerminal.slot(x, y, pitch, mx, my, icon, cell.badge, false);
        if (icon == null) {
            var font = RtsTrueTypeFont.bold(10);
            String fallback = cell.badge.startsWith("#") ? "IC" : font.trim(cell.tooltip, pitch - 4);
            font.drawCentered(fallback, x + (pitch - 2) / 2d, y + 1, CommanderSkin.palette().ink);
        }
        return hover;
    }
}
