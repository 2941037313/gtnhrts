package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.api.Goal;
import com.rtsforeman.legacy.navigation.api.Goals;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.init.Blocks;
import net.minecraft.util.AxisAlignedBB;
import java.util.List;

/** 只跟随本株品种的种子袋。普通产物可以顺路拾取，但不为它们离开种子。 */
final class CropPickup {
    private BlockPos3 origin, destination;
    private String crop;
    private int elapsed, firstSeen, lastSeen, heldBefore;

    boolean active() { return origin != null; }
    void reset() { origin = destination = null; }

    void start(BlockPos3 pos, String cropId, int before) {
        reset();
        origin = pos;
        crop = cropId;
        heldBefore = before;
        elapsed = firstSeen = lastSeen = 0;
    }

    static boolean matches(String target, String drop, boolean bag) {
        return bag && CropsNhPlanner.cropIdMatches(target, drop);
    }

    static boolean waitForDrop(int elapsed, int lastSeen, boolean inInventory) {
        if (inInventory) return false;
        // 给实体生成和 10 tick 拾取延迟留余量。出现过目标后，再给背包同步留时间。
        return elapsed < (lastSeen == 0 ? 24 : lastSeen + 20);
    }

    void tick(Minecraft mc) {
        elapsed++;
        AxisAlignedBB box = AxisAlignedBB.getBoundingBox(origin.x-3, origin.y-1.5, origin.z-3,
                origin.x+4, origin.y+2.5, origin.z+4);
        @SuppressWarnings("unchecked")
        List<EntityItem> drops = mc.theWorld.getEntitiesWithinAABB(EntityItem.class, box);
        EntityItem nearest = null;
        double best = Double.MAX_VALUE;
        for (EntityItem entity : drops) {
            if (entity == null || entity.isDead) continue;
            var stack = entity.getEntityItem();
            boolean bag = CropsNhRegistryBridge.isSeedBag(stack);
            String id = bag ? CropsNhRegistryBridge.identifySeedCropId(stack) : null;
            if (!matches(crop,id,bag)) continue;
            double distance = entity.getDistanceSqToEntity(mc.thePlayer);
            if (distance < best) {
                best = distance;
                nearest = entity;
            }
        }
        var nav = NavigationEngine.get();
        if (nearest == null) {
            if (destination != null) {
                nav.cancel();
                destination = null;
            }
            if (!waitForDrop(elapsed,lastSeen,CropSeedBank.bags(mc,crop,null) > heldBefore)) reset();
            return;
        }
        lastSeen = elapsed;
        if (firstSeen == 0) firstSeen = elapsed;
        if (elapsed - firstSeen >= 100) {
            nav.cancel();
            reset();
            return;
        }
        BlockPos3 pos = new BlockPos3((int)Math.floor(nearest.posX),
                CropsNhPlanner.computeSeedDropStandY(nearest.posY),(int)Math.floor(nearest.posZ));
        int pursuit = elapsed - firstSeen;
        if (pos.equals(destination) && pursuit != 20 && (nav.isBusy() || pursuit % 5 != 0)) return;
        destination = pos;
        Goal goal = pursuit < 20 && mc.theWorld.getBlock(pos.x,pos.y-1,pos.z) == Blocks.farmland
                ? Goals.near(pos.x,pos.y,pos.z,1) : Goals.block(pos);
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!goal.isInGoal(feet.x,feet.y,feet.z)) nav.setGoalAndPath(goal,false,false);
        else if (nav.isBusy()) nav.cancel();
    }
}
