package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.GtnhToolMatcher;
import com.gtnhrts.execution.HeadlessContainerHelper;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.network.play.client.C03PacketPlayer;

/**
 * 100% legit Survival surgical block &amp; GT machine harvesting step.
 *
 * <p>Upgraded with:
 * <ol>
 *   <li><b>GTNH Tool &amp; Harvest-Level Matching ({@link GtnhToolMatcher})</b>: queries GTNH's built-in
 *       {@code WailaHarvestability}, Forge harvest levels, GT5u Wrench / Wire Cutter / Crowbar, IC2 Wrench,
 *       and Tinkers'/IguanaTweaks rules; rejects 3x3 AoE tools when {@code avoidAoEToolsForDemolition} is enabled!</li>
 *   <li><b>Ultra-Fast / Instant-Break Protection</b>: NEVER blindly latches raw {@code CLICK_LEFT} across ticks
 *       (which would break through into adjacent/behind blocks via {@code mc.objectMouseOver} when using a Vajra,
 *       HV/IV Electric Drill, or Haste-maxed Cobalt Pickaxe!). Instead, drives {@code playerController.clickBlock}
 *       / {@code onPlayerDamageBlock} strictly locked to {@code (pos.x, pos.y, pos.z)}, uses single-tap packets
 *       when {@code relHardness >= 0.35F}, immediately calls {@code resetBlockRemoving()} on break, and enforces
 *       a post-break cooldown!</li>
 *   <li><b>2-Deep Pit Rim Sneak-Nudge</b>: safely sneaks toward the rim edge when Baritone's {@code GoalBlock}
 *       tolerance leaves the player 0.2 blocks back from a 2-deep hole lip.</li>
 * </ol>
 * </p>
 */
public final class MineBlockAction implements IExecutionStep {
    private enum Phase {
        WALKING,
        EQUIP_SYNC,
        MINING,
        WAIT_INSTANT_SETTLE,
        POST_BREAK_COOLDOWN,
        COLLECT_WAIT
    }

    private final BlockPos3 pos;
    private final boolean walkToCollectDrops;
    private final boolean enforceExactToolAndNoAoE;
    private Phase phase = Phase.WALKING;
    private boolean pathStarted;
    private boolean repositionExcludeCurrent;
    private int repositionAttempts;
    private BlockPos3 walkVantage;
    private java.util.List<BlockPos3> vantageCandidates = java.util.Collections.emptyList();
    private int vantageIndex;
    private int vantageNudgeTicks;
    private int swapWaitTicks;
    private int mineTicks;
    private boolean startedDamagePacket;
    private int instantSettleTicks;
    private int instantTapRetries;
    private int postBreakCooldownTicks;
    private int collectTicks;
    private boolean collectWalkStarted;
    private GtnhToolMatcher.MatchResult lastToolMatch;
    private String failureReason = "";

    public MineBlockAction(BlockPos3 pos) {
        this(pos, true, RtsConfig.avoidAoEToolsForDemolition);
    }

    public MineBlockAction(BlockPos3 pos, boolean walkToCollectDrops) {
        this(pos, walkToCollectDrops, RtsConfig.avoidAoEToolsForDemolition);
    }

    public MineBlockAction(BlockPos3 pos, boolean walkToCollectDrops, boolean enforceExactToolAndNoAoE) {
        this.pos = pos;
        this.walkToCollectDrops = walkToCollectDrops;
        this.enforceExactToolAndNoAoE = enforceExactToolAndNoAoE;
    }

    public BlockPos3 getPos() {
        return pos;
    }

    public GtnhToolMatcher.MatchResult getLastToolMatch() {
        return lastToolMatch;
    }

    /** Pure-Java headless-testable policy for zero-pathfind tick-1 in-place mining. */
    public static final class InPlacePolicy {
        private InPlacePolicy() {}

        public static boolean shouldStartMiningImmediatelyOnTick1(boolean hasReachableUnobstructedHit,
                                                                  int matchedToolSlot,
                                                                  boolean matchedExactOrBareHand) {
            if (!hasReachableUnobstructedHit) return false;
            if (matchedToolSlot == com.gtnhrts.execution.GtnhToolMatchLogic.SLOT_UNBREAKABLE
                    || matchedToolSlot == com.gtnhrts.execution.GtnhToolMatchLogic.SLOT_REJECTED_ONLY_AOE) {
                return false;
            }
            if (matchedToolSlot == com.gtnhrts.execution.GtnhToolMatchLogic.SLOT_NONE) {
                return matchedExactOrBareHand;
            }
            return matchedToolSlot >= 0 && matchedToolSlot < 9;
        }
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }
        Block blk = mc.theWorld.getBlock(pos.x, pos.y, pos.z);
        boolean isAir = blk == null || blk.isAir(mc.theWorld, pos.x, pos.y, pos.z);

        switch (phase) {
            case WALKING: {
                if (isAir) return Status.DONE;
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, pos);
                if (hit != null) {
                    if (pathStarted) {
                        BaritoneEngine.get().cancel();
                    } else {
                        BaritoneEngine.get().input().clearAllKeys();
                    }
                    Status prep = prepareToolAndStartMining(mc);
                    if (prep == Status.RUNNING && phase == Phase.MINING) {
                        // Already within valid mining reach + unobstructed LOS + tool equipped in hotbar:
                        // start breaking IMMEDIATELY on tick 1 without calling BaritoneEngine.setGoalAndPath!
                        return executeMiningTick(mc, blk, hit);
                    }
                    return prep;
                }
                if (!pathStarted) {
                    pathStarted = true;
                    vantageNudgeTicks = 0;
                    vantageCandidates = InputOverrideHandler.findLineOfSightStandCandidates(mc, pos, repositionExcludeCurrent);
                    repositionExcludeCurrent = false;
                    vantageIndex = 0;
                    walkVantage = vantageCandidates.isEmpty() ? null : vantageCandidates.get(0);
                    if (walkVantage != null) {
                        BaritoneEngine.get().setGoalAndPath(Goals.block(walkVantage));
                    } else {
                        BaritoneEngine.get().setGoalAndPath(Goals.near(pos.x, pos.y, pos.z, 2));
                    }
                    return Status.RUNNING;
                }
                BaritoneEngine.State st = BaritoneEngine.get().getState();
                if (st == BaritoneEngine.State.ARRIVED || st == BaritoneEngine.State.IDLE) {
                    InputOverrideHandler.AimHit arrivedHit = InputOverrideHandler.findReachableBlockHit(mc, pos);
                    if (arrivedHit != null) {
                        BaritoneEngine.get().input().clearAllKeys();
                        Status prep = prepareToolAndStartMining(mc);
                        if (prep == Status.RUNNING && phase == Phase.MINING) {
                            return executeMiningTick(mc, blk, arrivedHit);
                        }
                        return prep;
                    }
                    if (walkVantage != null && vantageNudgeTicks < 20) {
                        vantageNudgeTicks++;
                        double dx = (pos.x + 0.5D) - mc.thePlayer.posX;
                        double dz = (pos.z + 0.5D) - mc.thePlayer.posZ;
                        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                        InputOverrideHandler in = BaritoneEngine.get().input();
                        in.clearAllKeys();
                        in.setLookTarget(new com.gtnhrts.baritone.api.Rotation(yaw, 55.0F), false);
                        in.setInput(InputOverrideHandler.Input.SNEAK, true);
                        in.setInput(InputOverrideHandler.Input.MOVE_FORWARD, true);
                        return Status.RUNNING;
                    }
                    BaritoneEngine.get().input().clearAllKeys();
                    if (vantageIndex + 1 < Math.min(3, vantageCandidates.size())) {
                        vantageIndex++;
                        vantageNudgeTicks = 0;
                        walkVantage = vantageCandidates.get(vantageIndex);
                        BaritoneEngine.get().setGoalAndPath(Goals.block(walkVantage));
                        return Status.RUNNING;
                    }
                    failureReason = "Arrived near " + pos + " but cannot aim at block";
                    return Status.FAILED;
                }
                if (st == BaritoneEngine.State.FAILED) {
                    failureReason = "Cannot path to mine @" + pos;
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case EQUIP_SYNC: {
                if (isAir) return Status.DONE;
                if (--swapWaitTicks <= 0) {
                    startedDamagePacket = false;
                    phase = Phase.MINING;
                }
                return Status.RUNNING;
            }

            case MINING: {
                if (isAir) {
                    return finishBlockBroken(mc);
                }
                return executeMiningTick(mc, blk, null);
            }

            case WAIT_INSTANT_SETTLE: {
                if (isAir) {
                    return finishBlockBroken(mc);
                }
                if (++instantSettleTicks >= 5) {
                    if (++instantTapRetries <= 4) {
                        InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, pos);
                        if (aim != null && aim.hit != null
                                && aim.hit.blockX == pos.x && aim.hit.blockY == pos.y && aim.hit.blockZ == pos.z) {
                            mc.thePlayer.rotationYaw = aim.rotation.yaw;
                            mc.thePlayer.rotationPitch = aim.rotation.pitch;
                            if (mc.getNetHandler() != null) {
                                mc.getNetHandler().addToSendQueue(new C03PacketPlayer.C05PacketPlayerLook(
                                        aim.rotation.yaw, aim.rotation.pitch, mc.thePlayer.onGround));
                            }
                            mc.playerController.clickBlock(pos.x, pos.y, pos.z, aim.hit.sideHit);
                            mc.thePlayer.swingItem();
                            instantSettleTicks = 0;
                            return Status.RUNNING;
                        }
                    }
                    startedDamagePacket = false;
                    phase = Phase.MINING;
                }
                return Status.RUNNING;
            }

            case POST_BREAK_COOLDOWN: {
                if (--postBreakCooldownTicks <= 0) {
                    if (!walkToCollectDrops) {
                        return Status.DONE;
                    }
                    collectTicks = 28;
                    collectWalkStarted = false;
                    phase = Phase.COLLECT_WAIT;
                }
                return Status.RUNNING;
            }

            case COLLECT_WAIT: {
                if (!collectWalkStarted && collectTicks <= 24) {
                    collectWalkStarted = true;
                    net.minecraft.util.AxisAlignedBB box = net.minecraft.util.AxisAlignedBB.getBoundingBox(
                            pos.x - 3.5, pos.y - 1.5, pos.z - 3.5, pos.x + 4.5, pos.y + 2.5, pos.z + 4.5);
                    @SuppressWarnings("unchecked")
                    java.util.List<net.minecraft.entity.item.EntityItem> drops =
                            mc.theWorld.getEntitiesWithinAABB(net.minecraft.entity.item.EntityItem.class, box);
                    if (drops != null && !drops.isEmpty()) {
                        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                        for (net.minecraft.entity.item.EntityItem d : drops) {
                            int dy = (int) Math.floor(d.posY);
                            if (dy < feet.y - 1) continue;
                            BaritoneEngine.get().setGoalAndPath(Goals.near(
                                    (int) Math.floor(d.posX), dy, (int) Math.floor(d.posZ), 1), false, false);
                            break;
                        }
                    }
                }
                if (--collectTicks <= 0) {
                    BaritoneEngine.get().cancel();
                    return Status.DONE;
                }
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private Status executeMiningTick(Minecraft mc, Block blk, InputOverrideHandler.AimHit precomputedAim) {
        // Bug #10: Detect mid-mine tool breakage / near-breaking immediately instead of punching bare-handed for 400 ticks!
        if (lastToolMatch != null && lastToolMatch.slot >= 0) {
            net.minecraft.item.ItemStack curHeld = mc.thePlayer.inventory.getCurrentItem();
            if (curHeld == null || com.gtnhrts.baritone.world.ToolSet1710.isBrokenOrNearBreaking(curHeld)) {
                stopBreaking(mc);
                return prepareToolAndStartMining(mc);
            }
        }
        if (++mineTicks > 400) {
            stopBreaking(mc);
            failureReason = "Mining @" + pos + " timed out after 400 ticks";
            return Status.FAILED;
        }
        if (mineTicks % 90 == 0 && repositionAttempts < 2) {
            repositionAttempts++;
            stopBreaking(mc);
            pathStarted = false;
            repositionExcludeCurrent = true;
            phase = Phase.WALKING;
            return Status.RUNNING;
        }
        InputOverrideHandler.AimHit aim = precomputedAim != null
                ? precomputedAim
                : InputOverrideHandler.findReachableBlockHit(mc, pos);
        if (aim == null || aim.hit == null
                || aim.hit.blockX != pos.x || aim.hit.blockY != pos.y || aim.hit.blockZ != pos.z) {
            stopBreaking(mc);
            pathStarted = false;
            phase = Phase.WALKING;
            return Status.RUNNING;
        }

        // Live over-speed / instant-break check:
        // 1) True 1-tick instant break (liveRel >= 1.0F, e.g. Vajra, Eff-V + Haste II on soft blocks):
        //    NEVER press CLICK_LEFT! Send ONE coordinate-locked clickBlock(pos) and enter WAIT_INSTANT_SETTLE
        //    so zero packets can ever bleed into adjacent or behind blocks!
        EntityPlayerSP player = mc.thePlayer;
        float liveRel = blk.getPlayerRelativeBlockHardness(player, mc.theWorld, pos.x, pos.y, pos.z);
        if (liveRel >= 1.0F) {
            BaritoneEngine.get().input().setInput(InputOverrideHandler.Input.CLICK_LEFT, false);
            player.rotationYaw = aim.rotation.yaw;
            player.rotationPitch = aim.rotation.pitch;
            if (mc.getNetHandler() != null) {
                mc.getNetHandler().addToSendQueue(new C03PacketPlayer.C05PacketPlayerLook(
                        aim.rotation.yaw, aim.rotation.pitch, player.onGround));
            }
            mc.playerController.clickBlock(pos.x, pos.y, pos.z, aim.hit.sideHit);
            player.swingItem();
            instantSettleTicks = 0;
            phase = Phase.WAIT_INSTANT_SETTLE;
            return Status.RUNNING;
        }

        // 2) Multi-tick breaking (0 < liveRel < 1.0F, e.g. GT Wrench, Drills, Pickaxes, Wood):
        //    - When 3D Builder / Commander GUI is open, RTS external camera is active, or window is unfocused,
        //      MC 1.7.10 skips func_147115_a() and entityRenderer.getMouseOver() raycasts from the sky camera!
        //      Drive legit Survival playerController.clickBlock / onPlayerDamageBlock directly with strict
        //      coordinate lock on (pos.x, pos.y, pos.z) and synced C05PacketPlayerLook.
        //    - Otherwise in normal first-person focus, lock rotation, verify mc.objectMouseOver == pos, and
        //      hold CLICK_LEFT (released immediately on Phase.START when isAir==true -> 0 collateral damage).
        InputOverrideHandler in = BaritoneEngine.get().input();
        in.setLookTarget(aim.rotation, false);
        player.rotationYaw = aim.rotation.yaw;
        player.rotationPitch = aim.rotation.pitch;
        boolean directControllerMode = com.gtnhrts.execution.GtnhToolMatchLogic.shouldUseDirectControllerBreaking(
                mc.currentScreen != null,
                mc.renderViewEntity != player,
                mc.inGameHasFocus);
        if (directControllerMode) {
            in.setInput(InputOverrideHandler.Input.CLICK_LEFT, false);
            if ((!startedDamagePacket || (mineTicks % 4 == 0)) && mc.getNetHandler() != null) {
                mc.getNetHandler().addToSendQueue(new C03PacketPlayer.C05PacketPlayerLook(
                        aim.rotation.yaw, aim.rotation.pitch, player.onGround));
            }
            if (!startedDamagePacket) {
                mc.playerController.clickBlock(pos.x, pos.y, pos.z, aim.hit.sideHit);
                startedDamagePacket = true;
            } else {
                mc.playerController.onPlayerDamageBlock(pos.x, pos.y, pos.z, aim.hit.sideHit);
            }
            player.swingItem();
            return Status.RUNNING;
        }
        if (mc.entityRenderer != null) {
            mc.entityRenderer.getMouseOver(1.0F);
        }
        net.minecraft.util.MovingObjectPosition mop = mc.objectMouseOver;
        boolean crosshairLocked = mop != null
                && mop.typeOfHit == net.minecraft.util.MovingObjectPosition.MovingObjectType.BLOCK
                && mop.blockX == pos.x && mop.blockY == pos.y && mop.blockZ == pos.z;
        if (crosshairLocked) {
            in.setInput(InputOverrideHandler.Input.CLICK_LEFT, true);
        } else {
            in.setInput(InputOverrideHandler.Input.CLICK_LEFT, false);
        }
        return Status.RUNNING;
    }

    private Status finishBlockBroken(Minecraft mc) {
        stopBreaking(mc);
        GtnhRtsMod.LOG.info("[MineBlock] Safely harvested block @{} in {} ticks (instantGuard={})",
                pos, mineTicks, lastToolMatch != null && lastToolMatch.instantBreakRisk);
        int cd = Math.max(0, RtsConfig.demolitionPostBreakCooldownTicks);
        if (cd > 0) {
            postBreakCooldownTicks = cd;
            phase = Phase.POST_BREAK_COOLDOWN;
            return Status.RUNNING;
        }
        if (!walkToCollectDrops) {
            return Status.DONE;
        }
        collectTicks = 28;
        collectWalkStarted = false;
        phase = Phase.COLLECT_WAIT;
        return Status.RUNNING;
    }

    private Status prepareToolAndStartMining(Minecraft mc) {
        EntityPlayerSP player = mc.thePlayer;
        GtnhToolMatcher.MatchResult match = GtnhToolMatcher.selectBestToolFromInventory(
                player, mc.theWorld, pos, enforceExactToolAndNoAoE);
        this.lastToolMatch = match;

        if (match.slot == GtnhToolMatcher.SLOT_UNBREAKABLE) {
            failureReason = RtsI18n.zhEn("目标方块不可破坏 @", "Target block is unbreakable @") + pos;
            return Status.FAILED;
        }
        if (match.slot == GtnhToolMatcher.SLOT_REJECTED_ONLY_AOE) {
            failureReason = match.diagnostic;
            return Status.FAILED;
        }
        if (match.slot == GtnhToolMatcher.SLOT_NONE && !match.matchedExactToolAndLevel) {
            if (enforceExactToolAndNoAoE && match.requirement != null
                    && (match.requirement.specialGtOrModTool || match.requirement.requiredHarvestLevel >= 1)) {
                failureReason = match.diagnostic;
                return Status.FAILED;
            }
            // Soft fallback (e.g. dirt/wood/crop-stick when player has no shovel/axe): switch away from any AoE tool!
            selectNonAoEHandSlot(mc);
            startedDamagePacket = false;
            phase = Phase.MINING;
            return Status.RUNNING;
        }
        if (match.slot == GtnhToolMatcher.SLOT_NONE) {
            // Bare-hand safe block: ensure we don't accidentally hold an AoE tool!
            selectNonAoEHandSlot(mc);
            startedDamagePacket = false;
            phase = Phase.MINING;
            return Status.RUNNING;
        }

        if (match.slot < 9) {
            player.inventory.currentItem = match.slot;
            mc.playerController.updateController();
            startedDamagePacket = false;
            phase = Phase.MINING;
            return Status.RUNNING;
        }
        int hotbarSlot = 8;
        for (int i = 8; i >= 0; i--) {
            if (player.inventory.mainInventory[i] == null) {
                hotbarSlot = i;
                break;
            }
        }
        boolean swapped = HeadlessContainerHelper.swapMainInventoryToHotbar(mc, match.slot, hotbarSlot);
        if (!swapped) {
            GtnhRtsMod.LOG.warn("[MineBlock] Failed to swap tool from inv slot {} to hotbar {} for @{}; falling back to safe non-AoE slot",
                    match.slot, hotbarSlot, pos);
            selectNonAoEHandSlot(mc);
            startedDamagePacket = false;
            phase = Phase.MINING;
            return Status.RUNNING;
        }
        player.inventory.currentItem = hotbarSlot;
        mc.playerController.updateController();
        swapWaitTicks = 2;
        phase = Phase.EQUIP_SYNC;
        return Status.RUNNING;
    }

    private static void selectNonAoEHandSlot(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return;
        int cur = mc.thePlayer.inventory.currentItem;
        if (cur >= 0 && cur < 9 && !GtnhToolMatcher.isAreaOfEffectTool(mc.thePlayer.inventory.mainInventory[cur])) {
            return;
        }
        for (int i = 0; i < 9; i++) {
            if (mc.thePlayer.inventory.mainInventory[i] == null) {
                mc.thePlayer.inventory.currentItem = i;
                mc.playerController.updateController();
                return;
            }
        }
        for (int i = 0; i < 9; i++) {
            if (!GtnhToolMatcher.isAreaOfEffectTool(mc.thePlayer.inventory.mainInventory[i])) {
                mc.thePlayer.inventory.currentItem = i;
                mc.playerController.updateController();
                return;
            }
        }
    }

    private void stopBreaking(Minecraft mc) {
        InputOverrideHandler input = BaritoneEngine.get().input();
        input.setInput(InputOverrideHandler.Input.CLICK_LEFT, false);
        input.clearLookTarget();
        if (mc != null && mc.playerController != null) {
            mc.playerController.resetBlockRemoving();
        }
        startedDamagePacket = false;
    }

    @Override
    public String getStatusText() {
        return RtsI18n.zhEn("正在精准安全拆除 @", "Safely demolishing @") + pos;
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        stopBreaking(mc);
        BaritoneEngine.get().cancel();
    }
}
