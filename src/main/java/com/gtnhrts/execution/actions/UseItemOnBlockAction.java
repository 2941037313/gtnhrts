package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.api.Rotation;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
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
            return !rightClickBlockAccepted && hasRemainingHeldStack;
        }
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
                com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                // 按当前待用容器的液体射线拦截规则（空桶拦截水面、满桶穿透水面）校验是否已具备指定面无遮挡视线（FIX-025）
                boolean stopOnLiquid = resolveStopOnLiquid(mc, null);
                if (resolveVerifiedAim(mc, stopOnLiquid, null) != null) {
                    BaritoneEngine.get().cancel();
                    pathStarted = false;
                    walkTicks = 0;
                    pathAttempts = 0;
                    phase = Phase.USE;
                    return Status.RUNNING;
                }
                walkTicks++;
                if (walkTicks > 600) {
                    BaritoneEngine.get().cancel();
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
                        BaritoneEngine.get().setGoalAndPath(Goals.block(vantage));
                    } else {
                        BaritoneEngine.get().setGoalAndPath(Goals.near(pos.x, pos.y, pos.z, 2));
                    }
                } else if (!BaritoneEngine.get().isBusy()) {
                    pathStarted = false;
                    boolean hasLos = resolveVerifiedAim(mc, stopOnLiquid, null) != null;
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
                com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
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
                    com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(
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
                Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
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
                com.gtnhrts.baritone.BaritoneEngine.get().input().faceInteraction(mc.thePlayer, rot);
                // 同步服务端玩家坐标与精确朝向角（供 ItemBucket 服务端射线追踪计算与客户端完全一致的落点），并严格复现原版两段式右键契约
                InputOverrideHandler.syncPlayerPosAndLookPacket(mc, rot);

                boolean accepted = mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, held,
                        hitX, hitY, hitZ, side, hitVec);
                ItemStack after = mc.thePlayer.inventory.getCurrentItem();
                if (UseItemPolicy.shouldFallbackToSendUseItem(accepted, after != null && after.stackSize > 0)) {
                    InputOverrideHandler.sendUseItemFacing(mc, after, rot);
                }
                mc.thePlayer.swingItem();
                doneCount++;
                settleTicks = 6;
                phase = Phase.SETTLE;
                return Status.RUNNING;
            }

            case SETTLE: {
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
        int scanLen = com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(main.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = main[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, itemKey)) {
                return i;
            }
        }
        return -1;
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
        BaritoneEngine.get().cancel();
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
