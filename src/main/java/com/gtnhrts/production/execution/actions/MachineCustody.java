package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.window.InventoryReturnSync;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.ItemMovements;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.StorageCacheStore;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 暂挪输入的实物线索。只在原机重新接单时核对，不恢复任务、点击或旧的槽位对象。 */
final class MachineCustody {
    private MachineCustody() {}
    private record Entry(NBTTagCompound data, ItemStack sample, MachineInputLoans owner, MachineInputLoans.Loan loan) {
        boolean mine(Minecraft mc) {
            return String.valueOf(mc.thePlayer.getUniqueID()).equals(data.getString("player"));
        }
        int baseline() { return data.getInteger("baseline"); }
        void update(int left) {
            sample.stackSize = left;
            data.setTag("sample", sample.writeToNBT(new NBTTagCompound()));
        }
    }
    private static int dimension;
    private static long inventoryRevision, slotRevision, movements;
    private static int quietTicks;
    private static boolean pendingFull;
    private static long accountedSlots;
    private static final ItemStack[] confirmed = new ItemStack[36];
    private static final List<Entry> entries = new ArrayList<>();
    private static Path file;
    private static boolean readFailed;
    private static Object world, player;

    static void clear() {
        entries.clear();
        java.util.Arrays.fill(confirmed, null);
        accountedSlots = 0;
        file = null;
        readFailed = false;
        world = player = null;
    }

    private static void bind(Minecraft mc) {
        if (world != mc.theWorld || player != mc.thePlayer || dimension != mc.thePlayer.dimension) {
            clear();
            world = mc.theWorld;
            player = mc.thePlayer;
            dimension = mc.thePlayer.dimension;
            slotRevision = inventoryRevision = 0;
            quietTicks = 0;
            pendingFull = false;
            movements = ItemMovements.spentRevision();
        }
        if (file != null || mc.mcDataDir == null || mc.thePlayer.getUniqueID() == null) return;
        String key = StorageCacheStore.resolveCurrentWorldKey(mc);
        if (key == null || key.isEmpty() || key.equals("local_default")) return;
        file = mc.mcDataDir.toPath().resolve("config/gtnhrts/recovery")
                .resolve(key + "_d" + mc.thePlayer.dimension + ".inputs");
        if (!Files.exists(file)) {
            if (!entries.isEmpty()) save();
            return;
        }
        var loaded = new ArrayList<Entry>();
        try (var in = Files.newInputStream(file)) {
            var list = CompressedStreamTools.readCompressed(in).getTagList("inputs", 10);
            for (int i = 0; i < list.tagCount(); i++) {
                var data = list.getCompoundTagAt(i);
                loaded.add(new Entry(data, ItemStack.loadItemStackFromNBT(data.getCompoundTag("sample")), null, null));
            }
            boolean merged = !entries.isEmpty();
            entries.addAll(0, loaded);
            if (merged) save();
        } catch (IOException | RuntimeException ex) {
            readFailed = true;
            TaskManager.sendChat(zhEn("无法读取暂挪物料记录，请核对背包", "Cannot read displaced inputs. Check inventory."));
        }
    }

    private static void save() {
        if (file == null || readFailed) return;
        var root = new NBTTagCompound();
        var list = new NBTTagList();
        for (var e : entries) list.appendTag(e.data);
        root.setTag("inputs", list);
        try {
            Files.createDirectories(file.getParent());
            var tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (var out = Files.newOutputStream(tmp)) { CompressedStreamTools.writeCompressed(root, out); }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            TaskManager.sendChat(zhEn("暂挪物料记录写入失败，请核对背包", "Cannot save displaced inputs. Check inventory."));
        }
    }

    static void remember(Minecraft mc, MachineInputLoans owner, MachineInputLoans.Loan loan) {
        bind(mc);
        var data = new NBTTagCompound();
        data.setString("player", String.valueOf(mc.thePlayer.getUniqueID()));
        data.setString("machine", loan.run().assignedStation.machineId);
        data.setInteger("meta", loan.run().assignedStation.metaTileId);
        data.setInteger("x", loan.pos().x);
        data.setInteger("y", loan.pos().y);
        data.setInteger("z", loan.pos().z);
        data.setInteger("slot", loan.number());
        data.setInteger("index", loan.index());
        data.setInteger("baseline", loan.baseline());
        data.setInteger("capacity", loan.capacity());
        data.setString("key", loan.key().canonicalKey());
        data.setTag("sample", loan.sample().writeToNBT(new NBTTagCompound()));
        data.setLong("time", System.currentTimeMillis());
        data.setString("facing", MachinePower.facing(loan.tile()));
        entries.add(new Entry(data, loan.sample().copy(), owner, loan));
        save();
    }

    static void returned(MachineInputLoans.Loan loan, boolean complete) {
        for (int i = 0; i < entries.size(); i++) {
            var e = entries.get(i);
            if (e.loan != loan) continue;
            int left = complete ? 0 : loan.sample().stackSize;
            int amount = e.sample.stackSize - left;
            if (amount <= 0) return;
            // 后取的同物品基线包含前一笔。前一笔先归还时也要扣掉它，不能把尾数永远压在旧基线下。
            for (int j = i + 1; j < entries.size(); j++) {
                var later = entries.get(j);
                if (later.data.getString("player").equals(e.data.getString("player"))
                        && ClickPrediction.sameKind(e.sample, later.sample))
                    later.data.setInteger("baseline", Math.max(0, later.baseline() - amount));
            }
            if (left == 0) entries.remove(i);
            else e.update(left);
            save();
            return;
        }
    }

    static boolean rebind(MachineInputLoans.Loan old, MachineInputLoans.Loan current) {
        for (var it = entries.listIterator(); it.hasNext();) {
            var e = it.next();
            if (e.loan != old) continue;
            if (current.tile().getClass() != old.tile().getClass()
                    || !MachinePower.facing(current.tile()).equals(e.data.getString("facing"))
                    || current.tile() instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity gt
                    && gt.getMetaTileID() != e.data.getInteger("meta")) return false;
            it.set(new Entry(e.data, e.sample, e.owner, current));
            return true;
        }
        return false;
    }

    static void release(MachineInputLoans owner) {
        entries.replaceAll(e -> e.owner == owner ? new Entry(e.data, e.sample, null, null) : e);
    }

    // 只用已同步的背包快照或已确认的搬运收缩旧线索。后续重新得到同类物品不会再把数量涨回来。
    static void observe(Minecraft mc) {
        bind(mc);
        if (entries.isEmpty() || mc.thePlayer.inventory.getItemStack() != null
                || com.gtnhrts.interaction.click.ClickReceipts.live().unsettled()
                || InventoryReturnSync.waiting(mc.thePlayer)) return;
        var bag = mc.thePlayer.inventoryContainer;
        long revision = InventoryReturnSync.revision(bag);
        long slots = InventoryReturnSync.slotRevision(bag);
        boolean newFull = revision != 0 && revision != inventoryRevision;
        if (newFull) {
            inventoryRevision = revision;
            pendingFull = true;
        }
        // 移格的减、增可能分帧。整包之后的增量等光标、点击和连续槽更新都安静下来再核实。
        if (slots != slotRevision || newFull) {
            slotRevision = slots;
            quietTicks = slots == 0 ? 0 : 5;
        }
        // 同刻整包之后又有移格时，也不能用移格中间态当作整包。
        boolean settled = revision != 0 && quietTicks > 0 && --quietTicks == 0;
        if (quietTicks > 0 || pendingFull && revision == 0) return;
        boolean complete = pendingFull;
        pendingFull = false;
        if (!complete && !settled && movements == ItemMovements.spentRevision()) return;
        var stacks = mc.thePlayer.inventory.mainInventory;
        var decreased = new ArrayList<ItemStack>();
        for (int i = 0; i < Math.min(stacks.length, confirmed.length); i++) {
            if (!complete && !(settled && InventoryReturnSync.changedSince(bag, i, accountedSlots))) continue;
            var prior = confirmed[i];
            if (prior != null && MachineTransfer.count(stacks[i], prior) < prior.stackSize) decreased.add(prior);
            confirmed[i] = ItemStack.copyItemStack(stacks[i]);
        }
        if (complete || settled) accountedSlots = slots;
        reconcile(mc, complete, decreased);
        movements = ItemMovements.spentRevision();
    }

    private static void reconcile(Minecraft mc, boolean complete, List<ItemStack> decreased) {
        boolean changed = false;
        for (var it = entries.iterator(); it.hasNext();) {
            var e = it.next();
            if (e.owner != null || e.sample == null || !e.mine(mc)) continue;
            if (!complete && decreased.stream().noneMatch(s -> ClickPrediction.sameKind(e.sample, s))
                    && !ItemMovements.spentSince(movements, ItemKeyAdapter.fromStack(e.sample))) continue;
            int left = MachineTransfer.carried(mc.thePlayer.inventory, e.sample) - e.baseline();
            if (left >= e.sample.stackSize) continue;
            if (left <= 0) it.remove();
            else e.update(left);
            changed = true;
        }
        if (changed) save();
    }

    private static boolean hasWholeBag(Minecraft mc) {
        var covered = new java.util.BitSet(36);
        for (Object obj : mc.thePlayer.openContainer.inventorySlots)
            if (obj instanceof net.minecraft.inventory.Slot slot && slot.inventory == mc.thePlayer.inventory
                    && slot.getSlotIndex() >= 0 && slot.getSlotIndex() < 36) covered.set(slot.getSlotIndex());
        return covered.cardinality() == 36;
    }

    static int reserved(ItemStack sample, Map<ItemKey, Integer> demand) {
        int count = 0;
        for (var pair : demand.entrySet()) {
            var key = pair.getKey();
            if (key.isFluid()) {
                var fluid = ItemKeyAdapter.getContainedFluid(sample);
                if (fluid != null && key.getFluidName().equalsIgnoreCase(fluid.getFluid().getName()))
                    return Integer.MAX_VALUE;
            } else if (ItemKeyAdapter.stackMatches(sample, key)) count += pair.getValue();
        }
        return count;
    }

    static void recover(Minecraft mc, MachineInputLoans owner, ActiveMachineRun run, TileEntity tile,
                        java.util.function.Supplier<Map<ItemKey, Integer>> demand) {
        bind(mc);
        if (entries.isEmpty() || mc.thePlayer.inventory.getItemStack() != null) return;
        var station = run.assignedStation;
        var pos = station.pos;
        if (tile == null || tile.isInvalid() || mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) != tile) return;
        if (com.gtnhrts.interaction.window.ChestWindowSync.received(mc.thePlayer.openContainer)
                && hasWholeBag(mc)) reconcile(mc, true, List.of());
        Map<ItemKey, Integer> protectedItems = null;
        boolean changed = false;
        for (var it = entries.listIterator(); it.hasNext();) {
            var e = it.next();
            var data = e.data;
            if (e.owner != null || !e.mine(mc) || pos.x != data.getInteger("x")
                    || pos.y != data.getInteger("y") || pos.z != data.getInteger("z")) continue;
            if (station.metaTileId != data.getInteger("meta") || !data.getString("machine").equals(station.machineId)) {
                if (tile instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity gt
                        && gt.getMetaTileID() == station.metaTileId && station.metaTileId > 0
                        && station.metaTileId != data.getInteger("meta")) {
                    it.remove();
                    changed = true;
                    TaskManager.sendChat(zhEn("原机已更换，不自动归还暂挪物料 ", "Machine replaced, check displaced inputs ") + pos);
                }
                continue;
            }
            if (data.hasKey("facing") && !data.getString("facing").equals(MachinePower.facing(tile))) continue;
            var sample = e.sample;
            int before = e.baseline();
            int slot = data.getInteger("slot");
            if (slot < 0 || before < 0 || sample == null || sample.stackSize <= 0) continue;
            var key = ItemKeyAdapter.fromStack(sample);
            if (key == null || !key.canonicalKey().equals(data.getString("key"))) continue;
            int capacity = data.getInteger("capacity");
            var liquid = capacity > 0 ? ItemKeyAdapter.getContainedFluid(sample) : null;
            if (capacity > 0 && (liquid == null || liquid.amount <= 0 || sample.stackSize != 1)) continue;

            // 各笔取出占用互不重叠的数量区间。背包多出的同类物品不扩张旧记录。
            int start = 0, held = owner.held(sample);
            for (var prior : entries) {
                if (!prior.mine(mc) || !ClickPrediction.sameKind(sample, prior.sample)) continue;
                if (prior.owner != null && prior.owner != owner) held += prior.sample.stackSize;
                if (prior == e) before = Math.max(before, start);
                start = Math.max(start, prior.baseline()) + prior.sample.stackSize;
            }
            if (protectedItems == null) protectedItems = demand.get();
            int carried = MachineTransfer.carried(mc.thePlayer.inventory, sample);
            if (carried - before < sample.stackSize
                    || carried - held - sample.stackSize < reserved(sample, protectedItems)) continue;
            var loan = new MachineInputLoans.Loan(run, pos, tile, slot, data.getInteger("index"), key,
                    sample.copy(), before, liquid, capacity, null);
            it.set(new Entry(data, sample, owner, loan));
            owner.resume(loan);
        }
        if (changed) save();
    }
}
