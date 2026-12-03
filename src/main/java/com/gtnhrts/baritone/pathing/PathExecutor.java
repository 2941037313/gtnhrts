package com.gtnhrts.baritone.pathing;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Rotation;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.baritone.control.InputOverrideHandler.Input;
import com.gtnhrts.baritone.world.GtnhMobilityInspector;
import com.gtnhrts.baritone.world.ToolSet1710;
import net.minecraft.block.Block;
import net.minecraft.block.BlockDoor;
import net.minecraft.block.BlockFenceGate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.init.Blocks;

/**
 * Executes a calculated {@link PathResult} step-by-step via genuine MovementInput and PlayerControllerMP,
 * with speed-adaptive waypoint steering (Quantum Leggings), non-creative jetpack/copter flight thrust,
 * and cleanroom wooden-door auto-closing.
 */
public final class PathExecutor {
    private static final double BASE_WAYPOINT_ARRIVAL_RADIUS = 0.24;
    private static final double OFF_PATH_LIMIT_SQ = 3.2 * 3.2;
    private static final int STEP_TIMEOUT_TICKS = 100;
    private static final int FLIGHT_STEP_TIMEOUT_TICKS = 140;

    private final PathResult path;
    private final boolean allowBreak;
    private int index; // current step index (moving from positions[index] to positions[index+1])
    private int ticksOnStep;
    private int breakTicksOnStep;
    private int doorClickCooldown;
    private BlockPos3 openedDoorToClose;
    private boolean finished;
    private boolean failed;

    public PathExecutor(PathResult path) {
        this(path, RtsConfig.allowPathBreakBlocks);
    }

    public PathExecutor(PathResult path, boolean allowBreak) {
        this.path = path;
        this.allowBreak = allowBreak;
        this.index = 0;
    }

    public PathResult getPath() {
        return path;
    }

    public int getIndex() {
        return index;
    }

    public boolean isFinished() {
        return finished;
    }

    public boolean isFailed() {
        return failed;
    }

    public static double computeArrivalRadius(double horizSpeed, boolean hasSpeedLeggings, boolean isFinalNode) {
        return MobilityMath.computeArrivalRadius(horizSpeed, hasSpeedLeggings, isFinalNode);
    }

    public static boolean shouldSprintSegment(PathResult path, int index, boolean hasSpeedLeggings) {
        return MobilityMath.shouldSprintSegment(path, index, hasSpeedLeggings);
    }

    public void tick(Minecraft mc, InputOverrideHandler input) {
        if (finished || failed) return;
        EntityPlayerSP player = mc.thePlayer;
        if (player == null || mc.theWorld == null) {
            failed = true;
            return;
        }

        if (doorClickCooldown > 0) doorClickCooldown--;
        input.clearAllKeys();

        // Already at final node
        if (index >= path.length() - 1) {
            finished = true;
            input.clearLookTarget();
            return;
        }

        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(player);
        if (path.goal.isInGoal(feet)) {
            finished = true;
            input.clearLookTarget();
            return;
        }

        GtnhMobilityInspector.MobilityProfile mob = GtnhMobilityInspector.inspect(player);
        double horizSpeed = Math.hypot(player.motionX, player.motionZ);
        boolean highSpeedMode = mob.hasHighSpeed || horizSpeed > 0.36;
        double feetY = player.boundingBox.minY;

        // Advance index if player already reached or skipped slightly ahead on the path
        double lookAheadRad = Math.max(0.40, computeArrivalRadius(horizSpeed, highSpeedMode, false) + 0.12);
        double lookAheadRadSq = lookAheadRad * lookAheadRad;
        for (int lookAhead = Math.min(path.length() - 1, index + 3); lookAhead > index; lookAhead--) {
            BlockPos3 node = path.positions.get(lookAhead);
            if ((feet.equals(node) || Math.abs(feetY - node.y) < 0.55)
                    && horizontalDistSq(player, node) < lookAheadRadSq
                    && Math.abs(feetY - node.y) < 0.65) {
                index = lookAhead;
                ticksOnStep = 0;
                if (index >= path.length() - 1) {
                    finished = true;
                    input.clearLookTarget();
                    return;
                }
                break;
            }
        }

        // Check if drifted too far from current segment (allow vertical range for OpenBlocks Elevators, flight & safe drops)
        BlockPos3 src = path.positions.get(index);
        BlockPos3 dst = path.positions.get(index + 1);
        MoveType move = path.moves.get(index);

        double distSrcSq = src.distSq(player.posX, feetY, player.posZ);
        double distDstSq = dst.distSq(player.posX, feetY, player.posZ);
        boolean verticalSpecial = (move == MoveType.ELEVATOR_UP || move == MoveType.ELEVATOR_DOWN
                || move == MoveType.FLIGHT_UP || move == MoveType.FLIGHT_DOWN || Math.abs(dst.y - src.y) > 3);
        double baseOffLimitSq = highSpeedMode ? (4.5 * 4.5) : OFF_PATH_LIMIT_SQ;
        double offLimitSq = verticalSpecial
                ? Math.max(baseOffLimitSq, (Math.abs(dst.y - src.y) + 4.5) * (Math.abs(dst.y - src.y) + 4.5))
                : baseOffLimitSq;
        if (Math.min(distSrcSq, distDstSq) > offLimitSq) {
            failed = true;
            input.clearLookTarget();
            return;
        }

        // Item 8: Instant Lava Plugging safety check whenever breaking/tunneling!
        if ((allowBreak || RtsConfig.allowPathBreakBlocks)
                && com.gtnhrts.oresim.miner.LavaSafetyPlugger.tryInstantPlugNearbyLava(mc, input)) {
            ticksOnStep = Math.min(ticksOnStep, 20);
            return;
        }

        // Item 7: OpenBlocks Elevator execution (center on elevator & jump/sneak!)
        if (move == MoveType.ELEVATOR_UP || move == MoveType.ELEVATOR_DOWN) {
            ticksOnStep++;
            if (ticksOnStep > STEP_TIMEOUT_TICKS) {
                failed = true;
                input.clearLookTarget();
                return;
            }
            double ex = (src.x + 0.5) - player.posX;
            double ez = (src.z + 0.5) - player.posZ;
            if (Math.abs(feetY - dst.y) < 0.6) {
                index++;
                ticksOnStep = 0;
                return;
            }
            if (ex * ex + ez * ez > 0.16) {
                float yaw = (float) Math.toDegrees(Math.atan2(-ex, ez));
                input.setLookTarget(new Rotation(yaw, 0.0F), RtsConfig.freeLook);
                input.setInput(Input.MOVE_FORWARD, true);
            } else {
                input.setInput(move == MoveType.ELEVATOR_UP ? Input.JUMP : Input.SNEAK, true);
            }
            return;
        }

        // Item 7: Unified Flight vertical step execution (Creative/GraviChest, Jetpack/AdvNano/Quantum, Helicopter Pack!)
        if (move == MoveType.FLIGHT_UP || move == MoveType.FLIGHT_DOWN) {
            ticksOnStep++;
            if (ticksOnStep > FLIGHT_STEP_TIMEOUT_TICKS || !mob.canFlyOrJetpack) {
                failed = true;
                input.clearLookTarget();
                return;
            }
            boolean reachedY = (move == MoveType.FLIGHT_UP)
                    ? (feetY >= dst.y - 0.25)
                    : (feetY <= dst.y + 0.25);
            if (reachedY) {
                index++;
                ticksOnStep = 0;
                if (index >= path.length() - 1 || path.goal.isInGoal(dst)) {
                    finished = true;
                    input.clearLookTarget();
                }
                return;
            }
            // Gently keep horizontally centered on column while ascending/descending so we don't clip eaves/ceilings
            double cx = (dst.x + 0.5) - player.posX;
            double cz = (dst.z + 0.5) - player.posZ;
            if (cx * cx + cz * cz > 0.22 * 0.22) {
                float yaw = (float) Math.toDegrees(Math.atan2(-cx, cz));
                input.setLookTarget(new Rotation(yaw, 0.0F), RtsConfig.freeLook);
                input.setInput(Input.MOVE_FORWARD, true);
            }
            if (mob.canCreativeFly && player.capabilities != null && player.capabilities.allowFlying && !player.capabilities.isFlying) {
                player.capabilities.isFlying = true;
                player.sendPlayerAbilities();
            }
            if (move == MoveType.FLIGHT_UP) {
                // Avoid skyrocketing far past target Y on high-thrust jetpacks
                boolean nearTopAndFast = (dst.y - feetY < 0.75) && (player.motionY > 0.32);
                if (!nearTopAndFast) {
                    input.setInput(Input.JUMP, true);
                }
            } else {
                // FLIGHT_DOWN: Creative flight, CopterPack, AND IC2/GraviSuite Hover Mode ALL require SNEAK to descend!
                if (mob.canCreativeFly || mob.isCopterPack || mob.isHoverMode) {
                    input.setInput(Input.SNEAK, true);
                } else {
                    // Non-hover jetpack: let gravity descend, pulsing JUMP as soft-landing brake
                    double remY = feetY - dst.y;
                    if (player.motionY < -0.38 || (remY <= 1.4 && player.motionY < -0.22)) {
                        input.setInput(Input.JUMP, true);
                    }
                }
            }
            return;
        }

        ticksOnStep++;
        if (ticksOnStep > STEP_TIMEOUT_TICKS) {
            failed = true;
            input.clearLookTarget();
            return;
        }

        // Politely close any wooden door we opened once we have walked past it (keeps GTNH Cleanrooms at 100%!)
        if (openedDoorToClose != null && doorClickCooldown == 0) {
            double doorDistSq = openedDoorToClose.distSq(player.posX, feetY, player.posZ);
            if (doorDistSq >= 1.6 * 1.6 && doorDistSq <= 4.0 * 4.0) {
                Block db = mc.theWorld.getBlock(openedDoorToClose.x, openedDoorToClose.y, openedDoorToClose.z);
                if (db instanceof BlockDoor && db != Blocks.iron_door
                        && ((BlockDoor) db).func_150015_f(mc.theWorld, openedDoorToClose.x, openedDoorToClose.y, openedDoorToClose.z)) {
                    InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, openedDoorToClose);
                    if (aim != null) {
                        input.setLookTarget(aim.rotation, false);
                        input.rightClickBlockNow(mc, aim);
                        doorClickCooldown = 6;
                    }
                }
                openedDoorToClose = null;
            } else if (doorDistSq > 4.2 * 4.2) {
                openedDoorToClose = null;
            }
        }

        // Check if destination feet or head is a closed door/fence gate and open it legitimately
        if (tryOpenBlockingDoor(mc, input, dst)) {
            return;
        }

        // Check if breaking a blocking block is required (only when breaking enabled for this goal or globally)
        if ((allowBreak || RtsConfig.allowPathBreakBlocks) && tryBreakBlocking(mc, input, src, dst, move)) {
            breakTicksOnStep++;
            if (breakTicksOnStep < 320) {
                ticksOnStep = Math.min(ticksOnStep, 20);
            }
            return;
        }
        breakTicksOnStep = 0;

        // Steer toward destination block center
        double targetX = dst.x + 0.5;
        double targetZ = dst.z + 0.5;
        double dx = targetX - player.posX;
        double dz = targetZ - player.posZ;
        double horizDistSq = dx * dx + dz * dz;

        // Check step completion using velocity-adaptive arrival radius (fixes Quantum/Draconic/Infinity/DarkSteel overshoot!)
        boolean isFinalNode = (index + 1 >= path.length() - 1);
        double arrivalRad = computeArrivalRadius(horizSpeed, highSpeedMode, isFinalNode);
        boolean yMatched = Math.abs(feetY - dst.y) < 0.42 || (feet.y == dst.y);
        if (horizDistSq <= arrivalRad * arrivalRad && yMatched) {
            index++;
            ticksOnStep = 0;
            if (index >= path.length() - 1 || path.goal.isInGoal(dst)) {
                finished = true;
                input.clearLookTarget();
            }
            return;
        }

        float desiredYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float desiredPitch = (move == MoveType.PILLAR_UP) ? -25.0F : 0.0F;
        input.setLookTarget(new Rotation(desiredYaw, desiredPitch), RtsConfig.freeLook);
        input.setInput(Input.MOVE_FORWARD, true);

        // Continuous sprinting on flat corridors & horizontal flight (ONLY release near the very end of the final node,
        // NOT on every intermediate 1-block node! Gated on corners for high-speed armor/baubles & disabled on farmland.)
        boolean nearFarmland = mc.theWorld.getBlock(feet.x, feet.y - 1, feet.z) == Blocks.farmland
                || mc.theWorld.getBlock(dst.x, dst.y - 1, dst.z) == Blocks.farmland;
        boolean flatMove = (dst.y == src.y) && !player.isInWater() && !player.isOnLadder();
        boolean nearFinalStop = isFinalNode && horizDistSq < 0.36 * 0.36;
        if (RtsConfig.allowSprint && flatMove && !nearFinalStop && !nearFarmland
                && player.getFoodStats().getFoodLevel() > 6
                && shouldSprintSegment(path, index, highSpeedMode)) {
            input.setInput(Input.SPRINT, true);
        }

        // Jump when ascending (skip unneeded jumps ONLY when runtime stepHeight >= 1.0F! Never jump onto farmland.)
        boolean hasStep = player.stepHeight >= 1.0F;
        if (dst.y > feetY + 0.1 && !nearFarmland) {
            // Never sprint/boost during 1-block ascents with Quantum/High-Jump Boots (avoids ceiling bonks!)
            if (mob.hasHighJumpBoots) {
                input.setInput(Input.SPRINT, false);
            }
            if (player.isOnLadder() || player.isInWater()) {
                input.setInput(Input.JUMP, true);
            } else if (!hasStep && player.onGround && (horizDistSq < 1.35 * 1.35 || player.isCollidedHorizontally)) {
                input.setInput(Input.JUMP, true);
            } else if (mob.canJetpackFly && !player.onGround && feetY < dst.y - 0.05 && player.motionY < 0.12) {
                // Non-creative jetpack / AdvNano / Copter assist onto elevated ledge
                input.setInput(Input.JUMP, true);
            }
        } else if (player.isInWater() && feetY < dst.y + 0.2) {
            input.setInput(Input.JUMP, true);
        } else if (!hasStep && player.isCollidedHorizontally && player.onGround) {
            if (mob.hasHighJumpBoots) {
                input.setInput(Input.SPRINT, false);
            }
            input.setInput(Input.JUMP, true);
        }

        // Maintain altitude across air gaps AND descend cleanly in Hover Mode (CopterPack / AdvNano / Quantum / Creative)!
        if (mob.canFlyOrJetpack && !player.onGround) {
            if (feetY < dst.y - 0.10 || (feetY < dst.y + 0.12 && player.motionY < -0.08)) {
                input.setInput(Input.JUMP, true);
            } else if (feetY > dst.y + 0.28 && (mob.canCreativeFly || mob.isCopterPack || mob.isHoverMode)) {
                // Hover mode holds altitude off the ground (e.g. +0.5m) until SNEAK is pressed to touch down!
                input.setInput(Input.SNEAK, true);
                input.setInput(Input.SPRINT, false);
            }
        }
    }

    private boolean tryOpenBlockingDoor(Minecraft mc, InputOverrideHandler input, BlockPos3 dst) {
        if (doorClickCooldown > 0) return false;
        BlockPos3[] check = {dst, dst.up()};
        for (BlockPos3 p : check) {
            Block b = mc.theWorld.getBlock(p.x, p.y, p.z);
            int meta = mc.theWorld.getBlockMetadata(p.x, p.y, p.z);
            // Iron-material doors (vanilla Iron Door, IC2 Reinforced Door BlockIC2Door) CANNOT be hand-opened by right-click;
            // they open automatically via adjacent pressure plates, so never stall right-clicking them!
            boolean handOpenableDoor = (b instanceof BlockDoor && b != Blocks.iron_door
                    && b.getMaterial() != net.minecraft.block.material.Material.iron
                    && !((BlockDoor) b).func_150015_f(mc.theWorld, p.x, p.y, p.z));
            boolean closedGate = (b instanceof BlockFenceGate && !BlockFenceGate.isFenceGateOpen(meta));
            if (handOpenableDoor || closedGate) {
                InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, p);
                if (aim != null) {
                    input.setLookTarget(aim.rotation, false);
                    input.rightClickBlockNow(mc, aim);
                    if (handOpenableDoor) {
                        openedDoorToClose = p;
                    }
                    doorClickCooldown = 8;
                    return true;
                }
            }
        }
        return false;
    }

    private boolean tryBreakBlocking(Minecraft mc, InputOverrideHandler input, BlockPos3 src, BlockPos3 dst, MoveType move) {
        BlockPos3[] targets;
        if (move == MoveType.ASCEND_NORTH || move == MoveType.ASCEND_SOUTH
                || move == MoveType.ASCEND_EAST || move == MoveType.ASCEND_WEST) {
            targets = new BlockPos3[]{src.up(2), dst.up(), dst};
        } else if (move == MoveType.DOWNWARD) {
            targets = new BlockPos3[]{dst};
        } else if (move == MoveType.DESCEND_NORTH || move == MoveType.DESCEND_SOUTH
                || move == MoveType.DESCEND_EAST || move == MoveType.DESCEND_WEST) {
            targets = new BlockPos3[]{dst.up(2), dst.up(), dst};
        } else {
            targets = new BlockPos3[]{dst.up(), dst};
        }

        for (BlockPos3 p : targets) {
            Block b = mc.theWorld.getBlock(p.x, p.y, p.z);
            if (b != null && b != Blocks.air && b.getMaterial().blocksMovement()
                    && !(b instanceof BlockDoor) && !(b instanceof BlockFenceGate)) {
                InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, p);
                if (aim != null) {
                    int slot = ToolSet1710.getBestHotbarSlot(mc.thePlayer, mc.theWorld, p.x, p.y, p.z);
                    mc.thePlayer.inventory.currentItem = slot;
                    input.setLookTarget(aim.rotation, false);
                    input.setInput(Input.CLICK_LEFT, true);
                    return true;
                }
            }
        }
        return false;
    }

    private static double horizontalDistSq(EntityPlayerSP player, BlockPos3 pos) {
        double dx = (pos.x + 0.5) - player.posX;
        double dz = (pos.z + 0.5) - player.posZ;
        return dx * dx + dz * dz;
    }
}
