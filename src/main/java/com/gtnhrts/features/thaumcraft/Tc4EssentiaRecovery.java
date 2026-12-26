package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.AlembicSnapshot;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.features.thaumcraft.EssentiaContainers.*;

/** 注魔控制器拥有的蒸馏记录。只右键本次投料的炼金炉上方、已授权且经核对的蒸馏器。 */
public final class Tc4EssentiaRecovery {
    public enum Status { BUSY, READY, FAILED }

    private final Map<BlockPos3, AlembicSnapshot> pooled = new HashMap<>();
    private final Map<BlockPos3, TileEntity> tiles = new HashMap<>();
    private World world;
    private Object player;
    private int dimension;
    private BlockPos3 furnace;
    private int height;
    private EssentiaBatch batch;
    private Tc4EssentiaSupply supply;
    private Draw receipt;
    private int receiptTicks, walkTicks, swapTicks;
    private boolean walking;
    private String status = "";

    public String statusText() { return status; }
    public boolean hasPendingDose() { return batch != null; }
    public boolean needsContainer() { return batch == null && supply != null; }
    public boolean waitingForOrder() { return supply != null && supply.waitingForOrder(); }

    public static int findEmptyJarSlot(Minecraft mc) {
        return emptySlot(mc.thePlayer.inventory.mainInventory, JAR);
    }

    public boolean shouldKeepPooling(AlembicSnapshot a, int needed, List<AlembicSnapshot> nearby) {
        return a != null && EssentiaBatch.keepPooling(pooled.get(a.pos), a, needed, nearby);
    }

    static List<AlembicSnapshot> column(BlockPos3 base, List<AlembicSnapshot> nearby) {
        List<AlembicSnapshot> out = new ArrayList<>(5);
        for (int y = 1; y <= 5; y++) {
            BlockPos3 pos = base.up(y);
            for (AlembicSnapshot a : nearby) {
                if (pos.equals(a.pos)) {
                    out.add(a);
                    break;
                }
            }
            if (out.size() != y) break;
        }
        return out;
    }

    public boolean accepts(BlockPos3 base, List<AlembicSnapshot> nearby, Map<String, Integer> outputs) {
        return EssentiaBatch.start(column(base, nearby), outputs, Map.of(), pooled) != null;
    }

    private boolean bind(Minecraft mc) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return false;
        if (world == null) {
            world = mc.theWorld;
            player = mc.thePlayer;
            dimension = mc.thePlayer.dimension;
        }
        return world == mc.theWorld && player == mc.thePlayer && dimension == mc.thePlayer.dimension;
    }

    private boolean validTile(BlockPos3 pos, BlockPos3 feet, boolean starting) {
        if (!world.blockExists(pos.x, pos.y, pos.z)
                || !StorageAccessConfig.get().isStationPermitted(pos, feet)) return false;
        TileEntity tile = world.getTileEntity(pos.x, pos.y, pos.z);
        if (tile == null || tile.isInvalid()) return false;
        if (starting && !pooled.containsKey(pos)) tiles.put(pos, tile);
        return tiles.get(pos) == tile;
    }

    /** 在确认炉内输入槽为空之后、发出第一笔投料点击之前调用。 */
    public boolean begin(Minecraft mc, BlockPos3 base, List<AlembicSnapshot> nearby,
                         Map<String, Integer> outputs, Map<String, Integer> remainingDemand) {
        status = zhEn("炼金炉或蒸馏器已变化，未投料", "Furnace or alembics changed before loading");
        if (!bind(mc) || batch != null || supply != null || base == null) return false;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!validTile(base, feet, true)) return false;
        var f = ThaumcraftMagicBridge.readAlchemyFurnace(world, base);
        if (f == null || f.bufferedVis != 0) return false;
        List<AlembicSnapshot> receivers = column(base, nearby);
        for (AlembicSnapshot a : receivers) {
            if (!validTile(a.pos, feet, true)
                    || !EssentiaBatch.sameStock(a, ThaumcraftMagicBridge.readAlembic(world, a.pos))) return false;
        }
        // 玩家授权的列表可能只覆盖半截蒸馏柱。炼金炉仍会自动向上送，不能把那部分算成本次可用。
        if (receivers.size() < 5 && ThaumcraftMagicBridge.readAlembic(world, base.up(receivers.size() + 1)) != null)
            return false;
        batch = EssentiaBatch.start(receivers, outputs, remainingDemand, pooled);
        if (batch == null) {
            status = zhEn("蒸馏器已有同种存量或没有接收空间，未投料", "No free receiver without mixing existing essentia");
            return false;
        }
        for (AlembicSnapshot a : nearby) {
            if (EssentiaBatch.sameStock(pooled.get(a.pos), a) && validTile(a.pos, feet, false)) batch.includeEarlier(a);
        }
        furnace = base;
        height = receivers.size();
        status = zhEn("正在蒸馏源质", "Distilling essentia");
        return true;
    }

    public Status ensureJar(Minecraft mc) {
        if (!bind(mc) || batch != null) return changed();
        if (supply == null) {
            if (findEmptyJarSlot(mc) >= 0) return Status.READY;
            supply = new Tc4EssentiaSupply(JAR, 1, false);
        }
        return tickSupply(mc);
    }

    private Status tickSupply(Minecraft mc) {
        Status result = supply.tick(mc);
        status = supply.statusText();
        if (result == Status.READY) supply = null;
        return result;
    }

    private Status changed() {
        return fail(zhEn("世界、设备或权限已变化，停止回收", "World, station or permission changed during recovery"));
    }

    private Status fail(String reason) {
        status = reason;
        return Status.FAILED;
    }

    public Status tick(Minecraft mc) {
        if (batch == null || !bind(mc)) return changed();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!validTile(furnace, feet, false)) return changed();
        var f = ThaumcraftMagicBridge.readAlchemyFurnace(world, furnace);
        if (f == null) return changed();
        List<AlembicSnapshot> now = new ArrayList<>(height);
        AlembicSnapshot source = null;
        for (BlockPos3 p : batch.positions()) {
            if (!validTile(p, feet, false)) return changed();
            AlembicSnapshot a = ThaumcraftMagicBridge.readAlembic(world, p);
            if (a == null) return changed();
            now.add(a);
            if (receipt != null && receipt.source.pos.equals(p)) source = a;
        }
        if (height < 5 && ThaumcraftMagicBridge.readAlembic(world, furnace.up(height + 1)) != null) return changed();
        if (supply != null) return tickSupply(mc) == Status.FAILED ? Status.FAILED : Status.BUSY;
        if (receipt != null) {
            if (source == null) return changed();
            if (++receiptTicks > 100)
                return fail(zhEn("装瓶未确认，请检查蒸馏器和背包", "Check alembic and inventory after unconfirmed extraction"));
            if (receiptTicks < 8 || !receipt.confirmed(mc.thePlayer.inventory.mainInventory, source)) return Status.BUSY;
            batch.drawn(receipt.source, receipt.amount);
            receipt = null;
        }
        if (!batch.observe(now))
            return fail(zhEn("蒸馏器存量与本次投料不符，保留现场", "Alembic contents differ from this dose"));
        if (batch.finished(f.bufferedVis)) {
            batch.savePool(pooled);
            batch = null;
            tiles.keySet().retainAll(pooled.keySet());
            status = zhEn("已核对本次蒸馏产出", "Distillation accounted for");
            return Status.READY;
        }
        AlembicSnapshot draw = batch.nextDraw(f.bufferedVis);
        if (draw != null) return collect(mc, draw);
        if (batch.timedOut())
            return fail(zhEn("蒸馏长时间无进展，请检查燃料、管道和蒸馏器", "Distillation stalled. Check fuel, pipes and alembics"));
        status = zhEn("等待炼金炉排出本次源质", "Waiting for the furnace to transfer this dose");
        return Status.BUSY;
    }

    private Status collect(Minecraft mc, AlembicSnapshot a) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        boolean main = batch.needsJar(a.aspectTag);
        Vessel vessel = choose(inv, a.aspectTag, a.amount, main);
        boolean usePhials = fitsPhials(a.amount, main);
        int jars = usePhials ? count(inv, JAR) : 0;
        boolean reserved = usePhials && vessel != null && !vessel.phial() && vessel.contents() == 0
                && batch.reserveForMatrix(jars);
        if (vessel == null || reserved) {
            cancelWalk();
            supply = new Tc4EssentiaSupply(usePhials ? PHIAL : JAR, usePhials ? a.amount / PHIAL_CAPACITY : 1,
                    usePhials, reserved ? jars : 0);
            return Status.BUSY;
        }
        if (!hasRoom(inv, vessel, a.aspectTag))
            return fail(zhEn("请腾出一格存放回收的源质", "Free one inventory slot for recovered essentia"));
        status = zhEn("正在收取源质 ", "Collecting essentia ") + a.aspectTag + " ×" + vessel.transfer(a.amount);
        if (++walkTicks > 600)
            return fail(zhEn("无法操作蒸馏器 ", "Cannot reach or interact with alembic ") + a.pos);
        if (mc.thePlayer.inventory.getItemStack() != null || HeadlessContainerHelper.isServerContainerOpen(mc)
                || mc.thePlayer.isSneaking()) return Status.BUSY;
        var hit = InputOverrideHandler.findReachableBlockHit(mc, a.pos);
        if (hit == null) {
            if (!walking || !NavigationEngine.get().isBusy()) {
                var stand = InputOverrideHandler.findBestLineOfSightStandPos(mc, a.pos);
                NavigationEngine.get().setGoalAndPath(stand == null ? Goals.near(a.pos.x, a.pos.y, a.pos.z, 2)
                        : Goals.block(stand));
                walking = true;
            }
            return Status.BUSY;
        }
        cancelWalk();
        if (swapTicks > 0) {
            swapTicks--;
            return Status.BUSY;
        }
        if (vessel.slot() >= 9) {
            int hotbar = 8;
            for (int i = 0; i < 9; i++) if (inv[i] == null) { hotbar = i; break; }
            HeadlessContainerHelper.swapMainInventoryToHotbar(mc, vessel.slot(), hotbar, false);
            swapTicks = 4;
            return Status.BUSY;
        }
        mc.thePlayer.inventory.currentItem = vessel.slot();
        mc.playerController.updateController();
        receipt = Draw.before(a, vessel, inv);
        receiptTicks = walkTicks = 0;
        // 空安瓿的 onItemUseFirst 在客户端返回 false。以之后的物品和方块变化为准，不能重发。
        InputOverrideHandler.rightClickBlockWithSneak(mc, inv[vessel.slot()], hit, false);
        return Status.BUSY;
    }

    record Draw(AlembicSnapshot source, Vessel vessel, int amount, int unitsBefore, int emptyBefore) {
        static Draw before(AlembicSnapshot a, Vessel v, ItemStack[] inv) {
            return new Draw(a, v, v.transfer(a.amount), countUnits(inv, a.aspectTag, v.phial()),
                    count(inv, v.phial() ? PHIAL : JAR));
        }

        boolean confirmed(ItemStack[] inv, AlembicSnapshot now) {
            return confirmed(countUnits(inv, source.aspectTag, vessel.phial()),
                    count(inv, vessel.phial() ? PHIAL : JAR), now);
        }

        boolean confirmed(int units, int empty, AlembicSnapshot now) {
            return source.pos.equals(now.pos) && (now.amount < source.amount || !source.aspectTag.equals(now.aspectTag))
                    && units - unitsBefore == amount && emptyBefore - empty == (vessel.contents() > 0 ? 0 : 1);
        }
    }

    private void cancelWalk() {
        if (walking) NavigationEngine.get().cancel();
        walking = false;
    }

    public void pause(Minecraft mc) {
        cancelWalk();
        walkTicks = swapTicks = 0;
        if (supply != null) supply.pause(mc);
    }

    public void reset(Minecraft mc) {
        pause(mc);
        if (supply != null) supply.cancel(mc);
        supply = null;
        batch = null;
        receipt = null;
        pooled.clear();
        tiles.clear();
        player = null;
        world = null;
        furnace = null;
        status = "";
    }
}
