package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.production.recipe.FluidCarrierChoice;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.IFluidContainerItem;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** Collect once on entering the page. Never enumerate the pack from the render or production tick. */
final class FluidCarrierCatalog {
    record Model(String key, ItemStack icon, String name, int capacity) {}

    private final Map<String, Model> models = new LinkedHashMap<>();

    Map<String, Model> read() {
        for (var recipe : FluidContainerRegistry.getRegisteredFluidContainerData()) {
            if (recipe != null && recipe.emptyContainer != null && recipe.filledContainer != null
                    && recipe.fluid != null && recipe.fluid.amount > 0)
                add(recipe.emptyContainer, recipe.fluid.amount);
        }
        // NEI includes GT subtypes and items whose creative tab hides their basic variants.
        var items = codechicken.nei.ItemList.items;
        if (items != null) {
            for (var stack : items) {
                if (stack != null && stack.getItem() instanceof IFluidContainerItem) add(stack, 0);
            }
        }
        // Also include registered variants hidden from NEI and packs still building the NEI index.
        for (Object value : Item.itemRegistry) {
            if (!(value instanceof Item item) || !(item instanceof IFluidContainerItem)) continue;
            try {
                var variants = new ArrayList<ItemStack>();
                if (item.getHasSubtypes()) item.getSubItems(item, item.getCreativeTab(), variants);
                if (variants.isEmpty()) add(new ItemStack(item), 0);
                for (var variant : variants) add(variant, 0);
            } catch (RuntimeException | LinkageError ignored) {
                // Some mod subtypes are only valid with data from an actual stack.
            }
        }
        var mc = Minecraft.getMinecraft();
        if (mc != null && mc.thePlayer != null) {
            for (var stack : mc.thePlayer.inventory.mainInventory) {
                if (stack != null && stack.getItem() instanceof IFluidContainerItem) add(stack, 0);
            }
            for (var stock : StationRegistry.get().getStorageContentsSnapshot().values()) {
                for (var entry : stock.entrySet()) {
                    var key = entry.getKey();
                    if (key.isFluid() || key.isSmelteryFluid()) continue;
                    if (key.registryId.contains("#fluid=")) ItemKeyAdapter.visitRefillableTanks(key, entry.getValue(),
                            (stack, count) -> add(stack, 0));
                    if (FluidCarrierChoice.flask(key.registryId)) add(ItemKeyAdapter.toStack(key), 0);
                }
            }
        }
        return includingSavedFlasks(RtsConfig.fluidCarrierOrder.models());
    }

    // Players must be able to restore a disabled setting even with no flask in hand.
    Map<String, Model> includingSavedFlasks(Iterable<String> saved) {
        for (String key : saved) {
            if (!FluidCarrierChoice.flask(key) || models.containsKey(key)) continue;
            int marker = key.lastIndexOf('~');
            if (marker < 1) continue;
            try {
                var empty = ItemKey.fromCanonicalKey(key.substring(0, marker));
                add(ItemKeyAdapter.flaskSample(empty, Integer.parseInt(key.substring(marker + 1))), 0);
            } catch (RuntimeException | LinkageError ignored) {
                // A removed model stays in the saved order until the mod returns.
            }
        }
        return models;
    }

    void add(ItemStack stack, int fixedCapacity) {
        if (stack == null || stack.getItem() == null) return;
        try {
            ItemStack copy = stack.copy();
            copy.stackSize = 1;
            int capacity = fixedCapacity > 0 ? fixedCapacity : ItemKeyAdapter.getContainerCapacity(copy);
            if (capacity <= 0 || ItemKeyAdapter.isDedicatedModCanisterRegistryId(
                    ItemKeyAdapter.getCachedRegistryId(copy.getItem()))) return;
            if (fixedCapacity <= 0) {
                if (!(copy.getItem() instanceof IFluidContainerItem container)) return;
                var contents = container.getFluid(copy);
                if (contents != null && contents.amount > 0) {
                    container.drain(copy, contents.amount, true);
                    if (!ItemKeyAdapter.isEmptyFluidContainer(copy)) return;
                }
            }
            String key = FluidCarrierChoice.model(copy);
            if (key.isEmpty() || models.containsKey(key)) return;
            if (ItemKeyAdapter.isDedicatedFluidComponentStack(copy) && !ItemKeyAdapter.isBulkFluidCarrier(copy)) return;
            if (fixedCapacity <= 0 && !ItemKeyAdapter.isEmptyFluidContainer(copy)) return;
            models.put(key, new Model(key, copy, copy.getDisplayName(), capacity));
        } catch (RuntimeException | LinkageError ignored) {
            // One malformed subtype must not hide the rest of the catalog.
        }
    }
}
