package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.EnderIoMachine;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemAxe;
import net.minecraft.item.ItemShears;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.FurnaceRecipes;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Ender IO has dedicated tool slots and some recipes bind individual ingredients to positions. */
final class EnderIoFeed {
    private EnderIoFeed() {}

    static String check(ProductionPlan.PlannedStage stage, Object tile, Slot[] window, List<Slot> player) {
        var layout = stage.recipe.enderIo();
        if (layout == null || layout.machine() != EnderIoMachine.forTile(tile) || window == null)
            return zhEn("无法核对 Ender IO 机器或窗口", "Cannot verify the Ender IO machine or window");
        if (layout.machine() == EnderIoMachine.SLICE) {
            var axe = window[6].getStack();
            var shears = window[7].getStack();
            if (axe == null || !(axe.getItem() instanceof ItemAxe)
                    || shears == null || !(shears.getItem() instanceof ItemShears))
                return zhEn("请先给切片拼接机装上斧和剪刀", "Install an axe and shears in the Slice'N'Splice first");
        }
        if (layout.machine() == EnderIoMachine.ALLOY) {
            var mode = layout.machine().mode(tile);
            if ("ALLOY".equals(mode)) return null;
            // In ALL mode the first ingredient may immediately start a vanilla furnace task.
            // Use the pack's actual vanilla exclusions. Never change the user's machine settings.
            if (!"ALL".equals(mode) || player.stream().map(Slot::getStack).anyMatch(stack ->
                    stack != null && stage.consumedInputs.keySet().stream().anyMatch(k -> ItemKeyAdapter.stackMatches(stack, k))
                            && canSmeltAlone(stack))) {
                return zhEn("请将合金炉切到仅合金模式，防止原料被单独烧炼",
                        "Set the Alloy Smelter to alloys only to avoid smelting individual inputs");
            }
        }
        return null;
    }

    private static boolean canSmeltAlone(ItemStack stack) {
        if (FurnaceRecipes.smelting().getSmeltingResult(stack) == null) return false;
        try {
            var manager = Class.forName(EnderIoMachine.ALLOY.managerClass);
            var instance = manager.getMethod("getInstance").invoke(null);
            var vanilla = manager.getMethod("getVanillaRecipe").invoke(instance);
            var type = Class.forName("crazypants.enderio.machine.MachineRecipeInput");
            var one = type.getConstructor(int.class, ItemStack.class).newInstance(0, stack);
            return Boolean.TRUE.equals(vanilla.getClass().getMethod("isValidInput", type).invoke(vanilla, one));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return true;
        }
    }

    record Material(ItemKey key, int count, int limit) {}
    record Load(int slot, ItemKey key, int amount) {}

    /** Ender IO matches one distinct physical stack per ingredient, including repeated
     * glass dust or silicon. Reserve a *complete* batch before putting down its first item. */
    static Load next(RecipeStep recipe, ContainerSlotAdapter slots, Map<ItemKey, Integer> remaining) {
        var layout = recipe.enderIo();
        if (layout == null || layout.slots().size() != recipe.inputs.size()
                || slots.machineInputSlots.size() != layout.machine().inputs) return null;
        var stock = new ArrayList<Material>();
        for (var entry : remaining.entrySet()) {
            if (entry.getValue() <= 0) continue;
            int count = 0, limit = 0;
            for (var slot : slots.playerSlots) {
                ItemStack stack = slot.getStack();
                if (stack == null || !ItemKeyAdapter.stackMatches(stack, entry.getKey())) continue;
                count += ProductionInventory.usable(stack);
                limit = stack.getMaxStackSize();
            }
            if (count > 0) stock.add(new Material(entry.getKey(), Math.min(count, entry.getValue()), limit));
        }
        if (stock.isEmpty()) return null;
        var cells = new ArrayList<Material>();
        for (int index : layout.slots()) {
            var slot = slots.machineInputSlots.get(index);
            var current = slot.getStack();
            cells.add(new Material(current == null ? null : ItemKeyAdapter.fromStack(current),
                    current == null ? 0 : current.stackSize, slot.getSlotStackLimit()));
        }
        var load = allocate(recipe.inputs, cells, stock);
        if (load == null) return null;
        int index = layout.slots().get(load.slot());
        var dest = slots.machineInputSlots.get(index);
        for (var slot : slots.playerSlots) {
            var source = slot.getStack();
            if (ProductionInventory.usable(source) <= 0 || !ItemKeyAdapter.stackMatches(source, load.key())) continue;
            if (!dest.isItemValid(source) || dest.getHasStack() && MachineTransfer.count(dest.getStack(), source) == 0)
                return null;
            return new Load(index, load.key(), load.amount());
        }
        return null;
    }

    /** At most six slots. Search for the largest number of full batches that fit.
     * A narrower ingredient may need the only key accepted by another, broader slot. */
    static Load allocate(List<IngredientSpec> inputs, List<Material> cells, List<Material> stock) {
        if (inputs.isEmpty() || inputs.size() != cells.size() || stock.isEmpty()) return null;
        int high = 64;
        for (int i = 0; i < inputs.size(); i++)
            high = Math.min(high, cells.get(i).limit / Math.max(1, inputs.get(i).count));
        var available = stock.stream().mapToInt(Material::count).toArray();
        int low = 1;
        Load best = null;
        while (low <= high) {
            int batches = (low + high) / 2;
            var plan = new Load[inputs.size()];
            if (!assign(inputs, cells, stock, available, batches, plan, 0)) {
                high = batches - 1;
                continue;
            }
            for (Load step : plan) if (step != null) {
                best = step;
                break;
            }
            low = batches + 1;
        }
        return best;
    }

    private static boolean assign(List<IngredientSpec> inputs, List<Material> cells, List<Material> stock,
                                  int[] available, int batches, Load[] plan, int index) {
        if (index == inputs.size()) return true;
        var spec = inputs.get(index);
        var cell = cells.get(index);
        if (cell.count > 0 && (cell.key == null || !spec.accepts(cell.key))) return false;
        int amount = spec.count * batches - cell.count;
        plan[index] = null;
        if (amount <= 0) return assign(inputs, cells, stock, available, batches, plan, index + 1);
        for (int j = 0; j < stock.size(); j++) {
            var item = stock.get(j);
            if (amount > available[j] || cell.count + amount > item.limit || !spec.accepts(item.key)
                    || cell.count > 0 && !item.key.equals(cell.key)) continue;
            available[j] -= amount;
            plan[index] = new Load(index, item.key, amount);
            boolean fits = assign(inputs, cells, stock, available, batches, plan, index + 1);
            available[j] += amount;
            if (fits) return true;
        }
        return false;
    }
}
