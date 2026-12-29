package com.gtnhrts.production.execution.actions;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.util.List;

/** A preview alone cannot identify the recipe or put a bound on a vanilla Shift-click. */
record CraftGridBatch(IngredientSpec[] pattern, int craftable, int toolUses) {
    static CraftGridBatch inspect(List<Slot> grid, IngredientSpec[] target, boolean shaped) {
        if (target == null || grid.size() != target.length) return null;
        int occupiedSlots = 0, requiredSlots = 0;
        for (Slot slot : grid) if (slot.getHasStack()) occupiedSlots++;
        for (IngredientSpec spec : target) if (spec != null) requiredSlots++;
        if (requiredSlots == 0 || occupiedSlots != requiredSlots) return null;
        IngredientSpec[] actual = new IngredientSpec[target.length];
        // NEI can compact or permute shapeless ingredients. Assign each spec to one actual slot.
        if (shaped) {
            for (int i = 0; i < target.length; i++) {
                if (!matches(grid.get(i), target[i])) return null;
                actual[i] = target[i];
            }
        } else {
            ItemKey[] keys = new ItemKey[target.length];
            for (int i = 0; i < grid.size(); i++) keys[i] = ItemKeyAdapter.fromStack(grid.get(i).getStack());
            if (!assign(keys, target, 0, actual)) return null;
        }

        int min = Integer.MAX_VALUE, tools = 64;
        for (int i = 0; i < actual.length; i++) {
            ItemStack stack = grid.get(i).getStack();
            if (actual[i] == null) {
                if (stack != null) return null;
                continue;
            }
            if (stack.stackSize > Math.min(stack.getMaxStackSize(), grid.get(i).getSlotStackLimit())) return null;
            if (actual[i].nonConsumed) tools = Math.min(tools, toolUses(stack));
            else min = Math.min(min, stack.stackSize);
        }
        // With only reusable ingredients the matrix itself cannot bound a Shift-click.
        return new CraftGridBatch(actual, min, tools);
    }

    static int toolUses(ItemStack stack) {
        if (ToolSet1710.isUnusableForCrafting(stack)) return 0;
        int safe = ToolSet1710.estimateSafeCraftUses(stack);
        if (stack.hasTagCompound() && stack.getTagCompound().hasKey("InfiTool")) {
            var infi = stack.getTagCompound().getCompoundTag("InfiTool");
            int total = infi.getInteger("TotalDurability");
            if (total > 0) safe = Math.min(safe, total - infi.getInteger("Damage") - RtsConfig.toolMinDurability);
        }
        return safe > 0 ? safe : ToolSet1710.canCompleteSingleGtContainerCraft(stack) ? 1 : 0;
    }

    private static boolean assign(ItemKey[] keys, IngredientSpec[] target, int next, IngredientSpec[] actual) {
        while (next < target.length && target[next] == null) next++;
        if (next == target.length) return true;
        for (int i = 0; i < keys.length; i++) {
            if (actual[i] != null || !target[next].accepts(keys[i])) continue;
            actual[i] = target[next];
            if (assign(keys, target, next + 1, actual)) return true;
            actual[i] = null;
        }
        return false;
    }

    private static boolean matches(Slot slot, IngredientSpec spec) {
        if (spec == null) return !slot.getHasStack();
        return slot.getHasStack() && spec.accepts(ItemKeyAdapter.fromStack(slot.getStack()));
    }

    /** Return zero when nothing fits, one for cursor pickup, or the full safe Shift quantity. */
    int pickupLimit(List<Slot> grid, List<Slot> players, ItemStack output, int remaining, boolean singleOnly) {
        if (remaining <= 0 || toolUses <= 0 || output == null || output.stackSize <= 0) return 0;
        int cap = Math.min(64, Math.min(remaining, toolUses));
        if (!singleOnly && craftable > 1 && craftable <= cap
                && fits(grid, players, output, craftable, craftable == remaining)) return craftable;
        return fits(grid, players, output, 1, remaining == 1) ? 1 : 0;
    }

    /**
     * Adapted from peco331's AE2 NEI AutoCraft Bridge, ServerCrafting.fittingCrafts
     * (MIT, see META-INF/licenses/ae2-nei-autocraft-bridge.txt). We simulate the
     * player slots locally. Unmodified servers cannot limit a Shift to a partial stack.
     */
    int terminalBatches(List<Slot> grid, List<Slot> players, ItemStack output, int remaining, boolean single) {
        if (output == null || output.stackSize <= 0 || remaining <= 0) return 0;
        int perCraft = output.stackSize;
        int max = output.getMaxStackSize();
        int full = max / perCraft;
        int requested = Math.min(remaining, toolUses);
        if (single || full <= 1) return pickupLimit(grid, players, output, remaining, true);
        // A full Shift is one server action. A tail only consumes what we can see
        // in the matrix, so lack of ME stock cannot strand an unfinished cursor.
        if (requested >= full && craftable >= full && fits(grid, players, output, full, full == remaining))
            return full;
        requested = Math.min(Math.min(requested, craftable), 16);
        for (int n = Math.min(requested, max / perCraft); n > 0; n--) {
            if (fits(grid, players, output, n, n == remaining)) return n;
        }
        return 0;
    }

    /** Include containers and tools in the same capacity calculation as the product. */
    private boolean fits(List<Slot> grid, List<Slot> players, ItemStack output, int batches, boolean last) {
        ItemStack[] simulated = new ItemStack[players.size()];
        for (int i = 0; i < simulated.length; i++) simulated[i] = ItemStack.copyItemStack(players.get(i).getStack());
        if (!reserve(players, simulated, output, (long) output.stackSize * batches)) return false;
        for (int i = 0; i < pattern.length; i++) {
            if (pattern[i] == null) continue;
            ItemStack input = grid.get(i).getStack();
            if (pattern[i].nonConsumed) {
                if (!reserve(players, simulated, input, input.stackSize)) return false;
            } else {
                if (last && input.stackSize > batches && !reserve(players, simulated, input, input.stackSize - batches))
                    return false;
                if (input.getItem().hasContainerItem(input)) {
                    ItemStack returned = containerOf(input);
                    if (returned != null && !reserve(players, simulated, returned, (long) returned.stackSize * batches))
                        return false;
                }
            }
        }
        return true;
    }

    static boolean canReclaim(List<Slot> grid, List<Slot> players) {
        ItemStack[] simulated = new ItemStack[players.size()];
        for (int i = 0; i < simulated.length; i++) simulated[i] = ItemStack.copyItemStack(players.get(i).getStack());
        for (Slot cell : grid) {
            ItemStack input = cell.getStack();
            if (input != null && !reserve(players, simulated, input, input.stackSize)) return false;
        }
        return true;
    }

    static ItemStack containerOf(ItemStack input) {
        ItemStack probe = input.copy();
        probe.stackSize = 1;
        return probe.getItem().getContainerItem(probe);
    }

    private static boolean reserve(List<Slot> players, ItemStack[] simulated, ItemStack sample, long count) {
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < simulated.length; i++) {
                ItemStack current = simulated[i];
                if ((current == null) != (pass == 1)) continue;
                int space = CraftResultPickup.space(players.get(i), current, sample);
                if (space <= 0) continue;
                int moved = (int) Math.min(space, count);
                if (current == null) {
                    simulated[i] = sample.copy();
                    simulated[i].stackSize = moved;
                } else current.stackSize += moved;
                if ((count -= moved) == 0) return true;
            }
        }
        return false;
    }
}
