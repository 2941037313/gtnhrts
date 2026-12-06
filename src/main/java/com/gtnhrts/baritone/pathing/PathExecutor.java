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
    private final boolean allowPlace;
    private int index; // current step index (moving from positions[index] to positions[index+1])
    private int ticksOnStep;
    private int breakTicksOnStep;
    private int scaffoldCooldownTicks;
    private int doorClickCooldown;
    private BlockPos3 openedDoorToClose;
    private boolean finished;
    private boolean failed;

    public PathExecutor(PathResult path) {
        this(path, RtsConfig.allowPathBreakBlocks, RtsConfig.allowPathPlaceBlocks);
    }

    public PathExecutor(PathResult path, boolean allowBreak) {
        this(path, allowBreak, RtsConfig.allowPathPlaceBlocks);
    }

    public PathExecutor(PathResult path, boolean allowBreak, boolean allowPlace) {
        this.path = path;
        this.allowBreak = allowBreak;
        this.allowPlace = allowPlace;
        this.index = 0;
    }

    /** Pure-Java headless-testable disposable scaffold block classifier (zero Minecraft class references, Bug #12). */
    public static final class ScaffoldPolicy {
        private ScaffoldPolicy() {}

        public static boolean isDisposableScaffoldBlockId(String registryId) {
            if (registryId == null || registryId.isEmpty()) return false;
            String id = registryId.toLowerCase(java.util.Locale.ROOT);
            return id.equals("minecraft:dirt")
                    || id.equals("minecraft:cobblestone")
                    || id.equals("minecraft:stone")
                    || id.equals("minecraft:netherrack")
                    || id.equals("minecraft:planks")
                    || id.equals("minecraft:end_stone")
                    || id.contains("scaffold");
        }
    }

    public static boolean isDisposableScaffoldBlockId(String registryId) {
        return ScaffoldPolicy.isDisposableScaffoldBlockId(registryId);
    }

    /** Returns main-inventory slot index (0..35) of a disposable solid scaffold block, or -1 if none carried. */
    public static int findScaffoldSlotInInventory(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return -1;
        for (int i = 0; i < mc.thePlayer.inventory.mainInventory.length; i++) {
            net.minecraft.item.ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null || st.stackSize <= 0 || !(st.getItem() instanceof net.minecraft.item.ItemBlock)) continue;
            Object reg = net.minecraft.item.Item.itemRegistry.getNameForObject(st.getItem());
            if (reg != null && isDisposableScaffoldBlockId(String.valueOf(reg))) {
                return i;
            }
        }
        return -1;
    }

    public static boolean hasScaffoldBlock(Minecraft mc) {
        return findScaffoldSlotInInventory(mc) >= 0;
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

        // Advance index if player already reached or skipped ahead along a straight/45-degree flat run (never across >=90-degree corners)
        int maxLookAhead = MobilityMath.maxSafeLookAheadIndex(path, index);
        for (int lookAhead = maxLookAhead; lookAhead > index; lookAhead--) {
            BlockPos3 node = path.positions.get(lookAhead);
            double rad = MobilityMath.computeLookAheadRadiusForNode(path, index, lookAhead, horizSpeed, highSpeedMode);
            if (MobilityMath.isYMatchedForStep(feetY, feet.y, node.y)
                    && horizontalDistSq(player, node) <= rad * rad) {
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
                input.setWalkLookTarget(new Rotation(yaw, 0.0F), new Rotation(yaw, 0.0F), RtsConfig.freeLook);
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
                input.setWalkLookTarget(new Rotation(yaw, 0.0F), new Rotation(yaw, 0.0F), RtsConfig.freeLook);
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

        // Bug #12: Execute temporary scaffolding / pillaring / bridging when path uses scaffold placement
        if (scaffoldCooldownTicks > 0) scaffoldCooldownTicks--;
        if ((allowPlace || RtsConfig.allowPathPlaceBlocks)
                && tryExecuteScaffoldPlacement(mc, input, src, dst, move)) {
            return;
        }

        // Check if current or destination feet/head has a closed hand-openable door/fence gate and open it legitimately
        if (tryOpenBlockingDoor(mc, input, src, dst)) {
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

        // Check step completion using velocity-adaptive arrival radius (tight <=0.24m on >=90-degree corners, half-slab Y aware)
        boolean isFinalNode = (index + 1 >= path.length() - 1);
        double arrivalRad = MobilityMath.computeSegmentArrivalRadius(path, index, horizSpeed, highSpeedMode);
        boolean yMatched = MobilityMath.isYMatchedForStep(feetY, feet.y, dst.y);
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
        if (move == MoveType.PILLAR_UP) {
            input.setLookTarget(new Rotation(desiredYaw, desiredPitch), RtsConfig.freeLook);
        } else {
            float[] smoothVis = MobilityMath.computeSmoothVisualLookAhead(
                    path, index, player.posX, feetY, player.posZ);
            float visYaw = (Math.abs(smoothVis[0]) < 1e-4F && path.length() <= index + 2) ? desiredYaw : smoothVis[0];
            input.setWalkLookTarget(
                    new Rotation(desiredYaw, desiredPitch),
                    new Rotation(visYaw, smoothVis[1]),
                    RtsConfig.freeLook);
        }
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

        // Jump ONLY when ascending (dst.y > src.y or deep dip > 0.58m; never jump on bottom slabs or flat 2-block walls!)
        boolean hasStep = player.stepHeight >= 1.0F;
        boolean needAscendJump = ((dst.y > src.y && dst.y > feetY + 0.1D) || (dst.y - feetY > 0.58D)) && !nearFarmland;
        if (needAscendJump) {
            // Never sprint/boost during 1-block ascents with Quantum/High-Jump Boots (avoids ceiling bonks!)
            if (mob.hasHighJumpBoots) {
                input.setInput(Input.SPRINT, false);
            }
            if (MobilityMath.shouldJumpForStep(src.y, dst.y, feetY, player.onGround,
                    player.isInWater(), player.isOnLadder(), hasStep, nearFarmland,
                    player.isCollidedHorizontally, horizDistSq)) {
                input.setInput(Input.JUMP, true);
            } else if (mob.canJetpackFly && !player.onGround && feetY < dst.y - 0.05 && player.motionY < 0.12) {
                // Non-creative jetpack / AdvNano / Copter assist onto elevated ledge
                input.setInput(Input.JUMP, true);
            }
        } else if (player.isInWater() && feetY < dst.y + 0.2) {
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

    /**
     * Bug #12: Executes legit survival-mode pillaring ({@link MoveType#PILLAR_UP}) and step/bridge scaffolding
     * ({@link MoveType#TRAVERSE}/{@link MoveType#ASCEND} over air) using disposable blocks (dirt/cobblestone/scaffolding).
     */
    private boolean tryExecuteScaffoldPlacement(Minecraft mc, InputOverrideHandler input,
                                                BlockPos3 src, BlockPos3 dst, MoveType move) {
        EntityPlayerSP player = mc.thePlayer;
        if (player == null || mc.theWorld == null) return false;

        // Case 1: Pillar straight up (dst == src.up() without ladder/water)
        if (move == MoveType.PILLAR_UP && !player.isOnLadder() && !player.isInWater()) {
            Block atSrc = mc.theWorld.getBlock(src.x, src.y, src.z);
            boolean srcAlreadySolid = atSrc != null && !atSrc.isAir(mc.theWorld, src.x, src.y, src.z)
                    && atSrc.getMaterial().blocksMovement();
            if (srcAlreadySolid) {
                return false; // Already pillared up onto dst!
            }
            int slot = findScaffoldSlotInInventory(mc);
            if (slot < 0) return false;
            if (!equipScaffoldSlot(mc, slot)) return true;

            // Center horizontally over src before jumping & placing under feet
            double cx = src.x + 0.5;
            double cz = src.z + 0.5;
            double dx = cx - player.posX;
            double dz = cz - player.posZ;
            if (dx * dx + dz * dz > 0.14 * 0.14) {
                float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                input.setLookTarget(new Rotation(yaw, 0.0F), false);
                input.setInput(Input.MOVE_FORWARD, true);
                input.setInput(Input.SNEAK, true);
                return true;
            }
            // Look straight down at top face of block below src, jump, and right-click when feet clear src.y + 0.92
            input.setLookTarget(new Rotation(player.rotationYaw, 88.0F), false);
            input.setInput(Input.MOVE_FORWARD, false);
            input.setInput(Input.JUMP, true);
            double feetY = player.boundingBox != null ? player.boundingBox.minY : (player.posY - player.yOffset);
            if (feetY >= src.y + 0.92 && scaffoldCooldownTicks == 0) {
                net.minecraft.item.ItemStack held = player.inventory.getCurrentItem();
                if (held != null && held.getItem() instanceof net.minecraft.item.ItemBlock) {
                    net.minecraft.util.Vec3 hitVec = net.minecraft.util.Vec3.createVectorHelper(
                            src.x + 0.5, src.y, src.z + 0.5);
                    mc.playerController.onPlayerRightClick(player, mc.theWorld, held,
                            src.x, src.y - 1, src.z, 1, hitVec);
                    player.swingItem();
                    scaffoldCooldownTicks = 4;
                }
            }
            return true;
        }

        // Case 2: Bridge / Ascend step block at dst.down() when floor beneath dst is currently air/replaceable
        if (move != MoveType.PILLAR_UP && move != MoveType.DOWNWARD
                && move != MoveType.FLIGHT_UP && move != MoveType.FLIGHT_DOWN
                && move != MoveType.ELEVATOR_UP && move != MoveType.ELEVATOR_DOWN
                && (dst.y == src.y || dst.y == src.y + 1)) {
            BlockPos3 floorPos = dst.down();
            Block fb = mc.theWorld.getBlock(floorPos.x, floorPos.y, floorPos.z);
            boolean floorSolid = fb != null && !fb.isAir(mc.theWorld, floorPos.x, floorPos.y, floorPos.z)
                    && fb.getMaterial().blocksMovement();
            if (floorSolid) return false;

            com.gtnhrts.projection.ProjectionManager.SupportAnchor anchor =
                    com.gtnhrts.projection.ProjectionManager.findSupportFace(mc.theWorld, floorPos, null);
            if (anchor == null) return false;
            int slot = findScaffoldSlotInInventory(mc);
            if (slot < 0) return false;
            if (!equipScaffoldSlot(mc, slot)) return true;

            net.minecraft.util.Vec3 eye = InputOverrideHandler.getEyePosition(player);
            net.minecraft.util.Vec3 hitVec = net.minecraft.util.Vec3.createVectorHelper(
                    anchor.supportPos.x + 0.5 - anchor.fromTargetToSupport.offsetX * 0.5,
                    anchor.supportPos.y + 0.5 - anchor.fromTargetToSupport.offsetY * 0.5,
                    anchor.supportPos.z + 0.5 - anchor.fromTargetToSupport.offsetZ * 0.5);
            Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, hitVec.xCoord, hitVec.yCoord, hitVec.zCoord);
            input.setLookTarget(rot, false);
            input.setInput(Input.SNEAK, true);
            input.setInput(Input.MOVE_FORWARD, false);
            if (scaffoldCooldownTicks == 0) {
                net.minecraft.item.ItemStack held = player.inventory.getCurrentItem();
                if (held != null && held.getItem() instanceof net.minecraft.item.ItemBlock) {
                    player.rotationYaw = rot.yaw;
                    player.rotationPitch = rot.pitch;
                    mc.playerController.onPlayerRightClick(player, mc.theWorld, held,
                            anchor.supportPos.x, anchor.supportPos.y, anchor.supportPos.z, anchor.sideHit, hitVec);
                    player.swingItem();
                    scaffoldCooldownTicks = 4;
                }
            }
            return true;
        }
        return false;
    }

    private boolean equipScaffoldSlot(Minecraft mc, int invSlot) {
        if (invSlot < 9) {
            mc.thePlayer.inventory.currentItem = invSlot;
            mc.playerController.updateController();
            return true;
        }
        if (scaffoldCooldownTicks == 0) {
            com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(mc, invSlot, 8);
            scaffoldCooldownTicks = 3;
        }
        return false;
    }

    private boolean tryOpenBlockingDoor(Minecraft mc, InputOverrideHandler input, BlockPos3 src, BlockPos3 dst) {
        if (doorClickCooldown > 0) return false;
        BlockPos3[] check = {src, src.up(), dst, dst.up()};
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
                    if (mc.thePlayer.inventory.currentItem != slot) {
                        mc.thePlayer.inventory.currentItem = slot;
                        if (mc.playerController != null) {
                            mc.playerController.updateController();
                        }
                    }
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
