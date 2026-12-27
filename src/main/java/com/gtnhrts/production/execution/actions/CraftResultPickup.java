package com.gtnhrts.production.execution.actions;

import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.production.execution.gui.ClickPrediction;
import com.gtnhrts.production.execution.gui.ClickReceipts;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** 工作台取成品的落点选择。只读取相邻容器，不从中拿取旧库存。 */
final class CraftResultPickup {
    private final List<Slot> players;
    private final ItemStack output;
    private final int[] before, credited;
    private final boolean[] blocked;
    private final List<Slot> grid;
    private final ItemStack[] inputs;
    private final List<ToolReturn> tools = new ArrayList<>();
    private record ToolReturn(ItemStack tool, int count) {}
    private final List<ContainerReturn> containers = new ArrayList<>();
    private record ContainerReturn(ItemStack stack, int before, int perBatch) {}
    private final boolean ae;
    final boolean direct;
    final int limit;
    private int outstanding;
    private boolean shiftRecorded;

    /** Take the baseline before dispatch, including before AE2's native CRAFT_ITEM packet. */
    CraftResultPickup(List<Slot> players, ItemStack output, List<Slot> grid, CraftGridBatch batch,
                      int limit, boolean direct, boolean ae) {
        this.players = List.copyOf(players);
        this.output = output.copy();
        this.limit = limit;
        this.direct = direct;
        this.ae = ae;
        outstanding = direct ? output.stackSize : 0;
        before = new int[players.size()];
        credited = new int[players.size()];
        blocked = new boolean[players.size()];
        for (int i = 0; i < before.length; i++) {
            Slot slot = players.get(i);
            before[i] = count(slot);
            blocked[i] = slot.getHasStack() && before[i] == 0;
        }
        this.grid = List.copyOf(grid);
        inputs = new ItemStack[grid.size()];
        for (int i = 0; i < inputs.length; i++) {
            if (batch == null || batch.pattern()[i] == null) continue;
            ItemStack input = grid.get(i).getStack().copy();
            if (!batch.pattern()[i].nonConsumed) {
                inputs[i] = input;
                if (!ae && input.getItem().hasContainerItem(input))
                    expectContainer(CraftGridBatch.containerOf(input));
            } else if (!CraftStationAction.BatchSafetyPolicy.mayGtToolBreakOnBatch(
                    ToolSet1710.hasGtWear(input), CraftGridBatch.toolUses(input), limit)) {
                // A GT tool whose remaining durability is exhausted by this batch may break cleanly.
                tools.add(new ToolReturn(input, toolCount(input)));
            }
        }
    }

    // Forge 可把空桶放回原格或直接放入背包。相同的返还物要合计，旧库存不能抵本批返还。
    private void expectContainer(ItemStack stack) {
        if (stack == null || stack.stackSize <= 0
                || stack.isItemStackDamageable() && stack.getItemDamage() > stack.getMaxDamage()) return;
        for (int i = 0; i < containers.size(); i++) {
            var saved = containers.get(i);
            if (same(saved.stack, stack)) {
                containers.set(i, new ContainerReturn(stack, saved.before, saved.perBatch + stack.stackSize));
                return;
            }
        }
        containers.add(new ContainerReturn(stack, containerCount(stack), stack.stackSize));
    }

    private int containerCount(ItemStack stack) {
        int total = 0;
        for (Slot slot : players) if (same(slot.getStack(), stack)) total += slot.getStack().stackSize;
        for (Slot slot : grid) if (same(slot.getStack(), stack)) total += slot.getStack().stackSize;
        return total;
    }

    /** Reclaim grid contents directly instead of letting Shift route tools into adjacent storage. */
    static CraftResultPickup reclaim(List<Slot> players, Slot source) {
        return new CraftResultPickup(players, source.getStack(), List.of(source), null, 1, true, false);
    }

    private int toolCount(ItemStack tool) {
        return countTool(players, tool) + countTool(grid, tool);
    }

    private static int countTool(List<Slot> slots, ItemStack tool) {
        int total = 0;
        for (Slot slot : slots) {
            ItemStack current = slot.getStack();
            if (current == null || current.getItem() != tool.getItem()) continue;
            // Durability, charge and display NBT can change during crafting.
            if (tool.getHasSubtypes() && current.getItemDamage() != tool.getItemDamage()
                    && !(tool.hasTagCompound() && tool.getTagCompound().hasKey("GT.ToolStats")
                        && tool.getItemDamage() >= 100 && current.getItemDamage() / 2 == tool.getItemDamage() / 2))
                continue;
            total += current.stackSize;
        }
        return total;
    }

    private int count(Slot slot) {
        ItemStack item = slot.getStack();
        return same(item, output) ? item.stackSize : 0;
    }

    /** Bind a vanilla Shift result to its actual predicted destination slots in the dispatch tick.
     * A later inventory increase alone cannot replace missing or redirected products. */
    void recordShift() {
        for (int i = 0; i < before.length; i++) credited[i] = count(players.get(i)) - before[i];
        shiftRecorded = true;
    }

    /** After a resync part of a result may already be in the bag. Do not take
     * another result. Rebuild only this receipt, then check the grid as usual. */
    int heldResult(ItemStack held) {
        if (!same(held, output) || held.stackSize <= 0 || !direct && !shiftRecorded) return 0;
        long total = held.stackSize;
        for (int i = 0; i < before.length; i++) {
            int increase = count(players.get(i)) - before[i];
            if (increase < 0 || blocked[i] && increase > 0) return 0;
            total += increase;
        }
        return total <= (long) (direct ? 1 : limit) * output.stackSize && total % output.stackSize == 0
                ? (int) total : 0;
    }

    void returnedResult(int expected) {
        recordShift();
        long total = 0;
        for (int value : credited) total += value;
        if (total != expected || !accountedFor()) throw new ClickReceipts.Hold("归位后成品数量变化，请核对背包和合成格");
        outstanding = 0;
    }

    private boolean accountedFor() {
        for (int i = 0; i < before.length; i++) {
            if (credited[i] < 0 || (blocked[i] && credited[i] > 0)
                    || count(players.get(i)) - before[i] != credited[i]) return false;
        }
        return true;
    }

    /** Recheck the live cursor and destination before each placement, including split stacks. */
    Slot nextDestination(ItemStack cursor) {
        if (!direct || outstanding == 0 || cursor == null) return null;
        if (!same(cursor, output) || cursor.stackSize != outstanding)
            throw new ClickReceipts.Hold("合成取物后光标物品或数量变化，请核对持物");
        List<Slot> targets = destinations(players, cursor);
        if (targets.isEmpty()) throw new ClickReceipts.Hold("合成取物后背包空间变化，请核对持物");
        if (!accountedFor()) return null;
        Slot slot = targets.get(0);
        int moved = Math.min(outstanding, space(slot, slot.getStack(), cursor));
        credited[players.indexOf(slot)] += moved;
        outstanding -= moved;
        return slot;
    }

    /** Called only after the transaction barrier. Zero always means wait, never replay. */
    int received(ItemStack cursor, boolean reclaim) {
        if (cursor != null || outstanding != 0 || (!direct && !shiftRecorded) || !accountedFor()) return 0;
        long gained = 0;
        for (int value : credited) gained += value;
        if (gained > Integer.MAX_VALUE || gained > (long) limit * output.stackSize) return 0;
        int batches = CraftStationAction.BatchSafetyPolicy.resolveCompletedBatches((int) gained, output.stackSize, false);
        if (batches <= 0) return 0;
        if (reclaim) return !grid.get(0).getHasStack() ? 1 : 0;
        for (ToolReturn saved : tools) if (toolCount(saved.tool) < saved.count) return 0;
        // A terminal can replenish the exact same inputs. Its one server cursor result is required above.
        if (ae) return direct && batches == 1 ? 1 : 0;
        for (var saved : containers) {
            // 另一格可能同时消耗同种空容器，核对本批的净变化。
            int perBatch = saved.perBatch;
            for (ItemStack input : inputs) if (same(input, saved.stack)) perBatch--;
            if (containerCount(saved.stack) - saved.before < (long) batches * perBatch) return 0;
        }
        for (int i = 0; i < inputs.length; i++) {
            ItemStack input = inputs[i];
            if (input == null) continue;
            ItemStack now = grid.get(i).getStack();
            if (now == null) {
                if (input.stackSize != batches) return 0;
            } else if (same(input, now)) {
                if (input.stackSize - now.stackSize != batches) return 0;
            } else if (input.stackSize != batches || !input.getItem().hasContainerItem(input)
                    || !ClickPrediction.same(now, CraftGridBatch.containerOf(input))) {
                return 0;
            }
        }
        return batches;
    }

    private static boolean same(ItemStack stack, ItemStack sample) {
        return ClickPrediction.sameKind(stack, sample);
    }

    static int space(Slot slot, ItemStack current, ItemStack output) {
        // Merge capacity follows vanilla's strict tag check, even when a receipt may
        // tolerate a renderer adding an empty compound to an untagged item.
        if (!slot.isItemValid(output) || current != null && (!current.isItemEqual(output)
                || !ItemStack.areItemStackTagsEqual(current, output))) return 0;
        return Math.max(0, Math.min(slot.getSlotStackLimit(), output.getMaxStackSize())
                - (current == null ? 0 : current.stackSize));
    }

    /**
     * 匠魂合成站 Shift 取货会先补相邻容器里的同种堆叠，再把剩余量给玩家。
     * 扩容箱的堆叠上限可能超过物品上限，看到同种堆叠就改用普通点击。
     */
    static boolean mayRefillStorage(List<Slot> storage, ItemStack output) {
        if (storage.isEmpty() || !output.isStackable()) return false;
        for (Slot slot : storage) {
            ItemStack item = slot.getStack();
            if (item != null && item.stackSize > 0 && item.getItem() == output.getItem()
                    && (!output.getHasSubtypes() || item.getItemDamage() == output.getItemDamage())
                    && ItemStack.areItemStackTagsEqual(item, output)) return true;
        }
        return false;
    }

    static int gridItems(List<Slot> grid) {
        int count = 0;
        for (Slot slot : grid) {
            ItemStack input = slot.getStack();
            if (input != null && input.stackSize > 0) count += input.stackSize;
        }
        return count;
    }

    /** 先确认整批放得下，再拿起成品。优先并入已有堆叠，允许一批分到多个格子。 */
    static List<Slot> destinations(List<Slot> playerSlots, ItemStack output) {
        int remaining = output.stackSize;
        List<Slot> targets = new ArrayList<>();
        // Keep existing hotbar items in place. Prefer the main backpack, including its empty slots.
        for (int pass = 0; pass < 4; pass++) {
            for (Slot slot : playerSlots) {
                if ((slot.getSlotIndex() < 9) != (pass >= 2)) continue;
                ItemStack current = slot.getStack();
                boolean empty = current == null || current.stackSize <= 0;
                boolean useEmptySlots = (pass & 1) == 1;
                if (empty != useEmptySlots) continue;
                int space = space(slot, current, output);
                if (space <= 0) continue;
                targets.add(slot);
                remaining -= space;
                if (remaining <= 0) return targets;
            }
        }
        return List.of();
    }
}
