package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.api.Goals;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.client.Minecraft;

import java.util.List;

/** CropsNH 会对触碰部分植株的非潜行玩家造成伤害。拾取期间潜行，收工前先走到空地。 */
final class CropFooting {
    private BlockPos3 exit;
    private boolean contact;
    private boolean nearby, moving;
    private int steps;
    private int settling;

    static boolean alive(Minecraft mc) {
        return mc != null && mc.theWorld != null && mc.thePlayer != null
                && !mc.thePlayer.isDead && mc.thePlayer.getHealth() > 0
                && !(mc.currentScreen instanceof net.minecraft.client.gui.GuiGameOver);
    }

    String status() {
        return exit == null && settling == 0 ? "脚下作物有刺，正在潜行，请在旁边留出安全空地" : "正在潜行离开带刺作物";
    }

    void inspect(Minecraft mc, List<CropsFarmZone> fields) {
        nearby = contact = false;
        var player = mc.thePlayer;
        moving = Math.abs(player.motionX) + Math.abs(player.motionZ) > 0.02D;
        // 仅离开碰撞箱边缘就松开潜行，服务器可能还在处理上一个位置。
        var bounds = player.boundingBox.expand(0.15,0,0.15);
        for (CropsFarmZone field : fields) {
            if (player.posX < field.minX-2 || player.posX > field.maxX+3
                    || player.posZ < field.minZ-2 || player.posZ > field.maxZ+3
                    || Math.abs(player.posY-field.y) > 2) continue;
            if (player.isSprinting()) player.setSprinting(false);
            int x = (int) Math.floor(player.posX), z = (int) Math.floor(player.posZ);
            for (int a = x-1; a <= x+1; a++) for (int b = z-1; b <= z+1; b++) {
                if (!mc.theWorld.blockExists(a,field.y,b)
                        || !CropsNhRegistryBridge.hurtsOnContact(mc.theWorld.getTileEntity(a,field.y,b))) continue;
                nearby = true;
                if (bounds.intersectsWith(net.minecraft.util.AxisAlignedBB.getBoundingBox(
                        a,field.y,b,a+1,field.y+1,b+1))) contact = true;
            }
        }
    }

    static boolean needsSneak(boolean contact, boolean nearby, boolean walking, boolean leaving) {
        return contact || leaving || (nearby && walking);
    }

    void protect() {
        // 到达安全站位后释放自动潜行，否则隔壁的带刺作物会让透镜和双层架永远等待松键。
        var nav = NavigationEngine.get();
        nav.input().setCarefulWalk(needsSneak(contact,nearby,moving || nav.isBusy(),exit != null || settling > 0));
    }

    /** 只走到同高度的空地，不拆方块，不改田。路径终点所在格已到达时仍要核对玩家碰撞箱。 */
    boolean leave(Minecraft mc, boolean ready) {
        var nav = NavigationEngine.get();
        if (!contact) {
            if (exit != null) {
                nav.cancel();
                exit = null;
                settling = 5;
            }
            steps = 0;
            if (settling == 0) return false;
            settling--;
            return true;
        }
        settling = 0;
        if (!ready && exit == null) return false;
        if (exit != null && nav.isBusy() && ++steps < 100) return true;
        if (exit == null && steps > 0) {
            steps--;
            return true;
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        BlockPos3 old = exit;
        exit = null;
        int best = Integer.MAX_VALUE;
        for (int dx = -3; dx <= 3; dx++) for (int dz = -3; dz <= 3; dz++) {
            int dist = dx*dx + dz*dz;
            if (dist == 0 || dist >= best) continue;
            BlockPos3 p = feet.offset(dx,0,dz);
            if (p.equals(old) || !InputOverrideHandler.isStandableTile(mc.theWorld,p.x,p.y,p.z)
                    || !mc.theWorld.isAirBlock(p.x,p.y,p.z)) continue;
            best = dist;
            exit = p;
        }
        nav.cancel();
        steps = exit == null ? 20 : 0;
        if (exit != null) nav.setGoalAndPath(Goals.block(exit),false,false);
        return true;
    }
}
