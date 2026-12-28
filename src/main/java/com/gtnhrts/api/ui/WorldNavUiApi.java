package com.gtnhrts.api.ui;

import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.util.MovingObjectPosition;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.List;

/**
 * 涵盖玩家坐标查询、射线检测目标方块、坐标导航、
 * 扳手管道/机器连接、手持物品对方块交互以及 RTS 视角切换的完整 UI API。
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

    /** 返回玩家准星当前指向的方块坐标；若未指向方块则返回 {@code null}。 */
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
        TaskManager.get().walkTo(pos, r);
        return UiActionResult.ok(RtsI18n.zhEn("正在寻路前往 ", "Pathing to ") + pos);
    }

    public UiActionResult walkToGround(int x, int z, int range) {
        if (!isInWorld()) return UiActionResult.notInWorld();
        TaskManager.get().walkToGround(x, z, Math.max(0, Math.min(8, range)));
        return UiActionResult.ok(RtsI18n.zhEnf("正在前往 (%d, %d) 附近的安全地面",
                "Heading to safe ground near (%d, %d)", x, z));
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
