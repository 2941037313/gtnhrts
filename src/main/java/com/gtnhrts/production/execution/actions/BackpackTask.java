package com.gtnhrts.production.execution.actions;

import com.gtnhrts.compat.BackpackStorageBridge;
import com.gtnhrts.compat.BackpackStorageBridge.CarriedBackpack;
import com.gtnhrts.interaction.IInteractionSession;
import com.gtnhrts.interaction.InteractionResult;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.interaction.session.ContainerInteractionScript;
import com.gtnhrts.interaction.session.ContainerInteractionSession;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.ItemMovements;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BackpackRules;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayDeque;
import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Mining packs receive ore in place. Manual unloading uses separate, initially empty player slots. */
public final class BackpackTask implements IExecutionStep, ContainerInteractionScript {
    private final ArrayDeque<CarriedBackpack> bags;
    private final boolean unloading;
    private final ArrayDeque<PutItemAction> deliveries = new ArrayDeque<>();
    private BackpackOpener opener;
    private ContainerInteractionSession session;
    private Slot source, destination;
    private ItemStack sample;
    private int before, destBefore, moved, stored;
    private PutItemAction planned;
    private boolean more, noSpace, noStorage, rejected;
    private String name = "", failure = "";

    public BackpackTask(List<CarriedBackpack> packs, boolean unloading) {
        this.bags = new ArrayDeque<>(packs);
        this.unloading = unloading;
    }

    public boolean mining() { return !unloading; }
    public int moved() { return moved; }

    public String packingResult() {
        if (moved > 0) return zhEn("已装矿 ×", "Packed ore ×") + moved;
        if (!failure.isEmpty()) return failure;
        if (rejected) return zhEn("背包未接收矿物", "Ore transfer rejected");
        return zhEn("挖矿背包没有能放下这些矿物的格子", "No mining pack slot accepts this ore");
    }

    static boolean oreName(String name) {
        return name != null && (name.startsWith("ore") && !name.startsWith("oreDict")
                || name.startsWith("rawOre") || name.startsWith("crushed"));
    }

    public static boolean ore(ItemStack stack) {
        if (stack == null || stack.stackSize <= 0 || stack.getItem() == null || stack.getMaxStackSize() <= 1
                || BackpackStorageBridge.isAnyBackpackItem(stack)) return false;
        for (int id : OreDictionary.getOreIDs(stack)) if (oreName(OreDictionary.getOreName(id))) return true;
        String reg = ItemKeyAdapter.getCachedRegistryId(stack.getItem());
        return reg != null && (reg.startsWith("gregtech:gt.blockore")
                || reg.startsWith("minecraft:") && reg.endsWith("_ore"));
    }

    @Override public Status tick(Minecraft mc) {
        if (!deliveries.isEmpty() && session == null) {
            var job = deliveries.peek();
            Status state = job.tick(mc);
            if (state == Status.RUNNING) return state;
            if (state == Status.FAILED) {
                failure = job.getFailureReason();
                return state;
            }
            stored += job.confirmedReturnCount();
            deliveries.remove();
            return Status.RUNNING;
        }
        if (session == null) {
            if (more && !noSpace) {
                more = false;
                if (!opener.permitted()) return Status.DONE;
                opener = new BackpackOpener(opener.pos, opener.model, 0);
            } else {
                if (bags.isEmpty()) return Status.DONE;
                var bag = bags.remove();
                name = bag.displayName;
                opener = new BackpackOpener(bag.virtualPos, bag.model, unloading ? 0 : BackpackRules.MINE);
            }
            session = new ContainerInteractionSession(opener.pos, opener, this);
        }
        if (session.tick(mc) != IInteractionSession.State.FINISHED) return Status.RUNNING;
        var result = session.result();
        opener.restore(mc);
        if (!result.isOk()) {
            session.cancel(mc);
            if (unloading || source != null || mc.thePlayer.inventory.getItemStack() != null) {
                failure = result.detail();
                return Status.FAILED;
            }
            failure = zhEn("未能打开或使用 ", "Could not use ") + name;
            com.gtnhrts.FailureLog.event("挖矿装包 " + name + " " + result.detail());
        }
        session = null;
        if (!unloading && moved > 0 && com.gtnhrts.production.execution.ProductionInventory.slots(
                mc.thePlayer.inventory.mainInventory).stream().noneMatch(BackpackTask::ore))
            return Status.DONE;
        return Status.RUNNING;
    }

    @Override public StepState tickOpen(Minecraft mc, Container window, GuiClickDriver clicks) {
        if (source != null) {
            int gain = count(destination, sample) - destBefore;
            int loss = before - count(source, sample);
            if (gain <= 0 || gain != loss) {
                rejected = true;
                source = null;
                return StepState.COMPLETE;
            }
            moved += gain;
            String player = ItemMovements.bag((unloading ? destination : source).getSlotIndex());
            String bag = ItemMovements.at(opener.pos, (unloading ? source : destination).getSlotIndex());
            ItemMovements.record(ItemMovements.Status.CONFIRMED,
                    unloading ? ItemMovements.Action.FETCH : ItemMovements.Action.FREE_SPACE,
                    ItemKeyAdapter.fromStack(sample), gain, unloading ? bag : player, unloading ? player : bag, name);
            if (unloading) {
                if (gain != sample.stackSize) {
                    rejected = true;
                    source = null;
                    return StepState.COMPLETE;
                }
                deliveries.add(planned);
            }
            source = null;
        }
        if (!opener.permitted()) return StepState.COMPLETE;
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        slots.storageSlots.removeIf(slot -> !ContainerSlotAdapter.isCountableStorageSlot(slot));
        List<Slot> from = unloading ? slots.storageSlots : slots.playerSlots;
        List<Slot> to = unloading ? slots.playerSlots : slots.storageSlots;
        for (var src : from) {
            var stack = src.getStack();
            if (!ore(stack) || !src.canTakeStack(mc.thePlayer)) continue;
            Slot dst = findDestination(to, stack, unloading);
            if (dst == null) {
                if (unloading) {
                    more = !deliveries.isEmpty();
                    noSpace = !more;
                    return StepState.COMPLETE;
                }
                continue;
            }
            if (unloading) {
                planned = TaskManager.get().oreDestination(mc, dst.getSlotIndex(), stack);
                if (planned == null) {
                    noStorage = true;
                    continue;
                }
            }
            sample = stack.copy();
            source = src;
            destination = dst;
            before = stack.stackSize;
            destBefore = count(dst, stack);
            int room = Math.min(dst.getSlotStackLimit(), stack.getMaxStackSize()) - destBefore;
            clicks.enqueueStorageMove(window, src, dst, Math.min(before, room));
            return StepState.CONTINUE;
        }
        return StepState.COMPLETE;
    }

    static Slot findDestination(List<Slot> slots, ItemStack stack, boolean unloading) {
        Slot empty = null;
        for (var slot : slots) {
            if (!slot.isItemValid(stack) || slot.getSlotStackLimit() <= 0) continue;
            if (unloading && (slot.getSlotIndex() < 0 || slot.getSlotIndex() >= 36)) continue;
            if (!slot.getHasStack()) {
                if ((!unloading || slot.getSlotStackLimit() >= stack.stackSize)
                        && (empty == null || unloading && empty.getSlotIndex() < 9 && slot.getSlotIndex() >= 9))
                    empty = slot;
            } else if (!unloading && count(slot, stack) > 0
                    && slot.getStack().stackSize < Math.min(slot.getSlotStackLimit(), stack.getMaxStackSize())) return slot;
        }
        return empty;
    }

    private static int count(Slot slot, ItemStack sample) {
        var stack = slot.getStack();
        return stack != null && sample.isItemEqual(stack) && ItemStack.areItemStackTagsEqual(stack, sample)
                ? stack.stackSize : 0;
    }

    @Override public StepState prepareClose(Minecraft mc, Container window, GuiClickDriver clicks) {
        if (com.gtnhrts.RtsConfig.backpacks.allows(opener.model, BackpackRules.CRAFT))
            StationRegistry.get().recordOpenStorageContainer(opener.pos, window);
        return StepState.COMPLETE;
    }
    @Override public boolean hasPendingTransfer() { return source != null; }
    @Override public InteractionResult buildSuccessResult(BlockPos3 pos) { return InteractionResult.success(pos).build(); }

    @Override public String getStatusText() {
        if (!deliveries.isEmpty() && session == null) return deliveries.peek().getStatusText();
        if (noSpace) return zhEn("请腾出一格再卸矿", "Free one slot to unload ore");
        if (rejected) return zhEn("背包未完成转移，请检查剩余矿物", "Some ore could not be moved");
        if (unloading && noStorage) return zhEn("附近没有能接收剩余矿物的仓储", "No nearby storage accepts the remaining ore");
        if (unloading && session == null && bags.isEmpty() && !more)
            return stored == 0 ? zhEn("背包里没有可卸的矿物", "No ores to unload") : zhEn("已卸下矿物 ×", "Ores stored ×") + stored;
        return (unloading ? zhEn("卸矿 · ", "Unloading · ") : zhEn("收矿 · ", "Packing ore · ")) + name;
    }
    @Override public String getFailureReason() { return failure; }
    @Override public void cancel(Minecraft mc) {
        if (session != null) session.cancel(mc);
        else if (!deliveries.isEmpty()) deliveries.peek().cancel(mc);
        if (opener != null) opener.restore(mc);
    }
}
