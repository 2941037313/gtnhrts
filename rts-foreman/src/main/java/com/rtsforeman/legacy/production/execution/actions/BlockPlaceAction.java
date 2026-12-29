package com.rtsforeman.legacy.production.execution.actions;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.building.construction.CreativeBuildMode;
import com.rtsforeman.legacy.building.projection.GhostProjection;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import com.rtsforeman.legacy.building.projection.ProjectionMath;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.api.Goals;
import com.rtsforeman.legacy.navigation.api.Rotation;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.navigation.pathing.PathExecutor;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.client.C03PacketPlayer;
import net.minecraft.network.play.client.C0BPacketEntityAction;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.List;

/**
 * 由导航系统驱动的 100% 合法生存模式实体方块/机器放置动作。
 *
 * <p>绝不在服务端瞬移玩家或凭空刷出方块。引导玩家走到原版合法触及距离内（严格站立在目标方块碰撞箱之外），
 * 通过标准 {@code windowClick(MODE_HOTBAR_SWAP)} 将方块从背包换至快捷栏，根据期望的机器朝向旋转玩家水平视角（yaw），
 * 对着可交互容器/机器依附面放置时自动按住潜行键，并执行原汁原味的 {@code playerController.onPlayerRightClick}。</p>
 */
public final class BlockPlaceAction implements IExecutionStep {
    private enum Phase {
        INIT,
        WALKING,
        PLACING,
        VERIFYING,
        ORIENTING
    }

    private static final int TARGET_HOTBAR_SLOT = 8; // 默认选用最后一个快捷栏槽位（8 号槽），避免顶掉玩家放在 0 号槽的稿子
    private static final int MAX_PLACE_RETRIES = 4;
    /** 单个目标方块最多尝试切换无遮挡外部放置站位的次数上限（[FIX-006]）。 */
    private static final int MAX_VANTAGE_RETRIES = 5;

    private final GhostProjection projection;
    private Phase phase = Phase.INIT;
    private boolean triedRelaxedSide;
    private boolean triedScaffoldPath;
    /** 已尝试过寻路或放置失败的候选站位集合，避免在同一受阻格原地死循环重选。 */
    private final java.util.Set<BlockPos3> triedVantages = new java.util.HashSet<>();
    /** 首个高于玩家当前脚下高度的有效站位（供徒步不可达时开启自动垫脚搭架直达使用，[FIX-006]）。 */
    private BlockPos3 firstElevatedVantage;
    private int placeRetries;
    private int swapRetries;
    private int verifyTicks;
    private int swapWaitTicks;
    private int orientAttempts;
    private int equipAttempts;
    private boolean orientWalking;
    private int orientWaitTicks;
    private String failureReason = "";

    public BlockPlaceAction(GhostProjection projection) {
        this.projection = projection;
    }

    public GhostProjection getProjection() {
        return projection;
    }

    public BlockPos3 getTargetPos() {
        return projection.pos;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = RtsI18n.tr("gtnhrts.place.not_in_world", "Player not in world");
            return Status.FAILED;
        }

        BlockPos3 pos = projection.pos;
        boolean verifying = phase == Phase.VERIFYING || phase == Phase.ORIENTING;
        boolean sameType = ProjectionManager.matchesWorldBlock(mc.theWorld, pos, projection.prototype);
        if (!verifying && sameType) {
            if (phase == Phase.WALKING) NavigationEngine.get().cancel();
            phase = Phase.VERIFYING;
            verifyTicks = 0;
            verifying = true;
        }
        Block existing = mc.theWorld.getBlock(pos.x, pos.y, pos.z);
        if (!verifying && existing != null && !existing.isAir(mc.theWorld, pos.x, pos.y, pos.z)
                && !existing.isReplaceable(mc.theWorld, pos.x, pos.y, pos.z)) {
            failureReason = RtsI18n.trf("gtnhrts.place.obstructed",
                    "Target position @(%d,%d,%d) is occupied", pos.x, pos.y, pos.z);
            return Status.FAILED;
        }

        switch (phase) {
            case INIT: {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                if (findItemSlotInInventory(mc.thePlayer) < 0 && !CreativeBuildMode.isActive(mc)) {
                    // S6：创造模式免材料建造由 tickPlacing 临时借用快捷栏槽位放原型（放完立刻还原），
                    // 所以创造模式里背包没有该物品不是缺料失败。
                    failureReason = RtsI18n.trf("gtnhrts.place.missing_item",
                            "Item %s not in inventory", projection.itemKey.displayName);
                    return Status.FAILED;
                }
                ProjectionManager.SupportAnchor support = ProjectionManager.findSupportFace(mc.theWorld, pos, projection.prototype);
                if (support == null) {
                    failureReason = RtsI18n.trf("gtnhrts.place.no_support",
                            "No adjacent solid support block at (%d,%d,%d)", pos.x, pos.y, pos.z);
                    return Status.FAILED;
                }
                ProjectionManager.SupportAnchor inPlaceSupport = resolveImmediateInPlaceSupport(mc, pos, support);
                if (inPlaceSupport != null) {
                    // 当前已处于合法放置距离内 + 视线无遮挡 + 玩家碰撞箱不与目标重叠：
                    // 在第 1 tick 直接原地放置，无需调用 NavigationEngine.setGoalAndPath！
                    phase = Phase.PLACING;
                    return tickPlacing(mc, pos, inPlaceSupport);
                }
                // [FIX-006]：原地无法直接放置时，综合全部合法支撑面预先挑选射线无遮挡且不会把玩家砌进多方块封闭空腔的外部站位
                List<ProjectionManager.SupportAnchor> allSupports =
                        ProjectionManager.findAllSupportFaces(mc.theWorld, pos, projection.prototype);
                ForgeDirection pref = projection.getDesiredFacing();
                BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                boolean excludeFeet = playerOverlapsTarget(mc, pos)
                        || isCurrentPositionEntombmentProne(mc, pos)
                        || Goals.placeBlock(pos, pref).isInGoal(feet.x, feet.y, feet.z)
                        || Goals.placeBlock(pos, ForgeDirection.UNKNOWN).isInGoal(feet.x, feet.y, feet.z);
                BlockPos3 clearVantage = findBestUnobstructedPlaceVantage(
                        mc, pos, allSupports, pref, triedVantages, excludeFeet);
                if (clearVantage != null) {
                    triedVantages.add(clearVantage);
                    if (firstElevatedVantage == null && clearVantage.y > feet.y) {
                        firstElevatedVantage = clearVantage;
                    }
                    NavigationEngine.get().setGoalAndPath(Goals.block(clearVantage));
                    phase = Phase.WALKING;
                    return Status.RUNNING;
                }
                NavigationEngine.get().setGoalAndPath(Goals.placeBlock(pos, pref));
                phase = Phase.WALKING;
                return Status.RUNNING;
            }

            case WALKING: {
                ProjectionManager.SupportAnchor primary = ProjectionManager.findSupportFace(mc.theWorld, pos, projection.prototype);
                ProjectionManager.SupportAnchor reachable = primary != null ? resolveImmediateInPlaceSupport(mc, pos, primary) : null;
                if (reachable != null) {
                    NavigationEngine.get().cancel();
                    phase = Phase.PLACING;
                    return tickPlacing(mc, pos, reachable);
                }
                NavigationEngine.State st = NavigationEngine.get().getState();
                if (st == NavigationEngine.State.ARRIVED) {
                    List<ProjectionManager.SupportAnchor> allSupports =
                            ProjectionManager.findAllSupportFaces(mc.theWorld, pos, projection.prototype);
                    BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    if (!allSupports.isEmpty() && triedVantages.size() < MAX_VANTAGE_RETRIES) {
                        // 优先挑选经过真实射线无遮挡（LOS）与空腔防自封验证的正交外部站位，
                        // 并严格排除当前被遮挡或位于封闭腔体内的脚下格！
                        BlockPos3 vantage = findBestUnobstructedPlaceVantage(
                                mc, pos, allSupports, projection.getDesiredFacing(), triedVantages, true);
                        if (vantage != null) {
                            triedVantages.add(vantage);
                            if (firstElevatedVantage == null && vantage.y > feet.y) {
                                firstElevatedVantage = vantage;
                            }
                            NavigationEngine.get().setGoalAndPath(Goals.block(vantage));
                            return Status.RUNNING;
                        }
                    }
                    // 若当前脚下尚未处于宽松方向目标范围内，则放宽朝向限制再尝试一次近邻寻路
                    if (!triedRelaxedSide
                            && !Goals.placeBlock(pos, ForgeDirection.UNKNOWN).isInGoal(feet.x, feet.y, feet.z)) {
                        triedRelaxedSide = true;
                        NavigationEngine.get().setGoalAndPath(Goals.placeBlock(pos, ForgeDirection.UNKNOWN));
                        return Status.RUNNING;
                    }
                    if (!triedScaffoldPath && PathExecutor.hasScaffoldBlock(mc)) {
                        // Bug #12 + [FIX-006]：目标位于高处或地面无视线 -> 开启自动垫脚搭架前往高处有效站位！
                        triedScaffoldPath = true;
                        if (firstElevatedVantage != null) {
                            NavigationEngine.get().setGoalAndPath(Goals.block(firstElevatedVantage), false, true);
                        } else {
                            NavigationEngine.get().setGoalAndPath(Goals.placeBlock(pos, ForgeDirection.UNKNOWN), false, true);
                        }
                        return Status.RUNNING;
                    }
                    failureReason = RtsI18n.trf("gtnhrts.place.out_of_reach",
                            "Arrived near (%d,%d,%d) but cannot reach placement face", pos.x, pos.y, pos.z);
                    return Status.FAILED;
                }
                if (st == NavigationEngine.State.FAILED) {
                    // 当前候选站位寻路失败时，依次轮换其余未尝试过的无遮挡外部安全站位
                    List<ProjectionManager.SupportAnchor> allSupports =
                            ProjectionManager.findAllSupportFaces(mc.theWorld, pos, projection.prototype);
                    BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    if (!allSupports.isEmpty() && triedVantages.size() < MAX_VANTAGE_RETRIES) {
                        BlockPos3 nextVantage = findBestUnobstructedPlaceVantage(
                                mc, pos, allSupports, projection.getDesiredFacing(), triedVantages, true);
                        if (nextVantage != null) {
                            triedVantages.add(nextVantage);
                            if (firstElevatedVantage == null && nextVantage.y > feet.y) {
                                firstElevatedVantage = nextVantage;
                            }
                            NavigationEngine.get().setGoalAndPath(Goals.block(nextVantage));
                            return Status.RUNNING;
                        }
                    }
                    if (!triedRelaxedSide && projection.getDesiredFacing() != ForgeDirection.UNKNOWN) {
                        triedRelaxedSide = true;
                        NavigationEngine.get().setGoalAndPath(Goals.placeBlock(pos, ForgeDirection.UNKNOWN));
                        return Status.RUNNING;
                    }
                    if (!triedScaffoldPath && PathExecutor.hasScaffoldBlock(mc)) {
                        // Bug #12 + [FIX-006]：常规步行无法到达高处站位（如 3x3x3 顶盖 y=7） -> 开启垫脚搭架直达该站位！
                        triedScaffoldPath = true;
                        if (firstElevatedVantage != null) {
                            NavigationEngine.get().setGoalAndPath(Goals.block(firstElevatedVantage), false, true);
                        } else {
                            NavigationEngine.get().setGoalAndPath(Goals.placeBlock(pos, ForgeDirection.UNKNOWN), false, true);
                        }
                        return Status.RUNNING;
                    }
                    failureReason = RtsI18n.trf("gtnhrts.place.path_failed",
                            "Cannot path to placement site (%d,%d,%d): %s",
                            pos.x, pos.y, pos.z, NavigationEngine.get().getLastFailureReason());
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case PLACING: {
                return tickPlacing(mc, pos, null);
            }

            case VERIFYING: {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                verifyTicks++;
                if (sameType) {
                    // 等待机型、朝向分别同步。普通蓝图另由 BlueprintAssemblyAction 处理配置。
                    if (projection.setup == null && projection.getDesiredFacing() != ForgeDirection.UNKNOWN
                            && mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)
                            instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
                        orientWaitTicks = 4;
                        phase = Phase.ORIENTING;
                        return Status.RUNNING;
                    }
                    ProjectionManager.triggerConfirmAnim(pos, projection.prototype);
                    return Status.DONE;
                }
                if (existing != null && !existing.isAir(mc.theWorld, pos.x, pos.y, pos.z)
                        && !existing.isReplaceable(mc.theWorld, pos.x, pos.y, pos.z)) {
                    if (verifyTicks < 30) return Status.RUNNING;
                    failureReason = "已出现方块，但未确认目标机型 @" + pos;
                    return Status.FAILED;
                }
                if (verifyTicks >= 8) {
                    placeRetries++;
                    if (placeRetries >= MAX_PLACE_RETRIES) {
                        failureReason = RtsI18n.trf("gtnhrts.place.verify_failed",
                                "Placement of %s @(%d,%d,%d) was rejected by server",
                                projection.itemKey.displayName, pos.x, pos.y, pos.z);
                        return Status.FAILED;
                    }
                    // 若玩家碰撞箱与目标格重叠则先退开半步，否则直接重试放置
                    phase = Phase.PLACING;
                }
                return Status.RUNNING;
            }

            case ORIENTING: {
                ForgeDirection desired = projection.getDesiredFacing();
                if (orientWaitTicks > 0) {
                    orientWaitTicks--;
                    return Status.RUNNING;
                }
                if (!sameType) {
                    failureReason = "调整朝向时目标方块已变化 @" + pos;
                    return Status.FAILED;
                }
                var state = ProjectionManager.facingState(mc.theWorld, pos, desired);
                if (state == ProjectionManager.FacingState.READY) {
                    if (orientWalking) NavigationEngine.get().cancel();
                    ProjectionManager.triggerConfirmAnim(pos, projection.prototype);
                    return Status.DONE;
                }
                if (state == ProjectionManager.FacingState.WAIT && ++verifyTicks < 30) return Status.RUNNING;
                if (state != ProjectionManager.FacingState.TURN || orientAttempts >= 3
                        || !com.rtsforeman.legacy.world.StorageAccessConfig.get().isMachinePartPermitted(pos)) {
                    failureReason = "无法确认或调整机器朝向 " + desired + " @" + pos;
                    return Status.FAILED;
                }
                if (!WrenchConnectAction.matchesTool(mc.thePlayer.getCurrentEquippedItem(), false)) {
                    if (++equipAttempts > 3 || !WrenchConnectAction.equipTool(mc, false)) {
                        failureReason = "调整机器朝向需要可用的 GT 扳手 @" + pos;
                        return Status.FAILED;
                    }
                    orientWaitTicks = 2;
                    return Status.RUNNING;
                }
                WrenchConnectAction.ClickTarget click = WrenchConnectAction.findWrenchClickTarget(mc, pos, desired);
                if (click == null) {
                    if (!orientWalking) {
                        NavigationEngine.get().setGoalAndPath(Goals.getToBlock(pos));
                        orientWalking = true;
                        return Status.RUNNING;
                    }
                    var nav = NavigationEngine.get().getState();
                    if (nav != NavigationEngine.State.ARRIVED && nav != NavigationEngine.State.FAILED
                            && nav != NavigationEngine.State.IDLE) return Status.RUNNING;
                    failureReason = "无法触及机器调向面 @" + pos;
                    return Status.FAILED;
                }
                if (orientWalking) {
                    NavigationEngine.get().cancel();
                    orientWalking = false;
                }
                EntityPlayerSP player = mc.thePlayer;
                Vec3 eye = InputOverrideHandler.getEyePosition(player);
                Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord,
                        click.hitVec.xCoord, click.hitVec.yCoord, click.hitVec.zCoord);
                NavigationEngine.get().input().faceInteraction(player, rot);
                if (mc.getNetHandler() != null) {
                    mc.getNetHandler().addToSendQueue(new C03PacketPlayer.C05PacketPlayerLook(
                            rot.yaw, rot.pitch, player.onGround));
                }
                ItemStack held = player.getCurrentEquippedItem();
                boolean ok = mc.playerController.onPlayerRightClick(
                        player, mc.theWorld, held,
                        pos.x, pos.y, pos.z,
                        click.clickedFace.ordinal(), click.hitVec);
                if (ok) player.swingItem();
                orientAttempts++;
                orientWaitTicks = 4;
                GtnhRtsMod.LOG.info("[BlockPlace] Wrench-orienting {} @{} -> {} (attempt {}, ok={})",
                        projection.itemKey.displayName, pos, desired, orientAttempts, ok);
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private Status tickPlacing(Minecraft mc, BlockPos3 pos, ProjectionManager.SupportAnchor preVerifiedSupport) {
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        if (swapWaitTicks > 0) {
            swapWaitTicks--;
            return Status.RUNNING;
        }
        int equipRes = equipItemToHotbar(mc);
        CreativeBuildMode.Borrow creativeBorrow = null;
        if (equipRes < 0) {
            // S6：创造模式免材料建造——背包没有该物品时，临时借当前快捷栏槽位放一个原型，
            // 本次右键放置结束后（同一 tick 的 finally）立即把客户端/服务端槽位还原为原物品。
            creativeBorrow = CreativeBuildMode.borrowForPlacement(mc, projection);
            if (creativeBorrow == null) {
                failureReason = RtsI18n.trf("gtnhrts.place.missing_item",
                        "Item %s not in inventory", projection.itemKey.displayName);
                return Status.FAILED;
            }
            equipRes = 0;
        }
        try {
            if (equipRes == 1) {
                swapRetries++;
                if (swapRetries > 6) {
                    failureReason = RtsI18n.trf("gtnhrts.place.swap_failed",
                            "Failed to swap %s into hotbar", projection.itemKey.displayName);
                    return Status.FAILED;
                }
                // 快捷栏交换 windowClick 后等待 2 tick，确保内置/远程服务端已完成新装备方块的同步！
                swapWaitTicks = 2;
                return Status.RUNNING;
            }
            swapRetries = 0;
            ProjectionManager.SupportAnchor support = preVerifiedSupport;
            if (support == null) {
                ProjectionManager.SupportAnchor primary = ProjectionManager.findSupportFace(mc.theWorld, pos, projection.prototype);
                if (primary == null) {
                    failureReason = RtsI18n.trf("gtnhrts.place.no_support",
                            "No adjacent solid support block at (%d,%d,%d)", pos.x, pos.y, pos.z);
                    return Status.FAILED;
                }
                support = resolveImmediateInPlaceSupport(mc, pos, primary);
            }
            if (support == null) {
                // 放置阶段重验发现当前站位失去支撑面视线时，优先切往下一个未尝试的无遮挡安全站位
                List<ProjectionManager.SupportAnchor> allSupports =
                        ProjectionManager.findAllSupportFaces(mc.theWorld, pos, projection.prototype);
                BlockPos3 vantage = triedVantages.size() < MAX_VANTAGE_RETRIES
                        ? findBestUnobstructedPlaceVantage(
                                mc, pos, allSupports, projection.getDesiredFacing(), triedVantages, true)
                        : null;
                if (vantage != null) {
                    triedVantages.add(vantage);
                    NavigationEngine.get().setGoalAndPath(Goals.block(vantage));
                } else {
                    NavigationEngine.get().setGoalAndPath(Goals.placeBlock(pos, ForgeDirection.UNKNOWN));
                }
                phase = Phase.WALKING;
                return Status.RUNNING;
            }

            executeVanillaPlace(mc, support);
            verifyTicks = 0;
            phase = Phase.VERIFYING;
            return Status.RUNNING;
        } finally {
            if (creativeBorrow != null) creativeBorrow.restore(mc);
        }
    }

    /**
     * 纯 Java 可无头测试的可交互依附面识别与支撑面优选策略（FIX-063 / BUG-063）：
     * <ul>
     *   <li>凡携带 {@code TileEntity} / {@code hasTileEntity(meta)} 或类名/注册名命中工作台、箱子、熔炉、仓室、机器、红石元件等交互特征的依附方块，
     *       贴面放置时均必须执行客户端+服务端双端同步潜行右键（Shift+Right-Click）；</li>
     *   <li>普通方块/外壳/线圈选支撑面时，优先选用无 GUI 的纯实体支撑面（如地面、石块、隔热机械方块、加热线圈），
     *       仅在四周无普通实体面时才回退依附带 GUI 的机器/仓室面并自动潜行放置；</li>
     *   <li>GT6 管道/线缆（{@code preferGtNeighbor == true}）保持优先依附相邻 GT 方块以触发放置即自动连通。</li>
     * </ul>
     */
    public static final class InteractiveSupportPolicy {
        private InteractiveSupportPolicy() {}

        public static boolean requiresSneakForSupport(boolean hasTileEntity,
                                                      boolean blockHasTileEntityMeta,
                                                      String blockClassSimpleName,
                                                      String blockRegistryId) {
            if (hasTileEntity || blockHasTileEntityMeta) {
                return true;
            }
            String cls = blockClassSimpleName != null
                    ? blockClassSimpleName.toLowerCase(java.util.Locale.ROOT) : "";
            String reg = blockRegistryId != null
                    ? blockRegistryId.toLowerCase(java.util.Locale.ROOT) : "";
            return cls.contains("workbench") || reg.endsWith(":crafting_table") || cls.contains("craft")
                    || cls.contains("chest") || cls.contains("furnace") || cls.contains("door")
                    || cls.contains("trapdoor") || cls.contains("gate") || cls.contains("anvil")
                    || cls.contains("button") || cls.contains("lever") || cls.contains("machine")
                    || cls.contains("bed") || cls.contains("repeater") || cls.contains("comparator")
                    || cls.contains("diode") || cls.contains("cauldron") || cls.contains("jukebox")
                    || cls.contains("noteblock") || cls.contains("hopper") || cls.contains("dispenser")
                    || cls.contains("dropper") || cls.contains("container") || cls.contains("drawer")
                    || cls.contains("barrel") || cls.contains("tank") || cls.contains("hatch")
                    || cls.contains("controller");
        }

        public static java.util.List<Integer> orderCandidateSupports(boolean preferGtNeighbor,
                                                                     int[] candidateIndices,
                                                                     boolean[] isSolidCandidate,
                                                                     boolean[] isInteractiveOrTileCandidate,
                                                                     boolean[] isGtNeighborCandidate) {
            if (candidateIndices == null || isSolidCandidate == null) {
                return java.util.Collections.emptyList();
            }
            int n = Math.min(candidateIndices.length, isSolidCandidate.length);
            java.util.List<Integer> gtPreferred = new java.util.ArrayList<>(n);
            java.util.List<Integer> plainSolid = new java.util.ArrayList<>(n);
            java.util.List<Integer> interactiveSolid = new java.util.ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                if (!isSolidCandidate[i]) continue;
                boolean isGt = isGtNeighborCandidate != null && i < isGtNeighborCandidate.length && isGtNeighborCandidate[i];
                boolean isInter = isInteractiveOrTileCandidate != null
                        && i < isInteractiveOrTileCandidate.length && isInteractiveOrTileCandidate[i];
                if (preferGtNeighbor && isGt) {
                    gtPreferred.add(candidateIndices[i]);
                } else if (!isInter) {
                    plainSolid.add(candidateIndices[i]);
                } else {
                    interactiveSolid.add(candidateIndices[i]);
                }
            }
            java.util.List<Integer> ordered = new java.util.ArrayList<>(
                    gtPreferred.size() + plainSolid.size() + interactiveSolid.size());
            ordered.addAll(gtPreferred);
            ordered.addAll(plainSolid);
            ordered.addAll(interactiveSolid);
            return ordered;
        }
    }

    /** 可无头测试的纯 Java 站位点过滤器：防止玩家碰撞箱（AABB）自重叠引发死锁。 */
    public static final class VantageLogic {
        private VantageLogic() {}

        public static boolean candidateOverlapsTarget(int sx, int sy, int sz, int tx, int ty, int tz) {
            return sx == tx && sz == tz && (sy == ty || sy + 1 == ty);
        }

        /**
         * 当玩家站在相邻方块边缘、其 0.6 宽的碰撞箱（AABB）正与 {@code targetPos} 相交时，
         * 绝不能再次选中玩家当前脚下的整数坐标格（否则导航系统的 {@code GoalBlock(feet)}
         * 会瞬间判定 {@code ARRIVED} 到达，导致玩家寸步不移卡死在碰撞箱内）。
         */
        public static boolean shouldExcludeFeetTile(boolean playerCurrentlyOverlapsTarget,
                                                    int sx, int sy, int sz,
                                                    int feetX, int feetY, int feetZ) {
            return playerCurrentlyOverlapsTarget && sx == feetX && sy == feetY && sz == feetZ;
        }

        /**
         * 可无头测试的纯逻辑判断：检查第 1 tick 是否满足原地直接放置条件而无需调用
         * {@code NavigationEngine.setGoalAndPath}。
         */
        public static boolean shouldPlaceImmediatelyOnTick1(boolean canPlaceInPlace, int inventorySlot) {
            return canPlaceInPlace && inventorySlot >= 0 && inventorySlot < 9;
        }

        /**
         * 纯 Java 无头可测试的放置站位点评分器（越低越优；不合法或视线受阻时返回 {@link Double#POSITIVE_INFINITY}）：
         * <ul>
         *   <li>当当前站位视线受阻（{@code excludeCurrentFeet == true}）时，严格剔除玩家当前脚下格 {@code (fx, fy, fz)}，
         *       防止对角受阻位（如 {@code (311,4,-285)}）因 {@code distSq == 0} 被反复重选导致假到达报错；</li>
         *   <li>仅接纳至少对一个有效支撑面满足触及半径且射线无遮挡（{@code hasUnobstructedSupportLos}）的站位；</li>
         *   <li>大幅优待正交相邻站位（{@code |dx| + |dz| == 1}）以及与机器期望正面朝向一致的正前方站位（如 {@code (313,4,-286)}）。</li>
         * </ul>
         */
        public static double scorePlaceVantage(int sx, int sy, int sz,
                                               int tx, int ty, int tz,
                                               int fx, int fy, int fz,
                                               int prefDx, int prefDz,
                                               boolean excludeCurrentFeet,
                                               boolean alreadyTried,
                                               boolean withinReach,
                                               boolean hasUnobstructedSupportLos) {
            return scorePlaceVantage(
                    sx, sy, sz, tx, ty, tz, fx, fy, fz, prefDx, prefDz,
                    excludeCurrentFeet, alreadyTried, withinReach, hasUnobstructedSupportLos,
                    true, false, false, 0);
        }

        /**
         * 支持待建虚影投影空腔防自封（[FIX-006]）的完整站位评分器：
         * <ul>
         *   <li>若 {@code hasFutureEscapeRoute == false}（例如 {@code 3x3x3} 焦炉或砖高炉的空心中心 {@code (312,5,-279)}），
         *       直接返回 {@link Double#POSITIVE_INFINITY} 彻底否决，绝不把玩家砌进封闭空腔；</li>
         *   <li>重罚与其它待建虚影重叠（{@code overlapsPendingProjection}）、三面/四面被待建墙体围合
         *       （{@code futureBlockedHorizontalExits >= 3}）以及位于多方块水平投影底座内部（{@code insidePendingFootprint}）的站位，
         *       优先引导玩家站在结构外部地面安全施工。</li>
         * </ul>
         */
        public static double scorePlaceVantage(int sx, int sy, int sz,
                                               int tx, int ty, int tz,
                                               int fx, int fy, int fz,
                                               int prefDx, int prefDz,
                                               boolean excludeCurrentFeet,
                                               boolean alreadyTried,
                                               boolean withinReach,
                                               boolean hasUnobstructedSupportLos,
                                               boolean hasFutureEscapeRoute,
                                               boolean overlapsPendingProjection,
                                               boolean insidePendingFootprint,
                                               int futureBlockedHorizontalExits) {
            return scorePlaceVantage(
                    sx, sy, sz, tx, ty, tz, fx, fy, fz, prefDx, prefDz,
                    excludeCurrentFeet, alreadyTried, withinReach, hasUnobstructedSupportLos,
                    hasFutureEscapeRoute, overlapsPendingProjection, insidePendingFootprint,
                    futureBlockedHorizontalExits, false);
        }

        /**
         * 在空腔防自封基础上进一步区分“可见纯实体无 GUI 支撑面”与“仅可见带 GUI 交互支撑面”的站位评分器（FIX-063）：
         * 当候选站位只能看到带 TileEntity/GUI 的机器或仓室支撑面时附加轻微惩罚，优先引导玩家站到能直视普通外壳/地面支撑面的一侧。
         */
        public static double scorePlaceVantage(int sx, int sy, int sz,
                                               int tx, int ty, int tz,
                                               int fx, int fy, int fz,
                                               int prefDx, int prefDz,
                                               boolean excludeCurrentFeet,
                                               boolean alreadyTried,
                                               boolean withinReach,
                                               boolean hasUnobstructedSupportLos,
                                               boolean hasFutureEscapeRoute,
                                               boolean overlapsPendingProjection,
                                               boolean insidePendingFootprint,
                                               int futureBlockedHorizontalExits,
                                               boolean onlyInteractiveSupportVisible) {
            if (!withinReach || !hasUnobstructedSupportLos || alreadyTried || !hasFutureEscapeRoute) {
                return Double.POSITIVE_INFINITY;
            }
            if (candidateOverlapsTarget(sx, sy, sz, tx, ty, tz)) {
                return Double.POSITIVE_INFINITY;
            }
            if (excludeCurrentFeet && sx == fx && sy == fy && sz == fz) {
                return Double.POSITIVE_INFINITY;
            }
            double travelDist = Math.sqrt(
                    (double) (sx - fx) * (sx - fx)
                            + (double) (sy - fy) * (sy - fy)
                            + (double) (sz - fz) * (sz - fz));
            double score = travelDist;
            int adx = Math.abs(sx - tx);
            int adz = Math.abs(sz - tz);
            if (adx + adz == 1 && Math.abs(sy - ty) <= 1) {
                score -= 6.0D;
            }
            if (prefDx != 0 || prefDz != 0) {
                if (sx == tx + prefDx && sz == tz + prefDz) {
                    score -= 4.0D;
                } else if ((sx - tx) * prefDx + (sz - tz) * prefDz > 0) {
                    score -= 1.5D;
                }
            }
            if (sy == ty) {
                score -= 1.0D;
            }
            if (overlapsPendingProjection) {
                score += 25.0D;
            }
            if (insidePendingFootprint) {
                score += 6.0D;
            }
            if (futureBlockedHorizontalExits >= 4) {
                score += 30.0D;
            } else if (futureBlockedHorizontalExits == 3) {
                score += 12.0D;
            }
            if (onlyInteractiveSupportVisible) {
                score += 1.5D;
            }
            return score;
        }
    }

    /**
     * [FIX-006]：判断玩家当前所站位置在放上 {@code targetPos}（连同待建虚影簇）后是否会丧失通往结构外部的步行逃生路径，
     * 防止在建造 3x3x3 焦炉、砖高炉等空心多方块时将玩家自身封死在内部空腔中。
     */
    private static boolean isCurrentPositionEntombmentProne(Minecraft mc, BlockPos3 targetPos) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return false;
        ProjectionManager.PendingClusterSnapshot cluster =
                ProjectionManager.get().snapshotPendingCluster(mc.theWorld);
        int minX = cluster.isEmpty() ? (targetPos != null ? targetPos.x : 0)
                : Math.min(cluster.minX, targetPos != null ? targetPos.x : cluster.minX);
        int minZ = cluster.isEmpty() ? (targetPos != null ? targetPos.z : 0)
                : Math.min(cluster.minZ, targetPos != null ? targetPos.z : cluster.minZ);
        int maxX = cluster.isEmpty() ? (targetPos != null ? targetPos.x : -1)
                : Math.max(cluster.maxX, targetPos != null ? targetPos.x : cluster.maxX);
        int maxZ = cluster.isEmpty() ? (targetPos != null ? targetPos.z : -1)
                : Math.max(cluster.maxZ, targetPos != null ? targetPos.z : cluster.maxZ);
        if (minX > maxX || minZ > maxZ) return false;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (feet.x < minX || feet.x > maxX || feet.z < minZ || feet.z > maxZ) {
            return false;
        }
        ProjectionMath.EnclosureSafetyPolicy.FutureObstacleQuery fq =
                ProjectionManager.createFutureObstacleQuery(mc.theWorld, cluster, targetPos);
        return !ProjectionMath.EnclosureSafetyPolicy.hasWalkableEscapeToExterior(
                feet.x, feet.y, feet.z, minX, minZ, maxX, maxZ, fq);
    }

    private static boolean playerOverlapsTarget(Minecraft mc, BlockPos3 targetPos) {
        EntityPlayerSP player = mc != null ? mc.thePlayer : null;
        if (player == null || targetPos == null || player.boundingBox == null) return false;
        AxisAlignedBB targetBox = AxisAlignedBB.getBoundingBox(
                targetPos.x, targetPos.y, targetPos.z,
                targetPos.x + 1.0, targetPos.y + 1.0, targetPos.z + 1.0);
        return player.boundingBox.intersectsWith(targetBox);
    }

    private ProjectionManager.SupportAnchor resolveImmediateInPlaceSupport(
            Minecraft mc, BlockPos3 targetPos, ProjectionManager.SupportAnchor primarySupport) {
        // [FIX-006]：一旦当前位置与目标碰撞箱重叠或放下方块后会把玩家封死在空腔内，严禁原地直接放置
        if (playerOverlapsTarget(mc, targetPos) || isCurrentPositionEntombmentProne(mc, targetPos)) {
            return null;
        }
        if (primarySupport != null && canPlaceFromCurrentPosition(mc, targetPos, primarySupport)) {
            return primarySupport;
        }
        List<ProjectionManager.SupportAnchor> allSupports =
                ProjectionManager.findAllSupportFaces(mc.theWorld, targetPos, projection.prototype);
        for (ProjectionManager.SupportAnchor alt : allSupports) {
            if (alt != null && canPlaceFromCurrentPosition(mc, targetPos, alt)) {
                return alt;
            }
        }
        return null;
    }

    private static boolean hasPlacementLineOfSight(Minecraft mc, Vec3 eye, BlockPos3 targetPos,
                                                   ProjectionManager.SupportAnchor support) {
        if (mc == null || mc.theWorld == null || eye == null || targetPos == null || support == null) {
            return false;
        }
        ForgeDirection faceDir = ForgeDirection.getOrientation(support.sideHit);
        Vec3 hitVec = computeFaceHitVec(support);
        // MC 1.7.10 中 World.rayTraceBlocks 会原地修改传入的起点 Vec3——务必传入防御性副本！
        Vec3 start1 = Vec3.createVectorHelper(eye.xCoord, eye.yCoord, eye.zCoord);
        Vec3 faceProbe = Vec3.createVectorHelper(
                hitVec.xCoord + faceDir.offsetX * 0.03D,
                hitVec.yCoord + faceDir.offsetY * 0.03D,
                hitVec.zCoord + faceDir.offsetZ * 0.03D);
        MovingObjectPosition mop1 = mc.theWorld.rayTraceBlocks(start1, faceProbe, false);
        if (mop1 == null) {
            return true;
        }
        if (mop1.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK) {
            if (mop1.blockX == targetPos.x && mop1.blockY == targetPos.y && mop1.blockZ == targetPos.z) {
                return true;
            }
            if (mop1.blockX == support.supportPos.x
                    && mop1.blockY == support.supportPos.y
                    && mop1.blockZ == support.supportPos.z
                    && mop1.sideHit == support.sideHit) {
                return true;
            }
        }
        // 针对高台边缘的回退射线检测：允许越过支撑方块上沿直接看到 targetPos 内部空间
        Vec3 start2 = Vec3.createVectorHelper(eye.xCoord, eye.yCoord, eye.zCoord);
        Vec3 targetCenter = Vec3.createVectorHelper(targetPos.x + 0.5D, targetPos.y + 0.5D, targetPos.z + 0.5D);
        MovingObjectPosition mop2 = mc.theWorld.rayTraceBlocks(start2, targetCenter, false);
        return mop2 == null || (mop2.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK
                && mop2.blockX == targetPos.x && mop2.blockY == targetPos.y && mop2.blockZ == targetPos.z);
    }

    private boolean canPlaceFromCurrentPosition(Minecraft mc, BlockPos3 targetPos, ProjectionManager.SupportAnchor support) {
        EntityPlayerSP player = mc.thePlayer;
        if (player == null || support == null) return false;

        // 1. 玩家碰撞箱绝不能与目标方块 AABB 相交（MC 原版禁止把实体方块塞进玩家身体里！）
        if (playerOverlapsTarget(mc, targetPos)) {
            return false;
        }

        // 2. 依附面点击点必须位于原版合法方块触及距离内且视线（LOS）无遮挡
        double reach = Math.max(3.5, (mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5) - 0.35);
        Vec3 eye = InputOverrideHandler.getEyePosition(player);
        Vec3 hitVec = computeFaceHitVec(support);
        double feetY = player.boundingBox != null ? player.boundingBox.minY : (player.posY - player.yOffset);
        double eyeHeight = eye.yCoord - feetY;
        if (!ProjectionMath.canPlaceImmediatelyInPlace(
                eye.xCoord, feetY, eye.zCoord, eyeHeight,
                targetPos.x, targetPos.y, targetPos.z,
                hitVec.xCoord, hitVec.yCoord, hitVec.zCoord,
                reach, true)) {
            return false;
        }
        return hasPlacementLineOfSight(mc, eye, targetPos, support);
    }

    /**
     * [FIX-006]：在目标方块周围搜索满足“可落脚 + 触及半径内对至少一个支撑面有真实无遮挡视线 + 具备外部逃生通道”的最佳外部施工站位。
     */
    private static BlockPos3 findBestUnobstructedPlaceVantage(Minecraft mc,
                                                              BlockPos3 targetPos,
                                                              List<ProjectionManager.SupportAnchor> allSupports,
                                                              ForgeDirection desiredFacing,
                                                              java.util.Set<BlockPos3> alreadyTried,
                                                              boolean excludeCurrentFeet) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null
                || targetPos == null || allSupports == null || allSupports.isEmpty()) {
            return null;
        }
        double reach = Math.max(3.45D, (mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5D) - 0.50D);
        double reachSq = reach * reach;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        boolean mustExcludeFeet = excludeCurrentFeet || playerOverlapsTarget(mc, targetPos);
        int prefDx = (desiredFacing != null && desiredFacing != ForgeDirection.UNKNOWN && desiredFacing.offsetY == 0)
                ? desiredFacing.offsetX : 0;
        int prefDz = (desiredFacing != null && desiredFacing != ForgeDirection.UNKNOWN && desiredFacing.offsetY == 0)
                ? desiredFacing.offsetZ : 0;

        ProjectionManager.PendingClusterSnapshot cluster =
                ProjectionManager.get().snapshotPendingCluster(mc.theWorld);
        int minProjX = cluster.isEmpty() ? targetPos.x : Math.min(cluster.minX, targetPos.x);
        int minProjZ = cluster.isEmpty() ? targetPos.z : Math.min(cluster.minZ, targetPos.z);
        int maxProjX = cluster.isEmpty() ? targetPos.x : Math.max(cluster.maxX, targetPos.x);
        int maxProjZ = cluster.isEmpty() ? targetPos.z : Math.max(cluster.maxZ, targetPos.z);
        ProjectionMath.EnclosureSafetyPolicy.FutureObstacleQuery futureQuery =
                ProjectionManager.createFutureObstacleQuery(mc.theWorld, cluster, targetPos);

        BlockPos3 best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        // 建设↔路径规划适配器：评分里的「走多远」用真实步行代价（BFS 步数），不是欧氏。
        com.rtsforeman.legacy.building.placement.LocalWalkNavAdapter reachNav =
                com.rtsforeman.legacy.building.placement.PlacementNavConfig.isReachEnabled()
                        ? com.rtsforeman.legacy.building.placement.LocalWalkNavAdapter.shared(mc.theWorld) : null;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dy = -4; dy <= 2; dy++) {
                    int sx = targetPos.x + dx;
                    int sy = targetPos.y + dy;
                    int sz = targetPos.z + dz;
                    if (sy < 1 || sy > 253) continue;
                    if (VantageLogic.candidateOverlapsTarget(sx, sy, sz, targetPos.x, targetPos.y, targetPos.z)) continue;
                    if (mustExcludeFeet && sx == feet.x && sy == feet.y && sz == feet.z) continue;
                    BlockPos3 candPos = new BlockPos3(sx, sy, sz);
                    if (alreadyTried != null && alreadyTried.contains(candPos)) continue;

                    // 站位点必须可落脚：sy-1 为实体非液体支撑方块，且 sy 与 sy+1 均可通行
                    Block below = mc.theWorld.getBlock(sx, sy - 1, sz);
                    if (below == null || below.isAir(mc.theWorld, sx, sy - 1, sz) || below.getMaterial().isLiquid()) continue;
                    Block b0 = mc.theWorld.getBlock(sx, sy, sz);
                    Block b1 = mc.theWorld.getBlock(sx, sy + 1, sz);
                    if (b0 != null && !b0.isAir(mc.theWorld, sx, sy, sz) && b0.getMaterial().blocksMovement()) continue;
                    if (b1 != null && !b1.isAir(mc.theWorld, sx, sy + 1, sz) && b1.getMaterial().blocksMovement()) continue;

                    Vec3 candEye = Vec3.createVectorHelper(sx + 0.5D, sy + 1.62D, sz + 0.5D);
                    boolean anyReach = false;
                    boolean anyClearLos = false;
                    boolean anyNonInteractiveClearLos = false;
                    for (ProjectionManager.SupportAnchor sup : allSupports) {
                        if (sup == null) continue;
                        Vec3 hitVec = computeFaceHitVec(sup);
                        double ddx = hitVec.xCoord - candEye.xCoord;
                        double ddy = hitVec.yCoord - candEye.yCoord;
                        double ddz = hitVec.zCoord - candEye.zCoord;
                        if (ddx * ddx + ddy * ddy + ddz * ddz <= reachSq) {
                            anyReach = true;
                            if (hasPlacementLineOfSight(mc, candEye, targetPos, sup)) {
                                anyClearLos = true;
                                if (!shouldSneakForSupport(mc.theWorld, sup.supportPos)) {
                                    anyNonInteractiveClearLos = true;
                                    break;
                                }
                            }
                        }
                    }
                    if (!anyReach || !anyClearLos) {
                        continue;
                    }
                    boolean hasEscape = ProjectionMath.EnclosureSafetyPolicy.hasWalkableEscapeToExterior(
                            sx, sy, sz, minProjX, minProjZ, maxProjX, maxProjZ, futureQuery);
                    if (!hasEscape) {
                        continue;
                    }
                    boolean overlapsPending = cluster.contains(sx, sy, sz) || cluster.contains(sx, sy + 1, sz);
                    boolean insideFootprint = sx >= minProjX && sx <= maxProjX && sz >= minProjZ && sz <= maxProjZ;
                    int blockedExits = ProjectionMath.EnclosureSafetyPolicy.countFutureBlockedHorizontalExits(
                            sx, sy, sz, futureQuery);
                    double score = VantageLogic.scorePlaceVantage(
                            sx, sy, sz, targetPos.x, targetPos.y, targetPos.z,
                            feet.x, feet.y, feet.z, prefDx, prefDz,
                            mustExcludeFeet, false, anyReach, anyClearLos,
                            hasEscape, overlapsPending, insideFootprint, blockedExits,
                            !anyNonInteractiveClearLos);
                    if (reachNav != null) {
                        int walkCost = reachNav.walkCost(feet, candPos);
                        if (walkCost >= 0) {
                            double fdx = sx - feet.x, fdy = sy - feet.y, fdz = sz - feet.z;
                            double euclid = Math.sqrt(fdx * fdx + fdy * fdy + fdz * fdz);
                            score = score - euclid + walkCost; // 欧氏距离 → 真实步行步数；走不到就不改（不排除）
                        }
                    }
                    if (score < bestScore) {
                        bestScore = score;
                        best = candPos;
                    }
                }
            }
        }
        return best;
    }

    private void executeVanillaPlace(Minecraft mc, ProjectionManager.SupportAnchor support) {
        EntityPlayerSP player = mc.thePlayer;
        Vec3 eye = InputOverrideHandler.getEyePosition(player);
        Vec3 hitVec = computeFaceHitVec(support);
        Rotation lookAtFace = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord,
                hitVec.xCoord, hitVec.yCoord, hitVec.zCoord);

        // 若指定了明确的机器水平朝向，旋转玩家水平视角（yaw）使 GT/原版方向性方块
        // 放置后正好朝向目标侧面，同时保持适中的俯仰角（pitch），
        // 防止 6 向方向性方块（如活塞/投掷器/多方块仓室）意外朝上或朝下。
        float placeYaw = lookAtFace.yaw;
        float placePitch = lookAtFace.pitch;
        ForgeDirection desired = projection.getDesiredFacing();
        if (desired != null && desired != ForgeDirection.UNKNOWN) {
            if (desired.offsetY == 0) {
                placeYaw = GhostProjection.playerYawForMachineFacing(desired);
                placePitch = Math.max(-35.0F, Math.min(35.0F, placePitch));
            } else if (desired == ForgeDirection.UP) {
                placePitch = 75.0F;
            } else if (desired == ForgeDirection.DOWN) {
                placePitch = -75.0F;
            }
        }
        Rotation placement = new Rotation(placeYaw, placePitch);
        NavigationEngine.get().input().faceInteraction(player, placement);

        // 右键放置前立即向服务端发包同步视角朝向，确保服务端读取到精确的放置 yaw 角
        if (mc.getNetHandler() != null) {
            mc.getNetHandler().addToSendQueue(new C03PacketPlayer.C05PacketPlayerLook(
                    placeYaw, placePitch, player.onGround));
        }

        // 若依附方块带有 TileEntity 或属于可交互方块（箱子、工作台、GT 机器/多方块仓室），
        // 必须同步置位客户端 movementInput.sneak 与服务端 C0BPacketEntityAction(1/2) 再右键放置，
        // 并开启意外弹窗抑制保护，确保方块 100% 贴面放上而绝不误开依附方块的 GUI（FIX-063 / BUG-063）！
        boolean needSneak = shouldSneakForSupport(mc, support.supportPos);
        HeadlessContainerHelper.markAutoNonGuiInteraction(1500L);
        ItemStack held = player.getCurrentEquippedItem();
        boolean placed = InputOverrideHandler.withInteractionLook(player, placement,
                () -> InputOverrideHandler.rightClickBlockWithSneak(mc, held,
                        support.supportPos.x, support.supportPos.y, support.supportPos.z,
                        support.sideHit, hitVec, needSneak));
        if (placed) {
            player.swingItem();
        }
    }

    public static boolean shouldSneakForSupport(Minecraft mc, BlockPos3 supportPos) {
        return mc != null && shouldSneakForSupport(mc.theWorld, supportPos);
    }

    public static boolean shouldSneakForSupport(net.minecraft.world.World world, BlockPos3 supportPos) {
        if (world == null || supportPos == null) return false;
        TileEntity te = world.getTileEntity(supportPos.x, supportPos.y, supportPos.z);
        Block b = world.getBlock(supportPos.x, supportPos.y, supportPos.z);
        if (b == null) return te != null;
        boolean hasTeMeta = false;
        try {
            hasTeMeta = b.hasTileEntity(world.getBlockMetadata(supportPos.x, supportPos.y, supportPos.z));
        } catch (Throwable ignored) {}
        String reg = "";
        try {
            Object nameObj = Block.blockRegistry.getNameForObject(b);
            if (nameObj != null) reg = nameObj.toString();
        } catch (Throwable ignored) {}
        return InteractiveSupportPolicy.requiresSneakForSupport(
                te != null, hasTeMeta, b.getClass().getSimpleName(), reg);
    }

    private static Vec3 computeFaceHitVec(ProjectionManager.SupportAnchor support) {
        BlockPos3 s = support.supportPos;
        ForgeDirection faceDir = ForgeDirection.getOrientation(support.sideHit);
        double hx = s.x + 0.5 + faceDir.offsetX * 0.5;
        double hy = s.y + 0.5 + faceDir.offsetY * 0.5;
        double hz = s.z + 0.5 + faceDir.offsetZ * 0.5;
        return Vec3.createVectorHelper(hx, hy, hz);
    }

    private int findItemSlotInInventory(EntityPlayerSP player) {
        if (player == null || player.inventory == null) return -1;
        // 优先在快捷栏中查找
        for (int i = 0; i < 9; i++) {
            ItemStack st = player.inventory.mainInventory[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, projection.itemKey)) {
                return i;
            }
        }
        for (int i = 9; i < 36; i++) {
            ItemStack st = player.inventory.mainInventory[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, projection.itemKey)) {
                return i;
            }
        }
        return -1;
    }

    /** 缺失返回 -1；已在快捷栏并选中返回 0；刚从主背包交换至快捷栏返回 1（需等待同步）。 */
    private int equipItemToHotbar(Minecraft mc) {
        EntityPlayerSP player = mc.thePlayer;
        int invIdx = findItemSlotInInventory(player);
        if (invIdx < 0) return -1;
        if (invIdx < 9) {
            player.inventory.currentItem = invIdx;
            mc.playerController.updateController();
            return 0;
        }
        // 若有空快捷栏槽位则优先选用，否则固定使用 8 号槽
        int hotbarSlot = TARGET_HOTBAR_SLOT;
        for (int i = 8; i >= 0; i--) {
            if (player.inventory.mainInventory[i] == null) {
                hotbarSlot = i;
                break;
            }
        }
        // Bug #55：解析真实的 ContainerPlayer 槽位号（兼容模组额外槽位及 mode-0 拾取放置回退！）
        HeadlessContainerHelper.swapMainInventoryToHotbar(mc, invIdx, hotbarSlot, swapRetries >= 2);
        return 1;
    }

    @Override
    public String getStatusText() {
        switch (phase) {
            case WALKING:
                return RtsI18n.trf("gtnhrts.action.walking_place", "Walking to place %s @%s",
                        projection.itemKey.displayName, projection.pos);
            case PLACING:
            case VERIFYING:
                return RtsI18n.trf("gtnhrts.action.placing", "Placing %s @%s",
                        projection.itemKey.displayName, projection.pos);
            default:
                return RtsI18n.trf("gtnhrts.action.preparing_place", "Preparing to place %s",
                        projection.itemKey.displayName);
        }
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        NavigationEngine.get().cancel();
    }
}
