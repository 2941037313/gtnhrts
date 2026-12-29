package com.rtsforeman.selftest;

import com.google.gson.JsonObject;
import com.rtsforeman.camera.AutoWalkController;
import com.rtsforeman.camera.CameraInputRouter;
import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.craftorder.CraftOrderService;
import com.rtsforeman.legacy.craftorder.CraftOrderStore;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.navigation.control.NavigationInputBridge;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.workflow.WorkflowGate;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiCrafting;
import net.minecraft.init.Blocks;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;

/** Opt-in, specific to the creative flat save with a workbench at (328,4,241). */
final class NavigationScenario {
    interface Result { void record(String id, String status, String detail); }
    interface Shot { void save(Minecraft mc, String id, String name); }
    private final Result results;
    private final Shot shot;
    private enum Step { START, STAGE, WALL, WALK, FLIGHT, EXIT_GUI, RETURN, ORDER, TAKEOVER, RESUME, STOP }
    private Step step = Step.START;
    private int ticks;
    private int idleTicks;
    private boolean originalTakeoff, running, detour, airborne, captured, resumed;
    private volatile World serverWorld;
    private volatile boolean addWall, removeWall, installed;
    private String orderId;
    private boolean onWall, diagonal, direct, groundJump, groundSneak, climbed, shotTaken;
    private double startX, startZ, maxDeviation;
    private int alignedTicks, movingTicks;
    private float cameraYaw;

    NavigationScenario(Result results, Shot shot) {
        this.results = results;
        this.shot = shot;
    }

    void serverTick() {
        World world = serverWorld;
        if (world == null) return;
        if (addWall) {
            addWall = false;
            for (int y = 4; y <= 6; y++) for (int z = 238; z <= 242; z++)
                if (world.getBlock(303,y,z) != Blocks.air) return;
            for (int y = 4; y <= 6; y++) for (int z = 238; z <= 242; z++)
                world.setBlock(303,y,z,Blocks.glass);
            installed = true;
        }
        if (removeWall) {
            if (installed) {
                for (int y = 4; y <= 6; y++) for (int z = 238; z <= 242; z++)
                    if (world.getBlock(303,y,z) == Blocks.glass) world.setBlockToAir(303,y,z);
            }
            installed = false;
            serverWorld = null;
        }
    }

    private void next(Step s) {
        step = s;
        ticks = 0;
        com.rtsforeman.RtsForeman.LOG.info("[SELFTEST] navigation {}", s);
    }

    private void click(Minecraft mc, int x, int y, int z) {
        if (!CameraInputRouter.commandBlock(mc, new MovingObjectPosition(x,y,z,1,
                Vec3.createVectorHelper(x + 0.5, y + 1.0, z + 0.5), true)))
            throw new IllegalStateException("cursor command rejected");
    }

    private void check(String id, boolean pass, String detail) {
        results.record("nav." + id, pass ? "PASS" : "FAIL", detail);
    }

    private boolean fail(String detail) {
        check("scenario", false, step + " " + detail);
        return true;
    }

    boolean tick(Minecraft mc, String run) {
        if (mc.thePlayer == null || mc.theWorld == null || mc.thePlayer.dimension != 0
                || !mc.thePlayer.capabilities.isCreativeMode || mc.getIntegratedServer() == null
                || !"新的世界 (1)".equals(mc.getIntegratedServer().getFolderName())) return fail("wrong world");
        // A detached launch may enter the world behind Minecraft's own pause screen.
        // Only dismiss it on initial entry. Never take OS focus or suppress a later user menu.
        if (step == Step.START && mc.currentScreen instanceof net.minecraft.client.gui.GuiIngameMenu) {
            mc.displayGuiScreen(null);
            if (++ticks > 100) return fail("world still paused");
            return false;
        }
        if (mc.currentScreen == null && !mc.inGameHasFocus) mc.inGameHasFocus = true;
        NavigationEngine nav = NavigationEngine.get();
        AutoWalkController cursor = AutoWalkController.get();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (++ticks > 900) return fail("timeout at " + feet + " " + nav.getState() + " " + nav.getLastFailureReason());
        switch (step) {
            case START:
                if (TaskManager.get().isAutoControlActive() || mc.currentScreen != null
                        || mc.theWorld.getBlock(328,4,241) != Blocks.crafting_table) {
                    idleTicks = 0;
                    if (ticks < 600) break;
                    return fail("screen=" + mc.currentScreen + " active=" + TaskManager.get().isAutoControlActive()
                            + " workbench=" + mc.theWorld.getBlock(328,4,241));
                }
                // Background workflows may briefly go idle between two machine windows.
                if (++idleTicks < 50) break;
                originalTakeoff = RtsConfig.autoTakeoff;
                running = true;
                RtsConfig.autoTakeoff = true;
                mc.thePlayer.capabilities.isFlying = false;
                mc.thePlayer.sendPlayerAbilities();
                next(Step.STAGE);
                break;
            case STAGE:
                if (ticks == 12 && (mc.currentScreen != null || TaskManager.get().isAutoControlActive())) {
                    if (++idleTicks > 100) return fail("staging blocked by automation");
                    ticks = 0;
                    break;
                }
                if (ticks == 12) click(mc,310,3,240);
                if (ticks <= 12 || nav.playerControl()) break;
                if (Math.abs(feet.x-310) > 1 || Math.abs(feet.z-240) > 1) return fail("staging " + feet);
                if (!diagonal) {
                    if (ticks < 25 || !mc.thePlayer.onGround || Math.hypot(mc.thePlayer.motionX,mc.thePlayer.motionZ) > 0.015) break;
                    diagonal = true;
                    startX = mc.thePlayer.posX;
                    startZ = mc.thePlayer.posZ;
                    cameraYaw = mc.renderViewEntity.rotationYaw;
                    click(mc,287,3,228);
                    next(Step.WALL);
                    break;
                }
                serverWorld = mc.getIntegratedServer().worldServerForDimension(0);
                addWall = true;
                next(Step.WALL);
                break;
            case WALL:
                if (serverWorld == null) {
                    var player = mc.thePlayer;
                    double dx = 287.5 - startX, dz = 228.5 - startZ;
                    double deviation = Math.abs((player.posX-startX)*dz-(player.posZ-startZ)*dx) / Math.hypot(dx,dz);
                    maxDeviation = Math.max(maxDeviation,deviation);
                    direct |= nav.straightWalk();
                    climbed |= player.capabilities.isFlying || player.boundingBox.minY > 4.15;
                    groundJump |= nav.input().isForced(InputOverrideHandler.Input.JUMP) || player.movementInput.jump;
                    groundSneak |= nav.input().isForced(InputOverrideHandler.Input.SNEAK) || player.isSneaking();
                    if (Math.hypot(player.motionX,player.motionZ) > 0.08 && ticks > 12) {
                        movingTicks++;
                        double heading = Math.toDegrees(Math.atan2(-player.motionX,player.motionZ));
                        if (Math.abs(net.minecraft.util.MathHelper.wrapAngleTo180_double(player.rotationYaw-heading)) < 8)
                            alignedTicks++;
                    }
                    if (!shotTaken && direct && ticks > 20) {
                        shotTaken = true;
                        shot.save(mc,"nav.flat_image","selftest-flat-" + run + ".png");
                    }
                    if (nav.playerControl()) break;
                    check("turn", movingTicks > 10 && alignedTicks >= movingTicks * 0.85
                                    && Math.abs(mc.renderViewEntity.rotationYaw-cameraYaw) < 0.01,
                            "facing motion " + alignedTicks + "/" + movingTicks + " camera yaw " + cameraYaw
                                    + " -> " + mc.renderViewEntity.rotationYaw);
                    check("ground", !groundJump && !groundSneak && !climbed,
                            "jump=" + groundJump + " sneak=" + groundSneak + " airborne=" + climbed);
                    check("straight", direct && maxDeviation < 0.40 && Math.abs(feet.x-287) <= 1
                            && Math.abs(feet.z-228) <= 1, "max deviation=" + maxDeviation + " feet=" + feet);
                    next(Step.STAGE);
                    break;
                }
                if (ticks > 60) return fail("wall needs clear ground");
                if (!installed || mc.theWorld.getBlock(303,6,242) != Blocks.glass) break;
                click(mc,314,3,240);
                click(mc,296,3,240);
                next(Step.WALK);
                break;
            case WALK:
                var path = nav.getCurrentPath();
                if (path != null && path.dest().x == 296) {
                    for (var p : path.positions) if (p.x == 303 && Math.abs(p.z-240) >= 3) detour = true;
                    if (!captured && ticks > 4) {
                        captured = true;
                        shot.save(mc,"nav.route_image","selftest-route-" + run + ".png");
                    }
                }
                if (nav.playerControl()) break;
                check("detour", detour && captured && !mc.thePlayer.capabilities.isFlying, "wall x=303 feet=" + feet);
                check("retarget", Math.abs(feet.x-296) <= 1 && Math.abs(feet.z-240) <= 1, "314 -> 296, " + feet);
                // A three-high wall cannot be climbed on foot. Keep auto-takeoff enabled
                // throughout so a flat detour and a genuinely elevated goal exercise both cases.
                click(mc,303,6,240);
                next(Step.FLIGHT);
                break;
            case FLIGHT:
                airborne |= mc.thePlayer.capabilities.isFlying;
                if (mc.currentScreen == null && cursor.isBusy()) break;
                if (!onWall) {
                    check("flight", airborne && feet.y >= 7 && feet.x == 303 && Math.abs(feet.z-240) <= 1,
                            "creative flight=" + airborne + " at " + feet);
                    onWall = true;
                    removeWall = true;
                    click(mc,328,4,241);
                    break;
                }
                check("open", mc.currentScreen instanceof GuiCrafting, "screen=" + mc.currentScreen);
                if (mc.currentScreen != null) mc.thePlayer.closeScreen();
                next(Step.EXIT_GUI);
                break;
            case EXIT_GUI:
                if (ticks < 12 || nav.playerControl()) break;
                click(mc,307,3,240);
                next(Step.RETURN);
                break;
            case RETURN:
                if (nav.playerControl()) break;
                if (Math.abs(feet.x-307) > 1) return fail("return " + feet);
                JsonObject args = new JsonObject();
                args.addProperty("source","BUILD");
                args.addProperty("deviceId","crafting_table");
                args.addProperty("count",1);
                args.addProperty("areaIndex",0);
                args.addProperty("allowMachines",true);
                args.addProperty("preview",true);
                var svc = CraftOrderService.get();
                var preview = svc.request(args);
                if (!preview.has("submissionId")) return fail("preview " + preview);
                args.addProperty("preview",false);
                args.add("submissionId",preview.get("submissionId"));
                var placed = svc.request(args);
                if (!placed.has("order")) return fail("order " + placed);
                orderId = placed.getAsJsonObject("order").get("id").getAsString();
                next(Step.ORDER);
                break;
            case ORDER:
                if (nav.getCurrentPath() == null) break;
                click(mc,300,3,246);
                check("pause", nav.commanding() && !WorkflowGate.get().allows(System.currentTimeMillis()), orderId);
                next(Step.TAKEOVER);
                break;
            case TAKEOVER:
                if (nav.commanding()) break;
                check("takeover", Math.abs(feet.x-300) <= 1 && Math.abs(feet.z-246) <= 1, "manual " + feet);
                next(Step.RESUME);
                break;
            case RESUME:
                if (nav.playerControl()) break;
                resumed |= nav.getCurrentPath() != null && Math.abs(nav.getCurrentPath().start().x - 300) <= 2;
                String state = CraftOrderStore.get().get(orderId).state;
                if ("ACTIVE".equals(state)) break;
                check("resume", resumed && "DONE".equals(state), orderId + " " + state + " replanned=" + resumed);
                click(mc,302,3,250);
                next(Step.STOP);
                break;
            case STOP:
                if (ticks == 4) TaskManager.get().stopAll(false);
                if (ticks < 14) break;
                check("stop", !nav.isBusy() && !nav.playerControl() && !cursor.isBusy()
                        && !NavigationInputBridge.isActive(), "after 10 ticks " + nav.getState());
                return true;
        }
        return false;
    }

    void cleanup() {
        if (!running) return;
        running = false;
        removeWall = true;
        RtsConfig.autoTakeoff = originalTakeoff;
    }
}
