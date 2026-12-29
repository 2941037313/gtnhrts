package com.rtsforeman.navigation;

import com.rtsforeman.legacy.navigation.api.Goal;
import com.rtsforeman.legacy.workflow.WorkflowGate;
import net.minecraft.client.Minecraft;

/**
 * Client-thread ownership of the single path executor. Preserve the task's intent, never its
 * old waypoints. A second click replaces only the player request. The workflow mode is unchanged.
 */
public final class ForemanNavigation {
    public record Request(Goal goal, boolean breakBlocks, boolean placeBlocks, boolean takeoff) {}

    private Request suspended;
    private net.minecraft.world.World world;
    private net.minecraft.client.entity.EntityPlayerSP player;
    private boolean commanding;

    public boolean playerControl() {
        return world != null;
    }

    public boolean mayResume() {
        return suspended == null || WorkflowGate.get().allowsAfterRelease(System.currentTimeMillis());
    }

    public boolean commanding() {
        return commanding;
    }

    public boolean sameSession(Minecraft mc) {
        return mc.theWorld == world && mc.thePlayer == player && player != null && !mc.thePlayer.isDead
                && mc.thePlayer.getHealth() > 0;
    }

    public void takeControl(Minecraft mc, Request task) {
        if (!playerControl()) {
            suspended = task;
            world = mc.theWorld;
            player = mc.thePlayer;
            WorkflowGate.get().setPlayerControl(true);
        }
        commanding = true;
    }

    public void finishCommand() {
        commanding = false;
    }

    /** Keep dispatch frozen while the player is moving or using the machine they just opened. */
    public Request release() {
        Request task = suspended;
        suspended = null;
        world = null;
        player = null;
        commanding = false;
        WorkflowGate.get().setPlayerControl(false);
        return task;
    }
}
