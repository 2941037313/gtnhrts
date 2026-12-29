package com.rtsforeman.legacy.production.execution.actions;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.api.Goals;
import com.rtsforeman.legacy.navigation.api.Rotation;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.execution.GtnhToolMatchLogic;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.GtMachineInspector;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Vec3;
import net.minecraftforge.common.util.ForgeDirection;

/**
 * 使用玩家背包中指定物品对世界目标方块表面执行 100% 合法生存右键交互
 * （例如：手持岩浆单元灌满匠魂焦黑储罐、用打火石点燃下界传送门，或用胶带修复多方块维护仓）。
 */
public final class UseItemOnBlockAction implements IExecutionStep {
    /**
     * 纯可测策略（FIX-025 / BUG-022）：统一管理原版两段式右键契约（{@code onPlayerRightClick -> sendUseItem}）、
     * 空桶/满桶流体射线 {@code stopOnLiquid} 判定及指定方块面无遮挡视线校验。
     *
     * <p>在 MC 1.7.10 中，{@code ItemBucket}（及匠魂粘土桶/多流体桶）未重写 {@code onItemUse}，
     * 其倒水/舀水逻辑完全位于 {@code onItemRightClick}（对应客户端 {@code playerController.sendUseItem}）；
     * 而点击焦黑储罐/机器等交互方块则由第一阶段 {@code onPlayerRightClick}（{@code Block.onBlockActivated}）返回 {@code true} 消费。
     * 仅当第一阶段返回 {@code false} 且手中物品仍存在时才继续触发 {@code sendUseItemFacing}，与原版 {@code Minecraft.func_147121_ag} 100% 对齐。</p>
     */
    public static final class UseItemPolicy {
        private UseItemPolicy() {}

        /** 判断当前手持容器右键射线追踪是否应在命中液体源方块表面时停止（空铁桶、烧制空粘土桶、空单元舀水时必须为 {@code true}，满桶倒水时为 {@code false}）。 */
        public static boolean shouldStopRayTraceOnLiquid(String registryId,
                                                         String unlocalizedName,
                                                         boolean hasContainedFluid) {
            if (hasContainedFluid) {
                return false;
            }
            String reg = registryId != null ? registryId.toLowerCase(java.util.Locale.ROOT) : "";
            String unloc = unlocalizedName != null ? unlocalizedName.toLowerCase(java.util.Locale.ROOT) : "";
            if (reg.equals("minecraft:bucket")
                    || reg.endsWith(":claybucketfired")
                    || reg.endsWith(":itemcellempty")
                    || reg.endsWith(":empty_cell")
                    || unloc.contains("claybucketfired")
                    || unloc.contains("itemcellempty")) {
                return true;
            }
            if ((reg.endsWith(":bucket") || unloc.equals("item.bucket"))
                    && !reg.contains("water") && !reg.contains("lava") && !reg.contains("milk")
                    && !reg.contains("oil") && !reg.contains("fuel") && !reg.contains("molten")) {
                return true;
            }
            return false;
        }

        /** 校验射线命中结果是否精确落在目标方块坐标上，且（若指定了交互朝向面）命中面与要求面一致。 */
        public static boolean isAcceptableAimHit(boolean hasHit,
                                                 int hitX, int hitY, int hitZ, int sideHit,
                                                 int targetX, int targetY, int targetZ,
                                                 int requiredSideOrdinal) {
            if (!hasHit || hitX != targetX || hitY != targetY || hitZ != targetZ) {
                return false;
            }
            if (requiredSideOrdinal >= 0 && requiredSideOrdinal <= 5) {
                return sideHit == requiredSideOrdinal;
            }
            return true;
        }

        /** 判断寻路阶段是否满足转入右键使用阶段的条件（已取得指定面无遮挡视线，或重试耗尽但已处于 4.5 格交互距离内）。 */
        public static boolean shouldTransitionWalkToUse(boolean hasVerifiedSideLos,
                                                        double distSqToTargetCenter,
                                                        int completedPathAttempts,
                                                        int maxPathAttempts) {
            if (hasVerifiedSideLos) {
                return true;
            }
            return completedPathAttempts >= maxPathAttempts && distSqToTargetCenter <= 20.25D;
        }

        /** 判断在 {@code onPlayerRightClick} 返回 {@code false} 未被方块消费且手中物品仍存在时，是否应继续补发 {@code sendUseItem} 以触发桶类自身的倒液/舀液逻辑。 */
        public static boolean shouldFallbackToSendUseItem(boolean rightClickBlockAccepted,
                                                          boolean hasRemainingHeldStack) {
            return shouldFallbackToSendUseItem(rightClickBlockAccepted, hasRemainingHeldStack, false);
        }

        /** 支持对 GT 覆盖板与实体方块（{@code ItemBlock}）显式禁用空气右键补发的重载（FIX-063 / FIX-064）。 */
        public static boolean shouldFallbackToSendUseItem(boolean rightClickBlockAccepted,
                                                          boolean hasRemainingHeldStack,
                                                          boolean suppressAirUseFallback) {
            return !suppressAirUseFallback && !rightClickBlockAccepted && hasRemainingHeldStack;
        }

        /**
         * 判断当前交互是否属于向格雷科技机器/管道/仓室安装覆盖板（FIX-064 / BUG-060）：
         * 目标为 {@code IGregTechTileEntity} 且手持合法 GT 覆盖板，但严格排除手持胶带对多方块维护仓执行免潜行一键维修。
         */
        public static boolean isGtCoverInstallInteraction(boolean targetIsGregTechTile,
                                                          boolean heldIsGregTechCover,
                                                          boolean isMaintenanceDuctTapeRepair) {
            return targetIsGregTechTile && heldIsGregTechCover && !isMaintenanceDuctTapeRepair;
        }

        /** 判断本次 {@code USE_ITEM} 右键是否必须同步按住客户端+服务端双端潜行键（安装 GT 覆盖板或手持实体方块贴可交互机器/仓室放置）。 */
        public static boolean requiresSneakRightClick(boolean isGtCoverInstall,
                                                      boolean isHeldItemBlock,
                                                      boolean targetRequiresSneak) {
            return isGtCoverInstall || (isHeldItemBlock && targetRequiresSneak);
        }

        /** 判断本次 {@code USE_ITEM} 右键是否应开启意外容器 GUI 弹窗抑制，防止贴机器装覆盖板或放方块误开界面卡死。 */
        public static boolean shouldSuppressAutoGuiPopup(boolean isGtCoverInstall,
                                                         boolean isHeldItemBlock) {
            return isGtCoverInstall || isHeldItemBlock;
        }

        /**
         * 校验表面局部二维坐标 {@code (u, v)} 是否严格落在格雷科技 {@code GTUtility.determineWrenchingSide}
         * 的中心九宫格区域 {@code [0.28, 0.72]} 内（避开 {@code < 0.25} 与 {@code > 0.75} 的邻面/背面折射区）。
         */
        public static boolean isCenterCoverAimSubCoord(double u, double v) {
            return u >= 0.28D && u <= 0.72D && v >= 0.28D && v <= 0.72D;
        }

        /** 校验格雷科技覆盖板安装后置条件：目标朝向面已检测到覆盖板，或玩家主背包同名覆盖板数量确实减少。 */
        public static boolean isCoverInstallVerified(int invCountBefore,
                                                     int invCountAfter,
                                                     boolean targetSideHasCoverAfter) {
            return targetSideHasCoverAfter || (invCountBefore > 0 && invCountAfter < invCountBefore);
        }

        /** 校验通过 {@code USE_ITEM} 手持 {@code ItemBlock} 贴面放置方块的后置条件：背包方块数量减少或目标落点已由可替换格变为实体方块。 */
        public static boolean isItemBlockPlaceVerified(int invCountBefore,
                                                       int invCountAfter,
                                                       boolean placeTargetWasReplaceable,
                                                       boolean placeTargetNowSolid) {
            return (invCountBefore > 0 && invCountAfter < invCountBefore)
                    || (placeTargetWasReplaceable && placeTargetNowSolid);
        }
    }

    private enum VerifyMode {
        NONE,
        GT_COVER,
        ITEM_BLOCK_PLACE
    }

    private enum Phase {
        WALK,
        USE,
        SETTLE
    }

    private final BlockPos3 pos;
    private final ItemKey itemKey;
    private final int repeatCount;
    private final ForgeDirection preferredSide;

    private Phase phase = Phase.WALK;
    private boolean pathStarted;
    private int walkTicks;
    private int pathAttempts;
    /** 到达目标附近后因目标交互面视线被遮挡而重新换站位寻路的次数。 */
    private int vantageRewalks;
    private int swapWaitTicks;
    private int swapRetries;
    private int settleTicks;
    private int doneCount;
    private VerifyMode pendingVerifyMode = VerifyMode.NONE;
    private ForgeDirection pendingCoverSide = ForgeDirection.UNKNOWN;
    private BlockPos3 pendingPlaceTargetPos;
    private boolean pendingPlaceTargetWasReplaceable;
    private int pendingInvCountBefore;
    private int useVerifyRetries;
    private String failureReason = "";

    public UseItemOnBlockAction(BlockPos3 pos, ItemKey itemKey, int repeatCount, ForgeDirection preferredSide) {
        this.pos = pos;
        this.itemKey = itemKey;
        this.repeatCount = Math.max(1, repeatCount);
        this.preferredSide = preferredSide;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }
        if (pos == null || itemKey == null) {
            failureReason = "Invalid target or item";
            return Status.FAILED;
        }
        if (doneCount >= repeatCount) {
            GtnhRtsMod.LOG.info("[UseItem] Used {} x{} on @{}", itemKey.displayName, doneCount, pos);
            return Status.DONE;
        }

        switch (phase) {
            case WALK: {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                boolean pendingCoverInstall = isPendingGtCoverInstall(mc, null);
                if (pendingCoverInstall && doneCount == 0
                        && preferredSide != null && preferredSide != ForgeDirection.UNKNOWN
                        && GtMachineInspector.hasGregTechCoverAtSide(
                                mc.theWorld.getTileEntity(pos.x, pos.y, pos.z), preferredSide)) {
                    failureReason = "Target side " + preferredSide + " of @" + pos + " already has a GT cover installed";
                    return Status.FAILED;
                }
                // 按当前待用容器的液体射线拦截规则（空桶拦截水面、满桶穿透水面）或 GT 覆盖板中心九宫格视线校验是否已就位（FIX-025 / FIX-064）
                boolean stopOnLiquid = !pendingCoverInstall && resolveStopOnLiquid(mc, null);
                boolean hasDirectAim = pendingCoverInstall
                        ? resolveGtCoverAim(mc, resolveDesiredCoverSide(mc, InputOverrideHandler.getEyePosition(mc.thePlayer))) != null
                        : resolveVerifiedAim(mc, stopOnLiquid, null) != null;
                if (hasDirectAim) {
                    NavigationEngine.get().cancel();
                    pathStarted = false;
                    walkTicks = 0;
                    pathAttempts = 0;
                    phase = Phase.USE;
                    return Status.RUNNING;
                }
                walkTicks++;
                if (walkTicks > 600) {
                    NavigationEngine.get().cancel();
                    failureReason = "Cannot reach block @" + pos + " (walk timeout)";
                    return Status.FAILED;
                }
                if (!pathStarted) {
                    if (pathAttempts >= 4) {
                        failureReason = "Cannot reach block @" + pos;
                        return Status.FAILED;
                    }
                    pathStarted = true;
                    boolean retry = pathAttempts > 0;
                    pathAttempts++;
                    // FIX-025：优先寻路至能直接无遮挡瞄准目标指定交互面（preferredSide）且符合液体射线规则的站位点
                    BlockPos3 vantage = InputOverrideHandler.findBestLineOfSightStandPosForSide(
                            mc, pos, preferredSide, stopOnLiquid, retry);
                    if (vantage == null) {
                        vantage = InputOverrideHandler.findBestLineOfSightStandPos(mc, pos, retry);
                    }
                    if (vantage != null) {
                        NavigationEngine.get().setGoalAndPath(Goals.block(vantage));
                    } else {
                        NavigationEngine.get().setGoalAndPath(Goals.near(pos.x, pos.y, pos.z, 2));
                    }
                } else if (!NavigationEngine.get().isBusy()) {
                    pathStarted = false;
                    boolean hasLos = pendingCoverInstall
                            ? resolveGtCoverAim(mc, resolveDesiredCoverSide(mc, InputOverrideHandler.getEyePosition(mc.thePlayer))) != null
                            : resolveVerifiedAim(mc, stopOnLiquid, null) != null;
                    double distSq = mc.thePlayer.getDistanceSq(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5);
                    if (UseItemPolicy.shouldTransitionWalkToUse(hasLos, distSq, pathAttempts, 4)) {
                        walkTicks = 0;
                        pathAttempts = 0;
                        phase = Phase.USE;
                        return Status.RUNNING;
                    }
                    if (pathAttempts >= 4) {
                        failureReason = "Cannot reach block @" + pos;
                        return Status.FAILED;
                    }
                }
                return Status.RUNNING;
            }

            case USE: {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                if (swapWaitTicks > 0) {
                    swapWaitTicks--;
                    return Status.RUNNING;
                }
                int slot = findMatchingSlot(mc);
                if (slot < 0) {
                    failureReason = "Missing item " + itemKey.displayName + " in inventory (" + doneCount + "/" + repeatCount + ")";
                    return Status.FAILED;
                }
                if (slot >= 9) {
                    if (++swapRetries > 6) {
                        failureReason = "Failed to swap " + itemKey.displayName + " (slot " + slot + ") into hotbar";
                        return Status.FAILED;
                    }
                    int targetHotbar = 8;
                    for (int i = 8; i >= 0; i--) {
                        if (mc.thePlayer.inventory.mainInventory[i] == null) {
                            targetHotbar = i;
                            break;
                        }
                    }
                    HeadlessContainerHelper.swapMainInventoryToHotbar(
                            mc, slot, targetHotbar, swapRetries >= 2);
                    swapWaitTicks = 3;
                    return Status.RUNNING;
                }
                swapRetries = 0;
                mc.thePlayer.inventory.currentItem = slot;
                mc.playerController.updateController();
                ItemStack held = mc.thePlayer.inventory.getCurrentItem();
                if (held == null || !ItemKeyAdapter.stackMatches(held, itemKey)) {
                    swapWaitTicks = 2;
                    return Status.RUNNING;
                }

                Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
                net.minecraft.tileentity.TileEntity targetTe = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
                boolean isGtCoverInstall = isPendingGtCoverInstall(mc, held);
                if (isGtCoverInstall) {
                    ForgeDirection desiredCoverSide = resolveDesiredCoverSide(mc, eye);
                    if (GtMachineInspector.hasGregTechCoverAtSide(targetTe, desiredCoverSide)) {
                        failureReason = "Target side " + desiredCoverSide + " of @" + pos + " already has a GT cover installed";
                        return Status.FAILED;
                    }
                    InputOverrideHandler.AimHit coverAim = resolveGtCoverAim(mc, desiredCoverSide);
                    double coverDistSq = mc.thePlayer.getDistanceSq(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5);
                    if (coverAim == null && (coverDistSq > 20.25 || (vantageRewalks < 3
                            && InputOverrideHandler.findBestLineOfSightStandPosForSide(
                                    mc, pos, desiredCoverSide, false, true) != null))) {
                        vantageRewalks++;
                        pathStarted = false;
                        walkTicks = 0;
                        pathAttempts = 0;
                        phase = Phase.WALK;
                        return Status.RUNNING;
                    }
                    int side;
                    Vec3 hitVec;
                    Rotation rot;
                    if (coverAim != null && coverAim.hit != null && coverAim.hit.hitVec != null) {
                        side = coverAim.hit.sideHit;
                        hitVec = coverAim.hit.hitVec;
                        rot = coverAim.rotation;
                    } else {
                        side = desiredCoverSide.ordinal();
                        double hx = pos.x + 0.5 + desiredCoverSide.offsetX * 0.5;
                        double hy = pos.y + 0.5 + desiredCoverSide.offsetY * 0.5;
                        double hz = pos.z + 0.5 + desiredCoverSide.offsetZ * 0.5;
                        hitVec = Vec3.createVectorHelper(hx, hy, hz);
                        rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, hx, hy, hz);
                    }
                    NavigationEngine.get().input().faceInteraction(mc.thePlayer, rot);
                    InputOverrideHandler.syncPlayerPosAndLookPacket(mc, rot);
                    HeadlessContainerHelper.markAutoNonGuiInteraction(1500L);

                    pendingVerifyMode = VerifyMode.GT_COVER;
                    pendingCoverSide = desiredCoverSide;
                    pendingInvCountBefore = countMatchingInMainInventory(mc);
                    InputOverrideHandler.rightClickBlockWithSneak(
                            mc, held, pos.x, pos.y, pos.z, side, hitVec, true);
                    mc.thePlayer.swingItem();
                    settleTicks = 10;
                    phase = Phase.SETTLE;
                    return Status.RUNNING;
                }

                // 若当前站位无法无遮挡命中指定面且附近存在更优侧向视线站位（限最多重走 3 次），先退回 WALK 微调站位
                boolean stopOnLiquid = resolveStopOnLiquid(mc, held);
                InputOverrideHandler.AimHit aim = resolveVerifiedAim(mc, stopOnLiquid, held);
                double distSq = mc.thePlayer.getDistanceSq(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5);
                if (aim == null && (distSq > 20.25 || (vantageRewalks < 3
                        && InputOverrideHandler.findBestLineOfSightStandPosForSide(
                                mc, pos, preferredSide, stopOnLiquid, true) != null))) {
                    vantageRewalks++;
                    pathStarted = false;
                    walkTicks = 0;
                    pathAttempts = 0;
                    phase = Phase.WALK;
                    return Status.RUNNING;
                }
                // 使用经校验的实际射线命中方块坐标（兼容深井倒水时借用相邻内壁面命中的等效落点坐标，FIX-025）
                int hitX = pos.x;
                int hitY = pos.y;
                int hitZ = pos.z;
                int side;
                Vec3 hitVec;
                Rotation rot;
                if (aim != null && aim.hit != null && aim.hit.hitVec != null) {
                    hitX = aim.hit.blockX;
                    hitY = aim.hit.blockY;
                    hitZ = aim.hit.blockZ;
                    side = aim.hit.sideHit;
                    hitVec = aim.hit.hitVec;
                    rot = aim.rotation;
                } else {
                    side = chooseSide(mc, eye);
                    double hx = pos.x + 0.5 + ForgeDirection.getOrientation(side).offsetX * 0.45;
                    double hy = pos.y + 0.5 + ForgeDirection.getOrientation(side).offsetY * 0.45;
                    double hz = pos.z + 0.5 + ForgeDirection.getOrientation(side).offsetZ * 0.45;
                    hitVec = Vec3.createVectorHelper(hx, hy, hz);
                    rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, hx, hy, hz);
                }
                NavigationEngine.get().input().faceInteraction(mc.thePlayer, rot);
                // 同步服务端玩家坐标与精确朝向角（供 ItemBucket 服务端射线追踪计算与客户端完全一致的落点），并严格复现原版两段式右键契约
                InputOverrideHandler.syncPlayerPosAndLookPacket(mc, rot);

                boolean isHeldItemBlock = held.getItem() instanceof net.minecraft.item.ItemBlock;
                boolean targetNeedsSneak = BlockPlaceAction.shouldSneakForSupport(
                        mc.theWorld, new BlockPos3(hitX, hitY, hitZ));
                boolean needSneak = UseItemPolicy.requiresSneakRightClick(false, isHeldItemBlock, targetNeedsSneak);
                if (UseItemPolicy.shouldSuppressAutoGuiPopup(false, isHeldItemBlock)) {
                    HeadlessContainerHelper.markAutoNonGuiInteraction(1500L);
                }
                if (isHeldItemBlock) {
                    ForgeDirection sideDir = ForgeDirection.getOrientation(side);
                    boolean hitReplaceable = isReplaceableBlock(mc.theWorld, hitX, hitY, hitZ);
                    pendingPlaceTargetPos = hitReplaceable
                            ? new BlockPos3(hitX, hitY, hitZ)
                            : new BlockPos3(hitX + sideDir.offsetX, hitY + sideDir.offsetY, hitZ + sideDir.offsetZ);
                    pendingPlaceTargetWasReplaceable = isReplaceableBlock(
                            mc.theWorld, pendingPlaceTargetPos.x, pendingPlaceTargetPos.y, pendingPlaceTargetPos.z);
                    pendingInvCountBefore = countMatchingInMainInventory(mc);
                    pendingVerifyMode = VerifyMode.ITEM_BLOCK_PLACE;
                } else {
                    pendingVerifyMode = VerifyMode.NONE;
                }

                boolean accepted = InputOverrideHandler.rightClickBlockWithSneak(
                        mc, held, hitX, hitY, hitZ, side, hitVec, needSneak);
                ItemStack after = mc.thePlayer.inventory.getCurrentItem();
                if (UseItemPolicy.shouldFallbackToSendUseItem(
                        accepted, after != null && after.stackSize > 0, isHeldItemBlock)) {
                    InputOverrideHandler.sendUseItemFacing(mc, after, rot);
                }
                mc.thePlayer.swingItem();
                if (pendingVerifyMode == VerifyMode.NONE) {
                    doneCount++;
                    settleTicks = 6;
                } else {
                    settleTicks = 10;
                }
                phase = Phase.SETTLE;
                return Status.RUNNING;
            }

            case SETTLE: {
                if (pendingVerifyMode == VerifyMode.GT_COVER) {
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    int invNow = countMatchingInMainInventory(mc);
                    boolean hasCoverNow = GtMachineInspector.hasGregTechCoverAtSide(
                            mc.theWorld.getTileEntity(pos.x, pos.y, pos.z), pendingCoverSide);
                    if (UseItemPolicy.isCoverInstallVerified(pendingInvCountBefore, invNow, hasCoverNow)) {
                        doneCount++;
                        useVerifyRetries = 0;
                        pendingVerifyMode = VerifyMode.NONE;
                        phase = Phase.USE;
                        return Status.RUNNING;
                    }
                    if (--settleTicks <= 0) {
                        if (++useVerifyRetries >= 3) {
                            failureReason = "Failed to install GT cover " + itemKey.displayName
                                    + " on side " + pendingCoverSide + " of @" + pos;
                            return Status.FAILED;
                        }
                        pendingVerifyMode = VerifyMode.NONE;
                        phase = Phase.USE;
                    }
                    return Status.RUNNING;
                }
                if (pendingVerifyMode == VerifyMode.ITEM_BLOCK_PLACE) {
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    int invNow = countMatchingInMainInventory(mc);
                    boolean nowSolid = pendingPlaceTargetPos != null
                            && !isReplaceableBlock(mc.theWorld,
                                    pendingPlaceTargetPos.x, pendingPlaceTargetPos.y, pendingPlaceTargetPos.z);
                    if (UseItemPolicy.isItemBlockPlaceVerified(
                            pendingInvCountBefore, invNow, pendingPlaceTargetWasReplaceable, nowSolid)) {
                        doneCount++;
                        useVerifyRetries = 0;
                        pendingVerifyMode = VerifyMode.NONE;
                        phase = Phase.USE;
                        return Status.RUNNING;
                    }
                    if (--settleTicks <= 0) {
                        if (++useVerifyRetries >= 3) {
                            failureReason = "Placement of " + itemKey.displayName
                                    + " on @" + pos + " was rejected or obstructed";
                            return Status.FAILED;
                        }
                        pendingVerifyMode = VerifyMode.NONE;
                        phase = Phase.USE;
                    }
                    return Status.RUNNING;
                }
                if (--settleTicks <= 0) {
                    phase = Phase.USE;
                }
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    /** 根据当前手持或背包内待装备物品栈的实际流体盛装状态，解析射线追踪是否需要拦截液体方块表面（FIX-025）。 */
    private boolean resolveStopOnLiquid(Minecraft mc, ItemStack explicitHeld) {
        ItemStack st = explicitHeld;
        if (st == null && mc != null && mc.thePlayer != null) {
            int slot = findMatchingSlot(mc);
            if (slot >= 0) {
                st = mc.thePlayer.inventory.mainInventory[slot];
            }
        }
        boolean hasFluid = st != null && ItemKeyAdapter.getContainedFluid(st) != null;
        String unloc = "";
        if (st != null) {
            try {
                String u = st.getUnlocalizedName();
                if (u != null) unloc = u;
            } catch (Throwable ignored) {}
        }
        return UseItemPolicy.shouldStopRayTraceOnLiquid(
                itemKey != null ? itemKey.registryId : "", unloc, hasFluid);
    }

    /**
     * 解析经过真实射线遮挡校验的目标点击瞄准点（FIX-025）：
     * 优先直瞄 {@code (pos, preferredSide)}；若为满流体桶向凹陷水坑格倒水且底面视线被井壁遮挡，则自动借用同一落点相邻内壁面完成等效倒水。
     */
    private InputOverrideHandler.AimHit resolveVerifiedAim(Minecraft mc, boolean stopOnLiquid, ItemStack explicitHeld) {
        InputOverrideHandler.AimHit direct = InputOverrideHandler.findReachableBlockSideHit(
                mc, pos, preferredSide, stopOnLiquid);
        if (direct != null) {
            return direct;
        }
        // 对于满流体桶向深水井指定面（如 pos + UP -> 水坑格 placePos）倒水：
        // 若底面因深井陡角被遮挡，允许命中同一水坑格相邻内壁面（hit.block + hit.sideHit == placePos），倒水落点 100% 相同！
        if (!stopOnLiquid && preferredSide != null && preferredSide != ForgeDirection.UNKNOWN) {
            ItemStack st = explicitHeld;
            if (st == null && mc != null && mc.thePlayer != null) {
                int slot = findMatchingSlot(mc);
                if (slot >= 0) st = mc.thePlayer.inventory.mainInventory[slot];
            }
            boolean isFilledBucketLike = st != null && (st.getItem() instanceof net.minecraft.item.ItemBucket
                    || ItemKeyAdapter.getContainedFluid(st) != null);
            if (isFilledBucketLike && mc != null && mc.theWorld != null && mc.thePlayer != null) {
                int placeX = pos.x + preferredSide.offsetX;
                int placeY = pos.y + preferredSide.offsetY;
                int placeZ = pos.z + preferredSide.offsetZ;
                for (ForgeDirection wallDir : ForgeDirection.VALID_DIRECTIONS) {
                    BlockPos3 neighbor = new BlockPos3(
                            placeX - wallDir.offsetX,
                            placeY - wallDir.offsetY,
                            placeZ - wallDir.offsetZ);
                    if (neighbor.equals(pos)) continue;
                    if (mc.theWorld.isAirBlock(neighbor.x, neighbor.y, neighbor.z)) continue;
                    InputOverrideHandler.AimHit wallAim = InputOverrideHandler.findReachableBlockSideHit(
                            mc, neighbor, wallDir, false);
                    if (wallAim != null) {
                        return wallAim;
                    }
                }
            }
        }
        return null;
    }

    private int findMatchingSlot(Minecraft mc) {
        ItemStack[] main = mc.thePlayer.inventory.mainInventory;
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(main.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = main[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, itemKey)) {
                return i;
            }
        }
        return -1;
    }

    private int countMatchingInMainInventory(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return 0;
        ItemStack[] main = mc.thePlayer.inventory.mainInventory;
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(main.length);
        int total = 0;
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = main[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, itemKey)) {
                total += st.stackSize;
            }
        }
        return total;
    }

    private static boolean isReplaceableBlock(net.minecraft.world.World world, int x, int y, int z) {
        if (world == null) return false;
        net.minecraft.block.Block b = world.getBlock(x, y, z);
        return b == null || b.isAir(world, x, y, z) || b.isReplaceable(world, x, y, z);
    }

    private boolean isPendingGtCoverInstall(Minecraft mc, ItemStack explicitHeld) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return false;
        net.minecraft.tileentity.TileEntity te = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        if (!GtMachineInspector.isGregTechTileEntity(te)) return false;
        ItemStack st = explicitHeld;
        if (st == null) {
            int slot = findMatchingSlot(mc);
            if (slot >= 0) st = mc.thePlayer.inventory.mainInventory[slot];
        }
        if (st == null) return false;
        return UseItemPolicy.isGtCoverInstallInteraction(
                true,
                GtMachineInspector.isGregTechCoverItem(st),
                GtMachineInspector.isMaintenanceDuctTapeRepair(te, st));
    }

    private ForgeDirection resolveDesiredCoverSide(Minecraft mc, Vec3 eye) {
        if (preferredSide != null && preferredSide != ForgeDirection.UNKNOWN) {
            return preferredSide;
        }
        return ForgeDirection.getOrientation(chooseSide(mc, eye));
    }

    /**
     * 为格雷科技覆盖板安装解析严格满足 {@code GTUtility.determineWrenchingSide == desiredSide} 的无遮挡射线命中点（FIX-064）：
     * <ol>
     *   <li>首选在 {@code desiredSide} 本面的中心安全区 {@code [0.32..0.68]} 内执行真实射线采样，彻底杜绝边缘命中折射至邻面；</li>
     *   <li>若 {@code desiredSide} 紧贴地面或邻接管道无直视角度，则回退在尚未安装覆盖板的暴露相邻面上按九宫格边缘采样折射至 {@code desiredSide}。</li>
     * </ol>
     */
    private InputOverrideHandler.AimHit resolveGtCoverAim(Minecraft mc, ForgeDirection desiredSide) {
        return resolveGtCoverAim(mc, pos, desiredSide);
    }

    /** 安装和打开覆盖板共用同一套九宫格规则，避免邻面装了板时点错对象。 */
    public static InputOverrideHandler.AimHit resolveGtCoverAim(Minecraft mc, BlockPos3 pos, ForgeDirection desiredSide) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null
                || desiredSide == null || desiredSide == ForgeDirection.UNKNOWN) {
            return null;
        }
        net.minecraft.world.World world = mc.theWorld;
        Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
        double reach = mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5D;
        double reachSq = reach * reach;

        // 1. 首选直瞄目标面中心 [0.32..0.68] 九点网格
        double[][] centerUv = {
                {0.50, 0.50},
                {0.36, 0.50},
                {0.64, 0.50},
                {0.50, 0.36},
                {0.50, 0.64},
                {0.36, 0.36},
                {0.64, 0.36},
                {0.36, 0.64},
                {0.64, 0.64}
        };
        int wantOrd = desiredSide.ordinal();
        for (double[] uv : centerUv) {
            if (!UseItemPolicy.isCenterCoverAimSubCoord(uv[0], uv[1])) continue;
            double[] local = mapFaceSubCoord(desiredSide, uv[0], uv[1]);
            double tx = pos.x + local[0];
            double ty = pos.y + local[1];
            double tz = pos.z + local[2];
            double dx = tx - eye.xCoord, dy = ty - eye.yCoord, dz = tz - eye.zCoord;
            if (dx * dx + dy * dy + dz * dz > reachSq) continue;
            Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, tx, ty, tz);
            net.minecraft.util.MovingObjectPosition hit = InputOverrideHandler.rayTraceFromEye(world, eye, rot, reach, false);
            if (hit != null && hit.typeOfHit == net.minecraft.util.MovingObjectPosition.MovingObjectType.BLOCK
                    && hit.blockX == pos.x && hit.blockY == pos.y && hit.blockZ == pos.z
                    && hit.sideHit == wantOrd && hit.hitVec != null) {
                float fx = (float) (hit.hitVec.xCoord - pos.x);
                float fy = (float) (hit.hitVec.yCoord - pos.y);
                float fz = (float) (hit.hitVec.zCoord - pos.z);
                if (GtMachineInspector.resolveGregTechWrenchingSide(desiredSide, fx, fy, fz) == desiredSide) {
                    return new InputOverrideHandler.AimHit(rot, hit);
                }
            }
        }

        // 2. 若目标面被地板或管道紧贴遮挡，允许借用未装覆盖板的其它可见面九宫格边缘折射安装到 desiredSide
        net.minecraft.tileentity.TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        double[] wrenchSamples = {0.50D, 0.14D, 0.86D};
        for (ForgeDirection face : ForgeDirection.VALID_DIRECTIONS) {
            if (face == desiredSide) continue;
            if (GtMachineInspector.hasGregTechCoverAtSide(te, face)) continue;
            int faceOrd = face.ordinal();
            for (double u : wrenchSamples) {
                for (double v : wrenchSamples) {
                    double[] local = mapFaceSubCoord(face, u, v);
                    if (GtMachineInspector.resolveGregTechWrenchingSide(
                            face, (float) local[0], (float) local[1], (float) local[2]) != desiredSide) {
                        continue;
                    }
                    double tx = pos.x + local[0];
                    double ty = pos.y + local[1];
                    double tz = pos.z + local[2];
                    double dx = tx - eye.xCoord, dy = ty - eye.yCoord, dz = tz - eye.zCoord;
                    if (dx * dx + dy * dy + dz * dz > reachSq) continue;
                    Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, tx, ty, tz);
                    net.minecraft.util.MovingObjectPosition hit = InputOverrideHandler.rayTraceFromEye(world, eye, rot, reach, false);
                    if (hit != null && hit.typeOfHit == net.minecraft.util.MovingObjectPosition.MovingObjectType.BLOCK
                            && hit.blockX == pos.x && hit.blockY == pos.y && hit.blockZ == pos.z
                            && hit.sideHit == faceOrd && hit.hitVec != null) {
                        float fx = (float) (hit.hitVec.xCoord - pos.x);
                        float fy = (float) (hit.hitVec.yCoord - pos.y);
                        float fz = (float) (hit.hitVec.zCoord - pos.z);
                        if (GtMachineInspector.resolveGregTechWrenchingSide(face, fx, fy, fz) == desiredSide) {
                            return new InputOverrideHandler.AimHit(rot, hit);
                        }
                    }
                }
            }
        }
        return null;
    }

    private static double[] mapFaceSubCoord(ForgeDirection face, double u, double v) {
        switch (face) {
            case DOWN:
                return new double[]{u, 0.02D, v};
            case UP:
                return new double[]{u, 0.98D, v};
            case NORTH:
                return new double[]{u, v, 0.02D};
            case SOUTH:
                return new double[]{u, v, 0.98D};
            case WEST:
                return new double[]{0.02D, v, u};
            case EAST:
                return new double[]{0.98D, v, u};
            default:
                return new double[]{0.50D, 0.50D, 0.50D};
        }
    }

    private int chooseSide(Minecraft mc, Vec3 eye) {
        if (preferredSide != null && preferredSide != ForgeDirection.UNKNOWN) {
            return preferredSide.ordinal();
        }
        double dx = eye.xCoord - (pos.x + 0.5);
        double dy = eye.yCoord - (pos.y + 0.5);
        double dz = eye.zCoord - (pos.z + 0.5);
        if (Math.abs(dx) >= Math.abs(dz) && Math.abs(dx) >= Math.abs(dy)) {
            return dx >= 0 ? 5 : 4;
        }
        if (Math.abs(dz) >= Math.abs(dy)) {
            return dz >= 0 ? 3 : 2;
        }
        return dy >= 0 ? 1 : 0;
    }

    @Override
    public void cancel(Minecraft mc) {
        NavigationEngine.get().cancel();
    }

    @Override
    public String getStatusText() {
        String name = itemKey != null ? itemKey.displayName : RtsI18n.zhEn("物品", "Item");
        return RtsI18n.zhEn("使用 ", "Using ") + name + " @" + pos
                + " (" + doneCount + "/" + repeatCount + ")";
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }
}
