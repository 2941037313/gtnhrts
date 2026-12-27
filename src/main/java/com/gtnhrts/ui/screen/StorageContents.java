package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.widgets.FluidDisplayWidget;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.world.StationRegistry.StorageDetails;
import net.minecraftforge.fluids.FluidStack;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.gtnhrts.ui.screen.CommanderWidgets.inventorySlot;
import static com.gtnhrts.ui.screen.CommanderWidgets.strong;

/** Read-only presentation of the selected storage's last observation. */
final class StorageContents {
    enum Status {
        UNCHECKED, EMPTY, RECORDED, HISTORICAL, PARTIAL, RESTRICTED;

        static Status of(StorageDetails details) {
            if (details.restricted()) return RESTRICTED;
            if (details.partial()) return PARTIAL;
            if (details.confirmedEmpty()) return EMPTY;
            if (details.contents().isEmpty()) return UNCHECKED;
            return details.historical() ? HISTORICAL : RECORDED;
        }
    }

    record FluidPreview(ItemKey key, String name, int amount, boolean lowerBound, boolean historical) {
        String description() {
            String prefix = historical ? com.gtnhrts.client.RtsI18n.zhEn("上次库存 · ", "Last stock · ") : "";
            return prefix + name + " · " + litres(amount, lowerBound);
        }
    }

    static FluidPreview preview(StorageDetails details) {
        if (details.contents().size() != 1) return null;
        var entry = details.contents().entrySet().iterator().next();
        if (!singleFluid(List.of(entry), Status.of(details))) return null;
        return new FluidPreview(entry.getKey(), RecipeLabels.name(entry.getKey()), entry.getValue(),
                details.lowerBound(), details.historical());
    }

    private StorageContents() {}

    static boolean singleFluid(List<Map.Entry<ItemKey, Integer>> stock, Status status) {
        if (stock.size() != 1 || status != Status.RECORDED && status != Status.HISTORICAL) return false;
        var entry = stock.get(0);
        return entry.getValue() > 0 && TerminalCatalog.fluid(entry.getKey());
    }

    // GT displays one Forge mB as one litre. Keep the exact stored amount, even for large tanks.
    static String litres(int amount, boolean lowerBound) {
        return (lowerBound ? "≥ " : "") + String.format(Locale.ROOT, "%,d L", amount);
    }

    static void tank(CommanderWidgets k, CommanderBounds area, Map.Entry<ItemKey, Integer> entry, boolean lowerBound) {
        var row = area.top(68);
        int slot = Math.min(52, row.h() - 8);
        int y = (row.h() - slot) / 2;
        int x = slot + 16;
        var fluid = icon(entry.getKey());
        String name = RecipeLabels.name(entry.getKey());
        String amount = litres(entry.getValue(), lowerBound);
        int width = row.w() - x - 4;
        int nameSize = fit(name, width, 16);
        int amountSize = fit(amount, width, 18);
        k.paint(row, (w, h, over) -> {
            inventorySlot(k.colors, 4, y, slot, slot, over, false);
            if (fluid == null) RtsIcons.draw(RtsIcons.Icon.FLUID, 4 + slot / 2d, h / 2d, slot - 12, k.colors.accent);
            strong(name, x, h / 2 - 23, width, 22, nameSize, k.colors.ink);
            strong(amount, x, h / 2, width, 26, amountSize, k.colors.accent);
            if (over) k.tooltip(name + " · " + amount);
        });
        if (fluid != null) k.root.child(new FluidDisplayWidget().value(fluid).displayAmount(false)
                .contentPadding(2).size(slot - 6).invisible().pos(row.x() + 7, row.y() + y + 3));
    }

    private static int fit(String text, int width, int size) {
        while (size > 11 && RtsTrueTypeFont.bold(size).width(text) > width) size--;
        return size;
    }

    static FluidStack icon(ItemKey key) {
        try {
            var stack = ItemKeyAdapter.toFluidStack(key, 1000);
            if (stack == null) return null;
            var icon = stack.getFluid().getIcon(stack);
            return icon == null || "missingno".equals(icon.getIconName()) ? null : stack;
        } catch (RuntimeException | LinkageError ignored) {
            // A previously observed optional fluid may no longer have a registered texture.
            return null;
        }
    }
}
