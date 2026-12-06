package com.gtnhrts.api.ui;

import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.recipe.ItemKey;
import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import net.minecraft.client.Minecraft;
import net.minecraft.util.MovingObjectPosition;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.List;

/**
 * Complete UI API for player coordinates, raycasted target block, Baritone navigation,
 * wrench pipe/machine connections, item-on-block interactions, and RTS camera toggle.
 */
public final class WorldNavUiApi {
    private static final WorldNavUiApi INSTANCE = new WorldNavUiApi();

    private WorldNavUiApi() {}

    public static WorldNavUiApi get() {
        return INSTANCE;
    }

    public boolean isInWorld() {
        Minecraft mc = Minecraft.getMinecraft();
        return mc != null && mc.thePlayer != null && mc.theWorld != null;
    }

    public BlockPos3 getPlayerFeet() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return null;
        return InputOverrideHandler.getPlayerFeet(mc.thePlayer);
    }

    /** Returns the block coordinate currently targeted by the player's crosshair, or {@code null}. */
    public BlockPos3 getLookedBlockPos() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.objectMouseOver == null) return null;
        if (mc.objectMouseOver.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) return null;
        return new BlockPos3(mc.objectMouseOver.blockX, mc.objectMouseOver.blockY, mc.objectMouseOver.blockZ);
    }

    public int getCurrentDimensionId() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.theWorld.provider == null) return 0;
        return mc.theWorld.provider.dimensionId;
    }

    public UiActionResult walkTo(BlockPos3 pos, int range) {
        if (!isInWorld()) return UiActionResult.notInWorld();
        if (pos == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("目标坐标不能为空。", "Target coordinates cannot be null."));
        int r = Math.max(0, Math.min(8, range));
        TaskManager.get().stopAll(false);
        if (r == 0) {
            BaritoneEngine.get().setGoalAndPath(Goals.block(pos));
        } else {
            BaritoneEngine.get().setGoalAndPath(Goals.near(pos.x, pos.y, pos.z, r));
        }
        return UiActionResult.ok(RtsI18n.zhEn("正在寻路前往 ", "Pathing to ") + pos);
    }

    public UiActionResult wrenchConnect(BlockPos3 pos, List<ForgeDirection> sides) {
        if (!isInWorld()) return UiActionResult.notInWorld();
        if (pos == null || sides == null || sides.isEmpty()) {
            return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("坐标与连接方向不能为空。", "Coordinates and sides cannot be empty."));
        }
        boolean ok = TaskManager.get().startWrenchConnect(pos, sides);
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已启动扳手连接 @", "Started wrench connection @") + pos)
                : UiActionResult.fail("WRENCH_FAILED", TaskManager.get().getLastNotice());
    }

    public UiActionResult useItemOnBlock(BlockPos3 pos, ItemKey itemKey, int times, ForgeDirection side) {
        if (!isInWorld()) return UiActionResult.notInWorld();
        if (pos == null || itemKey == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("坐标与物品不能为空。", "Coordinates and item cannot be null."));
        int count = Math.max(1, Math.min(256, times));
        ForgeDirection s = side != null ? side : ForgeDirection.UP;
        boolean ok = TaskManager.get().startUseItemOnBlock(pos, itemKey, count, s);
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已启动使用物品: ", "Started using item: ") + itemKey.displayName + " @" + pos)
                : UiActionResult.fail("USE_FAILED", TaskManager.get().getLastNotice());
    }

    public boolean isRtsCameraEnabled() {
        try {
            return ClientRtsController.get().isEnabled();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public void toggleRtsCamera() {
        try {
            ClientRtsController ctrl = ClientRtsController.get();
            ctrl.toggleLocalCamera(ctrl.isStartCameraAtPlayerHead());
        } catch (Throwable ignored) {}
    }
}
