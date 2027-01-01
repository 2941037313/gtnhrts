package com.gtnhrts.features.crops;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState;
import com.gtnhrts.mixin.early.MixinPlayerControllerMP;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.navigation.control.NavigationInputBridge;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
import net.minecraft.client.Minecraft;
import net.minecraft.tileentity.TileEntity;

import java.util.ArrayList;
import java.util.List;

/** 优先治疗。无药时只清理有备用种或健康同种植株的病架。 */
final class CropCleanup {
    enum Result { CLEAR, WORKING, REPLAN, PAUSE }

    private BlockPos3 target;
    private TileEntity original;
    private int ticks, settle, nextScan, cureWait;
    private boolean started, dirty;
    // 复用病株巡田时已读取的整片选区。除草和收种走普通园艺铲交互，不走拆病架流程。
    final List<CropPlotState> fieldWork = new ArrayList<>();
    String status = "";

    static boolean infected(CropPlotState plot) {
        return plot != null && plot.sick && !plot.weed && !plot.isEmpty();
    }

    boolean busy() { return target != null || dirty; }

    private void release(Minecraft mc) {
        if (started) {
            NavigationInputBridge.setBreakingBlock(false);
            if (mc != null && mc.playerController != null) mc.playerController.resetBlockRemoving();
        }
        started = false;
        original = null;
        target = null;
        ticks = cureWait = 0;
    }

    void cancel(Minecraft mc) {
        release(mc);
        dirty = false;
    }

    Result tick(Minecraft mc, List<CropsFarmZone> fields, String bulkTarget) {
        if (settle > 0) {
            settle--;
            return Result.WORKING;
        }
        if (target == null) {
            if (!dirty && --nextScan > 0) return Result.CLEAR;
            nextScan = 10;
            fieldWork.clear();
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            double nearest = Double.MAX_VALUE;
            for (var field : fields) {
                if (!mc.theWorld.checkChunksExist(field.minX,field.y,field.minZ,field.maxX,field.y,field.maxZ)) continue;
                for (var p : CropsNhAutoController.scanFarmPlotsInZone(mc.theWorld,field)) {
                    if (CropSites.canTend(p,bulkTarget)) fieldWork.add(p);
                    if (!infected(p) || p.pos.distSq(feet) >= nearest) continue;
                    target = p.pos;
                    nearest = p.pos.distSq(feet);
                }
            }
            if (target == null) {
                if (!dirty) return Result.CLEAR;
                dirty = false;
                status = "病架已清完，重新扫描并排田";
                GtnhRtsMod.LOG.info("[CropsNH] Infected sticks cleared, replanning selected fields");
                return Result.REPLAN;
            }
            NavigationEngine.get().cancel();
            original = mc.theWorld.getTileEntity(target.x,target.y,target.z);
            status = "清理生病作物架 @" + target;
        }

        var pos = target;
        if (!mc.theWorld.blockExists(pos.x,pos.y,pos.z) || PassiveBlacklistStore.get().isBlacklisted(pos)
                || fields.stream().noneMatch(f -> f.containsCropPos(pos))) {
            status = "病架不可操作，已暂停 @" + pos;
            return Result.PAUSE;
        }
        TileEntity tile = mc.theWorld.getTileEntity(pos.x,pos.y,pos.z);
        CropPlotState live = CropsNhRegistryBridge.readPlotState(pos,tile);
        // 首次左击可能只拔掉了病株。只允许继续拆原来的空架，换了方块或长出健康植株立即停手。
        if (tile != original || live == null || (!infected(live)
                && !(started && live.isEmpty() && !live.weed && !live.crossCrop))) {
            release(mc);
            settle = 8;
            dirty = true;
            return Result.WORKING;
        }
        if (cureWait > 0) {
            if (--cureWait > 0) return Result.WORKING;
            status = "治疗后仍未恢复，已保留病株 @" + pos + "，请检查权限或治疗剂";
            return Result.PAUSE;
        }
        if (++ticks > 240) {
            status = "无法清理病架，已暂停。请检查干燥通道和权限 @" + pos;
            return Result.PAUSE;
        }
        var aim = InputOverrideHandler.findReachableBlockHit(mc,pos);
        if (aim == null) {
            CropsNhAutoController.pathToReachablePlotStand(mc,pos,false);
            return Result.WORKING;
        }
        if (!started) {
            NavigationEngine.get().cancel();
            if (mc.thePlayer.isSneaking()) {
                status = "等待松开潜行，再处理病株 @" + pos;
                return Result.WORKING;
            }
            var inventory = mc.thePlayer.inventory.mainInventory;
            for (int i = 0; i < inventory.length; i++) {
                if (!CropsNhRegistryBridge.isPlantCure(inventory[i])) continue;
                status = "治疗病株 @" + pos;
                if (i >= 9) {
                    if (!HeadlessContainerHelper.swapMainInventoryToHotbar(mc,i,4)) {
                        status = "请把植物治疗剂移到快捷栏，再恢复育种";
                        return Result.PAUSE;
                    }
                    settle = 4;
                    return Result.WORKING;
                }
                mc.thePlayer.inventory.currentItem = i;
                mc.playerController.updateController();
                if (!CropsNhRegistryBridge.isPlantCure(mc.thePlayer.getHeldItem())
                        || !NavigationEngine.get().input().rightClickBlockNow(mc,aim)) {
                    status = "无法使用植物治疗剂，已保留病株 @" + pos;
                    return Result.PAUSE;
                }
                cureWait = 40;
                return Result.WORKING;
            }
            for (var field : fields) {
                if (field.containsCropPos(pos) && CropSeedBank.lastPlant(mc,
                        CropsNhAutoController.scanFarmPlotsInZone(mc.theWorld,field), live)) {
                    status = "保留生病的独苗 " + CropsNhRegistryBridge.cropName(live.cropId)
                            + " @" + pos + "，请带上植物治疗剂或同种种子袋再继续";
                    return Result.PAUSE;
                }
            }
            // 只使用单格园艺铲或非破坏类物品，避开范围工具。
            int spade = CropsNhAutoController.findSpadeHotbarSlot(mc,true);
            if (spade == -2) return Result.WORKING;
            if (spade == -3) {
                status = "请把园艺铲移到快捷栏，再恢复育种";
                return Result.PAUSE;
            }
            if (spade >= 0) {
                mc.thePlayer.inventory.currentItem = spade;
                mc.playerController.updateController();
            } else CropsNhAutoController.selectSafeCropClearHotbarSlot(mc);
            if (CropsNhAutoController.isCropStickBreaker(mc.thePlayer.getHeldItem())
                    && !CropsNhRegistryBridge.isSpade(mc.thePlayer.getHeldItem())) {
                status = "请留一个空快捷栏格，再清理病架 @" + pos;
                return Result.PAUSE;
            }
            started = true;
            GtnhRtsMod.LOG.info("[CropsNH] Removing infected {} @{}",live.cropId,pos);
        } else {
            if (CropsNhAutoController.isCropStickBreaker(mc.thePlayer.getHeldItem())
                    && !CropsNhRegistryBridge.isSpade(mc.thePlayer.getHeldItem())) {
                status = "清理病架时手持工具变化，已暂停";
                return Result.PAUSE;
            }
        }
        // 和单方块拆除一致，避免在 GUI 或失焦状态下每帧重置挖掘进度。
        NavigationInputBridge.setBreakingBlock(true);
        var controller = (MixinPlayerControllerMP) mc.playerController;
        controller.gtnhrts$syncCurrentPlayItem();
        if (!controller.gtnhrts$isHittingBlock()) {
            CropsNhAutoController.syncLookAndClickBlock(mc,NavigationEngine.get().input(),aim);
        } else {
            mc.playerController.onPlayerDamageBlock(pos.x,pos.y,pos.z,aim.hit.sideHit);
            mc.thePlayer.swingItem();
        }
        return Result.WORKING;
    }
}
