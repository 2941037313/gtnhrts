package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 订单内的实物保管。只在双端守恒后登记，按取出逆序归还，失败的实物仍受保护。 */
public final class MachineInputLoans {
    record Loan(ActiveMachineRun run, BlockPos3 pos, TileEntity tile, int number, int index,
                ItemKey key, ItemStack sample, int baseline, FluidStack liquid, int capacity,
                Consumer<ItemStack> returnCarrier) {
        boolean original(TileEntity current, Slot slot) {
            return tile == current && slot != null && slot.slotNumber == number && slot.getSlotIndex() == index;
        }

        boolean fits(Slot slot, int amount) {
            var existing = slot.getStack();
            return slot.isItemValid(sample) && (existing == null || ClickPrediction.sameKind(existing, sample))
                    && amount <= Math.min(slot.getSlotStackLimit(), sample.getMaxStackSize())
                    - (existing == null ? 0 : existing.stackSize);
        }
    }

    // 仓库借出的容器在抽液前、归还前都不能被其他工序领走。
    private record Carrier(ItemStack sample, Consumer<ItemStack> update) {}
    private final List<Loan> pending = new ArrayList<>();
    private final List<ItemStack> retained = new ArrayList<>();
    private final List<Carrier> borrowed = new ArrayList<>();

    public void borrow(ItemStack sample, Consumer<ItemStack> update) {
        var one = sample.copy();
        one.stackSize = 1;
        borrowed.add(new Carrier(one, update));
    }

    public boolean awaitingFill(ItemStack stack) {
        return borrowed.stream().anyMatch(item -> ClickPrediction.sameKind(item.sample, stack));
    }

    void take(ActiveMachineRun run, TileEntity machine, MachineTransfer.Solid move, int amount) {
        var copy = move.sample.copy();
        copy.stackSize = amount;
        pending.add(new Loan(run, run.assignedStation.pos, machine, move.machineSlot, move.index, move.key,
                copy, move.playerBefore, null, 0, null));
    }

    void drain(ActiveMachineRun run, TileEntity machine, MachineTransfer.Fluid move, int amount, int baseline) {
        var filled = move.result.copy();
        var content = ItemKeyAdapter.getContainedFluid(filled);
        if (content == null || !content.isFluidEqual(move.fluid) || content.amount - move.sourceMb != amount)
            throw new ClickReceipts.Hold("暂存容器装量与抽出量不符");
        Carrier carrier = borrowed.stream().filter(c -> ClickPrediction.sameKind(c.sample, move.source))
                .findFirst().orElse(null);
        Consumer<ItemStack> update = carrier == null ? null : carrier.update;
        if (carrier != null) borrowed.remove(carrier);
        if (move.sourceMb > 0) {
            // 原本已有同液的容器只续装，不向机器回倒。
            retained.add(filled);
            if (update != null) update.accept(filled);
        } else {
            if (update != null) update.accept(null); // 倒回原机前冻结原空罐的归仓回执
            pending.add(new Loan(run, run.assignedStation.pos, machine, move.tankIndex, -1,
                    ItemKeyAdapter.fromStack(filled), filled, baseline, content.copy(), move.tankCapacity, update));
        }
    }

    void returnedContainer(ItemStack empty) {
        var loan = latest();
        retained.add(empty.copy());
        if (loan.returnCarrier != null) loan.returnCarrier.accept(empty);
    }

    private void each(Consumer<ItemStack> visit) {
        pending.forEach(item -> visit.accept(item.sample));
        retained.forEach(visit);
        borrowed.forEach(item -> visit.accept(item.sample));
    }

    void resume(Loan loan) { pending.add(loan); }

    boolean rebind(TileEntity tile) {
        var old = latest();
        if (tile == null || tile.isInvalid()) return false;
        if (old.tile == tile) return true;
        var replacement = new Loan(old.run, old.pos, tile, old.number, old.index, old.key,
                old.sample, old.baseline, old.liquid, old.capacity, old.returnCarrier);
        if (!MachineCustody.rebind(old, replacement)) return false;
        pending.set(pending.size() - 1, replacement);
        return true;
    }

    public static void observeInventory(net.minecraft.client.Minecraft mc) { MachineCustody.observe(mc); }
    public void releaseForNextOrder() { MachineCustody.release(this); }

    public boolean active() { return pending() || !retained.isEmpty() || !borrowed.isEmpty(); }
    public boolean pending() { return !pending.isEmpty(); }
    Loan latest() { return pending.get(pending.size() - 1); }
    public BlockPos3 destination() { return latest().pos; }
    public MachineProcessAction restore() {
        return new MachineProcessAction(latest().run, MachineProcessAction.Mode.RESTORE_INPUT, false, Map.of());
    }

    public void finish(boolean restored, String reason) {
        var loan = pending.remove(pending.size() - 1);
        // 实际扣账只在双端回执中完成。失败的尾数本单保护到结束，下次接触原机再核对。
        if (restored) return;
        retained.add(loan.sample);
        String what = loan.liquid == null ? loan.key.displayName + " ×" + loan.sample.stackSize
                : loan.liquid.getFluid().getName() + " " + loan.liquid.amount + " mB";
        TaskManager.sendChat(zhEn("未能放回原输入槽，暂留背包，请核对 · ", "Input not restored, check inventory · ")
                + what + " @" + loan.pos + " · " + reason);
    }

    public void protect(Set<ItemKey> keep) { each(stack -> keep.add(ItemKeyAdapter.fromStack(stack))); }

    public int held(ItemStack stack) {
        if (stack == null || !active()) return 0;
        int count = 0;
        for (var item : pending) if (ClickPrediction.sameKind(item.sample, stack)) count += item.sample.stackSize;
        for (var item : retained) if (ClickPrediction.sameKind(item, stack)) count += item.stackSize;
        for (var item : borrowed) if (ClickPrediction.sameKind(item.sample, stack)) count++;
        return count;
    }

    public boolean protects(ItemStack stack) { return held(stack) > 0; }

    public boolean protectsFluid(String name) {
        if (name == null || !active()) return false;
        for (var loan : pending) if (contains(loan.sample, name)) return true;
        for (var item : retained) if (contains(item, name)) return true;
        for (var item : borrowed) if (contains(item.sample, name)) return true;
        return false;
    }

    private static boolean contains(ItemStack stack, String name) {
        var content = ItemKeyAdapter.getContainedFluid(stack);
        return content != null && content.getFluid() != null && name.equalsIgnoreCase(content.getFluid().getName());
    }

    public void subtract(Map<ItemKey, Integer> stock) {
        if (!active()) return;
        Map<ItemKey, Integer> locked = new java.util.LinkedHashMap<>();
        each(stack -> StationRegistry.addStackAndContainedFluid(locked, stack, stack.stackSize));
        locked.forEach((key, count) -> stock.computeIfPresent(key, (k, n) -> n > count ? n - count : null));
    }
}
