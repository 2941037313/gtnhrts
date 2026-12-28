package com.gtnhrts.forge.compat.nei;

import com.gtnhrts.rts.ui.compat.nei.NeiEntry;
import com.gtnhrts.rts.ui.compat.nei.NeiFavorites;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.automation.item.ForgeFluidKeyReader;
import com.gtnhrts.rts.automation.item.ForgeItemKeyReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidContainerRegistry;

/**
 * Optional read-only view of NEI's live bookmark panel through its public widgets. It never calls
 * bookmark mutators and never reads or writes NEI's bookmark file. Absent/unloaded NEI and any
 * reflection mismatch return explicit UNAVAILABLE/UNREADABLE snapshots. This adapter is compiled
 * against NEI 2.8.171-GTNH but is not real-machine verified by P116.
 */
public final class NeiBookmarkReader implements NeiFavorites.ReadPort {
    private long revision;
    private ForgeItemKeyReader itemKeys;
    private ForgeFluidKeyReader fluidKeys;

    @Override
    public NeiFavorites.Snapshot read() {
        try {
            Class<?> layout = Class.forName("codechicken.nei.LayoutManager", false,
                    getClass().getClassLoader());
            Field panelField = layout.getField("bookmarkPanel");
            Object panel = panelField.get(null);
            if (panel == null) {
                return NeiFavorites.Snapshot.unavailable("bookmark-panel-not-loaded");
            }
            Object grid = panel.getClass().getMethod("getGrid").invoke(panel);
            if (grid == null) {
                return NeiFavorites.Snapshot.unavailable("bookmark-grid-not-ready");
            }
            Object sortedObject = grid.getClass().getMethod("getSortedItems").invoke(grid);
            if (!(sortedObject instanceof List<?> sorted)) {
                return NeiFavorites.Snapshot.unreadable("bookmark-sorted-items-missing");
            }
            Method at = grid.getClass().getMethod("getBookmarkItem", int.class);
            List<NeiEntry> entries = new ArrayList<>();
            int ordinal = 0;
            for (Object raw : sorted) {
                if (!(raw instanceof Number number)) {
                    continue;
                }
                Object bookmark;
                try {
                    bookmark = at.invoke(grid, number.intValue());
                } catch (ReflectiveOperationException | RuntimeException failure) {
                    ordinal++;
                    continue;
                }
                NeiEntry entry = toEntry(bookmark, ordinal++);
                if (entry != null) {
                    entries.add(entry);
                }
            }
            return new NeiFavorites.Snapshot(NeiFavorites.SourceStatus.READY,
                    "nei-bookmarks:" + (++revision), entries, "");
        } catch (Throwable failure) {
            return NeiFavorites.Snapshot.unreadable("nei-bookmarks-unreadable:"
                    + failure.getClass().getSimpleName());
        }
    }

    private NeiEntry toEntry(Object bookmark, int ordinal) {
        if (bookmark == null) {
            return null;
        }
        Object stackObject;
        try {
            Field stackField = bookmark.getClass().getField("itemStack");
            stackObject = stackField.get(bookmark);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return null;
        }
        if (!(stackObject instanceof ItemStack stack) || stack.getItem() == null) {
            return null;
        }
        String display = displayName(stack, ordinal);
        if (fluidKeys == null) {
            fluidKeys = new ForgeFluidKeyReader();
        }
        try {
            FluidStack fluid = FluidContainerRegistry.getFluidForFilledItem(stack);
            if (fluid != null && fluid.getFluid() != null) {
                Optional<FluidKey> key = fluidKeys.keyOf(fluid);
                if (key.isPresent()) {
                    return new NeiEntry(NeiEntry.Kind.FLUID, key.get().canonical(), display, "",
                            Math.max(0, fluid.amount));
                }
                return null;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Fall through to the P030 item identity; the fluid container lookup is optional.
        }
        if (itemKeys == null) {
            itemKeys = new ForgeItemKeyReader();
        }
        try {
            Optional<ItemKey> key = itemKeys.keyOf(stack);
            if (key.isPresent()) {
                return new NeiEntry(NeiEntry.Kind.ITEM, key.get().canonical(), display, "",
                        Math.max(0L, stack.stackSize));
            }
            return null;
        } catch (RuntimeException | LinkageError failure) {
            return null;
        }
    }

    private static String displayName(ItemStack stack, int ordinal) {
        try {
            String name = stack.getDisplayName();
            return name == null || name.isBlank() ? "NEI bookmark " + ordinal : name;
        } catch (RuntimeException | LinkageError failure) {
            return "NEI bookmark " + ordinal;
        }
    }
}
