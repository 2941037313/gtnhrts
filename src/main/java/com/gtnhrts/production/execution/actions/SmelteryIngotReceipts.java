package com.gtnhrts.production.execution.actions;

import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.util.GTOreDictUnificator;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** GT periodically unifies ingots in place. Follow only a settled pickup in its original player slot. */
public final class SmelteryIngotReceipts {
    private final Map<ItemKey, PlannedStage> melts = new HashMap<>();
    private final Map<Integer, Receipt> slots = new HashMap<>();

    public SmelteryIngotReceipts(List<PlannedStage> stages) {
        for (var stage : stages) {
            ItemKey input = singleInput(stage.recipe);
            if (input != null && stage.consumedInputs.getOrDefault(input, 0) == stage.batches)
                melts.putIfAbsent(input, stage);
        }
    }

    private static ItemKey singleInput(RecipeStep step) {
        if (step.kind != RecipeStep.Kind.TIC_SMELTERY_MELT || step.inputs.size() != 1) return null;
        var input = step.inputs.get(0);
        return !input.nonConsumed && input.count == 1 && input.alternatives.size() == 1
                ? input.alternatives.get(0) : null;
    }

    static boolean sameMelt(RecipeStep planned, ItemKey unified, List<RecipeStep> registered) {
        ItemKey original = singleInput(planned);
        if (original == null || unified == null || unified.equals(original) || planned.primaryOutputCount <= 0)
            return false;
        boolean before = false, after = false;
        for (var step : registered) {
            if (planned.primaryOutputCount != step.primaryOutputCount
                    || !planned.primaryOutput.equals(step.primaryOutput)) continue;
            var input = singleInput(step);
            before |= original.equals(input);
            after |= unified.equals(input);
            if (before && after) return true;
        }
        return false;
    }

    private static ItemKey unifiedIngot(ItemStack stack, RecipeStep planned) {
        try {
            var source = GTOreDictUnificator.getAssociation(stack);
            if (source == null || !source.hasValidPrefixMaterialData() || source.mPrefix != OrePrefixes.ingot) return null;
            var canonical = GTOreDictUnificator.get(true, stack.copy());
            if (canonical == null || canonical.hasTagCompound() || canonical.isItemEqual(stack)) return null;
            var target = GTOreDictUnificator.getAssociation(canonical);
            if (target == null || !target.hasValidPrefixMaterialData() || target.mPrefix != OrePrefixes.ingot
                    || source.mMaterial.mMaterial != target.mMaterial.mMaterial) return null;
            ItemKey unified = ItemKeyAdapter.fromStack(canonical);
            return sameMelt(planned, unified, TinkersRecipeBridge.findRecipesProducing(planned.primaryOutput))
                    ? unified : null;
        } catch (LinkageError | RuntimeException unavailable) {
            return null;
        }
    }

    public void watch(StorageFetchAction fetch) {
        if (melts.isEmpty()) return;
        var mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return;
        var player = mc.thePlayer;
        var inventory = player.inventory.mainInventory;
        var empty = emptySlots(inventory);
        fetch.onMeltReceipt((key, count) -> {
            var stage = melts.get(key);
            if (stage == null || player != mc.thePlayer || inventory != player.inventory.mainInventory) return;
            int slot = arrival(inventory, empty, key, count);
            if (slot < 0) return;
            var unified = unifiedIngot(inventory[slot], stage.recipe);
            if (unified != null) slots.put(slot, new Receipt(stage.stageIndex, key, unified, count));
        });
    }

    static BitSet emptySlots(ItemStack[] inventory) {
        var slots = new BitSet();
        for (int i = 0; i < ProductionInventory.limit(inventory); i++) if (inventory[i] == null) slots.set(i);
        return slots;
    }

    // A merge into a carried stack or ambiguous simultaneous pickups give no ownership proof.
    static int arrival(ItemStack[] inventory, BitSet empty, ItemKey key, int count) {
        int slot = -1;
        for (int i = empty.nextSetBit(0); i >= 0; i = empty.nextSetBit(i + 1)) {
            var stack = inventory[i];
            if (stack == null) continue;
            empty.clear(i);
            if (!key.equals(ItemKeyAdapter.fromStack(stack))) continue;
            if (stack.hasTagCompound() || slot != -1 || stack.stackSize != count) slot = -2;
            else slot = i;
        }
        return slot;
    }

    static final class Receipt {
        final int stage;
        final ItemKey original, unified;
        int remaining;
        private boolean converted;

        Receipt(int stage, ItemKey original, ItemKey unified, int count) {
            this.stage = stage;
            this.original = original;
            this.unified = unified;
            remaining = count;
        }

        int observe(ItemKey current, int count) {
            if (count != remaining || (!unified.equals(current) && (converted || !original.equals(current))))
                remaining = 0;
            if (unified.equals(current)) converted = true;
            return converted ? remaining : 0;
        }
    }

    /** Never grant credit in a different slot, for a changed quantity, or after an interrupted observation. */
    private int converted(Receipt receipt, ItemStack stack) {
        if (stack == null || stack.hasTagCompound()) return receipt.observe(null, 0);
        return receipt.observe(ItemKeyAdapter.fromStack(stack), stack.stackSize);
    }

    public int outstanding(PlannedStage stage, ItemKey key, int required) {
        if (slots.isEmpty() || stage.recipe.kind != RecipeStep.Kind.TIC_SMELTERY_MELT) return required;
        var mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return required;
        var inventory = mc.thePlayer.inventory.mainInventory;
        for (var entry : slots.entrySet()) {
            var receipt = entry.getValue();
            if (receipt.stage == stage.stageIndex && receipt.original.equals(key))
                required -= converted(receipt, inventory[entry.getKey()]);
        }
        return Math.max(0, required);
    }

    Slot convertedSlot(Minecraft mc, Container open, PlannedStage stage) {
        if (slots.isEmpty()) return null;
        for (Object obj : open.inventorySlots) {
            if (!(obj instanceof Slot slot) || slot.inventory != mc.thePlayer.inventory) continue;
            var receipt = slots.get(slot.getSlotIndex());
            if (receipt != null && receipt.stage == stage.stageIndex
                    && receipt.original.equals(singleInput(stage.recipe))
                    && converted(receipt, slot.getStack()) > 0) return slot;
        }
        return null;
    }

    void consumed(int slot) {
        var receipt = slots.get(slot);
        if (receipt != null && --receipt.remaining <= 0) slots.remove(slot);
    }
}
