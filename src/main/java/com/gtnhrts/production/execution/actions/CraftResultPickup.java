package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.TransferBalance;
import com.gtnhrts.production.execution.ItemMovements;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.client.RtsI18n;

import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/** 工作台取成品的落点选择。只读取相邻容器，不从中拿取旧库存。 */
final class CraftResultPickup {
    private final List<Slot> players;
    private final ItemStack output;
    private final int[] before, credited;
    private final boolean[] blocked;
    private List<Slot> grid;
    private final ItemStack[] inputs;
    private final List<ToolReturn> tools = new ArrayList<>();
    private final java.util.Map<Slot, ItemStack> toolsUsed = new java.util.LinkedHashMap<>();
    boolean reclaimToStorage;
    private record ToolReturn(ItemStack tool, int count) {}
    private final List<ContainerReturn> containers = new ArrayList<>();
    private record ContainerReturn(ItemStack stack, int before, int perBatch) {}
    private final boolean ae;
    final boolean direct;
    final int limit;
    private int outstanding;
    private boolean shiftRecorded;
    private int cursorReads;
    private List<Slot> outputSlots;

    void reserveToolSlots(java.util.Collection<Slot> origins) {
        if (!origins.isEmpty()) outputSlots = players.stream().filter(s -> !origins.contains(s)).toList();
    }

    /** Take the baseline before dispatch, including before AE2's native CRAFT_ITEM packet. */
    CraftResultPickup(List<Slot> players, ItemStack output, List<Slot> grid, CraftGridBatch batch,
                      int limit, boolean direct, boolean ae) {
        this.players = List.copyOf(players);
        this.output = output.copy();
        this.limit = limit;
        this.direct = direct;
        this.ae = ae;
        outstanding = direct ? output.stackSize * (ae ? limit : 1) : 0;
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
            if (batch.pattern()[i].nonConsumed) toolsUsed.put(grid.get(i), input);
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

    // 只接管服务器刚同步的同一笔取回。GT 合成会改耐久；不放宽材料、名称和其他标签。
    Slot reclaimSource() {
        return direct && !reclaimToStorage && grid.size() == 1 && outstanding == output.stackSize
                && returnedBalance(0) ? grid.get(0) : null;
    }

    boolean resumeReclaim(ItemStack held) {
        Slot source = reclaimSource();
        if (source == null || source.getHasStack() || held == null || held.stackSize != outstanding) return false;
        if (same(held, output)) return true;
        if (outstanding != 1 || !held.isItemEqual(output)
                || !ToolSet1710.hasGtWear(output) || !ToolSet1710.hasGtWear(held)) return false;
        var original = (net.minecraft.nbt.NBTTagCompound) output.getTagCompound().copy();
        var actual = (net.minecraft.nbt.NBTTagCompound) held.getTagCompound().copy();
        original.getCompoundTag("GT.ToolStats").removeTag("Damage");
        actual.getCompoundTag("GT.ToolStats").removeTag("Damage");
        if (!original.equals(actual)) return false;
        output.setTagCompound((net.minecraft.nbt.NBTTagCompound) held.getTagCompound().copy());
        for (int i = 0; i < before.length; ++i) {
            before[i] = count(players.get(i));
            blocked[i] = players.get(i).getHasStack() && before[i] == 0;
        }
        return true;
    }

    // 已确认两次点击，核对原格残影和实际落点。清理和关窗使用同一判定，不修改格子。
    Slot returnedToolEcho(ItemStack cursor) {
        if (cursor != null || outstanding != 0 || grid.size() != 1 || output.stackSize != 1
                || !accountedFor() || !returnedBalance(1)) return null;
        var cell = grid.get(0);
        return count(cell) == 1 ? cell : null;
    }

    record ReclaimGroup(List<Slot> sources, Slot destination, CraftResultPickup receipt) {}

    /** AE2 can refill eight identical cells at once. Collect plain leftovers in one pass
     * when they fit in one backpack stack. Verify every cleared cell and the exact gain. */
    static ReclaimGroup group(List<Slot> players, List<Slot> grid, Slot first) {
        var item = first.getStack();
        if (item == null || GuiClickDriver.CooldownPolicy.isSensitiveItem(item.isItemStackDamageable(),
                item.hasTagCompound(), item.getMaxStackSize()) || item.getItem().hasContainerItem(item)) return null;
        var sources = new ArrayList<Slot>();
        var combined = item.copy();
        combined.stackSize = 0;
        for (var cell : grid) {
            var stack = cell.getStack();
            if (stack == null || stack.hasTagCompound() || !stack.isItemEqual(item)
                    || combined.stackSize + stack.stackSize > item.getMaxStackSize()) continue;
            combined.stackSize += stack.stackSize;
            sources.add(cell);
        }
        if (sources.size() < 2) return null;
        var targets = destinations(players, combined);
        if (targets.size() != 1) return null;
        Slot destination = targets.get(0);
        var receipt = new CraftResultPickup(players, combined, sources, null, 1, true, false);
        receipt.outstanding = 0;
        receipt.credited[players.indexOf(destination)] = combined.stackSize;
        return new ReclaimGroup(sources, destination, receipt);
    }

    static long damage(ItemStack stack) {
        var tag = stack.getTagCompound();
        if (tag != null && tag.hasKey("GT.ToolStats")) return tag.getCompoundTag("GT.ToolStats").getLong("Damage");
        if (tag != null && tag.hasKey("InfiTool")) return tag.getCompoundTag("InfiTool").getInteger("Damage");
        return stack.isItemStackDamageable() ? stack.getItemDamage() : -1;
    }

    void describeReceipt(BlockPos3 pos, boolean reclaim, java.util.Map<Slot, Slot> origins) {
        toolsUsed.forEach((slot, beforeUse) -> {
            var origin = origins.get(slot);
            String place = ItemMovements.at(pos, slot.getSlotIndex());
            var after = slot.getStack();
            long start = damage(beforeUse);
            long end = after != null && beforeUse.getItem() == after.getItem() ? damage(after) : -1;
            String wear = start >= 0 && end >= 0 ? RtsI18n.zhEn("损耗值 ", "Wear ") + start + " → " + end : "";
            ItemMovements.record(ItemMovements.Status.CONFIRMED, ItemMovements.Action.USE,
                    ItemKeyAdapter.fromStack(beforeUse), 1, origin == null ? place : destination(origin, !players.contains(origin)),
                    place, wear);
        });
        var result = ItemKeyAdapter.fromStack(output);
        for (int i = 0; i < credited.length; i++) {
            if (credited[i] <= 0) continue;
            ItemMovements.move(reclaim ? ItemMovements.Action.RESTORE : ItemMovements.Action.RECEIVE, result, credited[i],
                    ItemMovements.at(pos, reclaim && grid.size() == 1 ? grid.get(0).getSlotIndex() : -1),
                    destination(players.get(i), reclaimToStorage));
        }
    }

    private static String destination(Slot slot, boolean storage) {
        if (!storage) return ItemMovements.bag(slot.getSlotIndex());
        if (slot.inventory instanceof net.minecraft.tileentity.TileEntity tile)
            return ItemMovements.at(new BlockPos3(tile.xCoord, tile.yCoord, tile.zCoord), slot.getSlotIndex());
        return ItemMovements.slot(RtsI18n.zhEn("关联箱", "Attached chest"), slot.getSlotIndex());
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

    /** 原工作台完整同步后才可调用。玩家槽仍指向同一背包，合成格必须改读新窗口。 */
    boolean rebindShift(List<Slot> cells, java.util.Map<Slot, Slot> origins) {
        if (direct || ae || !shiftRecorded || cells.size() != grid.size()) return false;
        for (int i = 0; i < cells.size(); i++) {
            var old = grid.get(i);
            if (toolsUsed.containsKey(old)) toolsUsed.put(cells.get(i), toolsUsed.remove(old));
            if (origins.containsKey(old)) origins.put(cells.get(i), origins.remove(old));
        }
        grid = List.copyOf(cells);
        recordShift();
        return true;
    }

    boolean shiftRolledBack() {
        if (direct || ae || !shiftRecorded || !accountedFor()) return false;
        for (int gained : credited) if (gained != 0) return false;
        for (int i = 0; i < inputs.length; i++) {
            var original = inputs[i] != null ? inputs[i] : toolsUsed.get(grid.get(i));
            if (!ClickPrediction.same(original, grid.get(i).getStack())) return false;
        }
        return true;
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
        return total <= (long) limit * output.stackSize && total % output.stackSize == 0
                ? (int) total : 0;
    }

    boolean returnedBalance(int expected) {
        long total = 0;
        for (int i = 0; i < before.length; i++) {
            int gain = count(players.get(i)) - before[i];
            if (gain < 0 || blocked[i] && gain > 0) return false;
            total += gain;
        }
        return total == expected;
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
            if (credited[i] < 0 || (blocked[i] && credited[i] > 0)) return false;
            if (count(players.get(i)) - before[i] == credited[i]) continue;
            // 有些装备到快捷栏后才第一次写入电量、模式。只认本次已分配的空格，后面仍核对耗料。
            var placed = players.get(i).getStack();
            if (ae || limit != 1 || credited[i] != 1 || before[i] != 0 || output.stackSize != 1
                    || output.hasTagCompound() && !output.getTagCompound().hasNoTags()
                    || placed == null || placed.stackSize != 1 || placed.getMaxStackSize() != 1
                    || !placed.isItemEqual(output) || !placed.hasTagCompound()
                    || java.util.Arrays.stream(inputs).noneMatch(java.util.Objects::nonNull)) return false;
        }
        return true;
    }

    /** Recheck the live cursor and destination before each placement, including split stacks. */
    Slot nextDestination(ItemStack cursor) {
        if (!direct || outstanding == 0 || cursor == null) return null;
        // Some equipment initializes its energy/settings tag only when taken out of the grid.
        // Bind the actual single result, leaving all pre-existing bag slots protected.
        if (!ae && !same(cursor, output) && outstanding == 1 && output.stackSize == 1
                && cursor.stackSize == 1 && cursor.isItemEqual(output) && cursor.getMaxStackSize() == 1
                && cursor.hasTagCompound() && java.util.Arrays.stream(inputs).anyMatch(java.util.Objects::nonNull)
                && accountedFor()) {
            output.setTagCompound((net.minecraft.nbt.NBTTagCompound) cursor.getTagCompound().copy());
            for (int i = 0; i < players.size(); i++) {
                before[i] = count(players.get(i));
                blocked[i] = players.get(i).getHasStack() && before[i] == 0;
            }
        }
        // updateHeld can arrive once per CRAFT_ITEM. Earlier updates belong to
        // this request, so wait for the final one without replaying any packet.
        if (ae && same(cursor, output) && cursor.stackSize > 0 && cursor.stackSize < outstanding
                && cursor.stackSize % output.stackSize == 0) return null;
        if (!same(cursor, output) || ae && cursor.stackSize % output.stackSize != 0)
            throw new ClickReceipts.Hold("合成取物后光标物品变化，请核对持物");
        if (destinations(players, cursor).isEmpty())
            throw new ClickReceipts.Hold("合成取物后背包空间变化，请核对持物");
        if (cursor.stackSize != outstanding || !accountedFor()) {
            int expected = outstanding;
            for (int value : credited) expected += value;
            if (cursor.stackSize <= 0 || cursor.stackSize > expected || !returnedBalance(expected - cursor.stackSize)) {
                if (++cursorReads <= 3) return null;
                throw new ClickReceipts.Hold("合成取物后光标与背包数量不符，请核对持物");
            }
            recordShift();
            outstanding = cursor.stackSize;
        }
        cursorReads = 0;
        List<Slot> targets = destinations(outputSlots == null ? players : outputSlots, cursor);
        if (targets.isEmpty() && outputSlots != null) targets = destinations(players, cursor);
        Slot slot = targets.get(0);
        int moved = Math.min(outstanding, space(slot, slot.getStack(), cursor));
        credited[players.indexOf(slot)] += moved;
        outstanding -= moved;
        return slot;
    }

    /** Called only after the transaction barrier. Zero always means wait, never replay. */
    int received(ItemStack cursor, boolean reclaim) {
        // Native AE2 Shift has no local click prediction. Credit actual slot deltas.
        if (ae && !direct && cursor == null) recordShift();
        if (cursor != null || outstanding != 0 || (!direct && !shiftRecorded) || !accountedFor()) return 0;
        long gained = 0;
        for (int value : credited) gained += value;
        if (gained > Integer.MAX_VALUE || gained > (long) (limit + (ae && !direct ? 1 : 0)) * output.stackSize) return 0;
        int batches = CraftStationAction.BatchSafetyPolicy.resolveCompletedBatches((int) gained, output.stackSize, false);
        if (batches <= 0) return 0;
        if (reclaim) {
            // 归还工具或余料与仓库取物一样，以实际落点为准。分组合并仍需所有来源清空。
            if (grid.size() == 1) {
                Slot source = grid.get(0);
                if (source.getHasStack() && !same(source.getStack(), output)) return 0;
                var move = new TransferBalance(output.stackSize, gained, output.stackSize - count(source));
                return move.paired() == output.stackSize ? 1 : 0;
            }
            return grid.stream().noneMatch(Slot::getHasStack) ? 1 : 0;
        }
        for (ToolReturn saved : tools) if (toolCount(saved.tool) < saved.count) return 0;
        // A terminal can replenish the exact same inputs. Its native inventory
        // update (or confirmed hand transfer) is the receipt for these crafts.
        if (ae) return batches;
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

    /** Count a refill only for a plain ingredient in the same cell. Tools and containers
     * need a complete network readback because their post-craft stack can change. */
    boolean recordReplenishment(int batches, Ae2WindowCache cache) {
        var debit = new HashMap<ItemKey, Integer>();
        boolean known = ae && batches > 0 && tools.isEmpty();
        for (int i = 0; i < inputs.length; i++) {
            var input = inputs[i];
            var now = grid.get(i).getStack();
            if (input == null) {
                if (now != null) known = false;
                continue;
            }
            int refill = batches - input.stackSize + (now == null ? 0 : now.stackSize);
            if (input.getItem().hasContainerItem(input) || now != null && !same(input, now)
                    || refill < 0 || refill > batches) {
                known = false;
                StationRegistry.addStackAndContainedFluid(debit, input, batches);
            } else if (refill > 0) {
                cache.withdrew(input, refill);
                StationRegistry.addStackAndContainedFluid(debit, input, refill);
            }
        }
        if (!known) cache.requireFullSync();
        cache.reserveRefills(debit);
        return !debit.isEmpty() || !known;
    }

    void reserveUnconfirmedInputs(Ae2WindowCache cache) {
        var debit = new HashMap<ItemKey, Integer>();
        for (var input : inputs) if (input != null) StationRegistry.addStackAndContainedFluid(debit, input, limit);
        cache.reserveRefills(debit);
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
