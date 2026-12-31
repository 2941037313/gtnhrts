package com.gtnhrts.production.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.building.projection.ProjectionManager;
import com.gtnhrts.building.projection.StructureLibBridge;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.client.C03PacketPlayer;
import net.minecraft.network.play.client.C0BPacketEntityAction;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

/**
 * 基于 GTNH 原生 StructureLib 全息投影仪（{@code structurelib:item.structurelib.constructableTrigger}）
 * 配合 {@code structurecompat} AE2 无线终端提取器的纯客户端多方块自动搭建步骤！
 *
 * <p>当 RTS 投影将 GT 多方块控制器放置到世界中后，本动作依次执行：
 * <ol>
 *   <li>确保玩家手持 StructureLib 全息投影仪（若存放在 ME 网络中，则通过 {@code PacketPickBlock} 自动拉取）；</li>
 *   <li>走到控制器的原版合法交互触及距离内；</li>
 *   <li>按住潜行键（{@code SNEAK}），按 StructureLib 服务端配置的 {@code autoPlaceInterval} 间隔对控制器执行 Shift+右键，
 *       触发 GTNH 原生 {@code ISurvivalConstructable.survivalConstruct} + {@code WirelessTerminalStackExtractor}
 *       直接从 AE2 拉取所有机械方块、线圈与仓室完成自动搭建；</li>
 *   <li>每次点击后与 {@link ProjectionManager} 对账，自动确认并清除已搭好的 RTS 虚影方块，零重复手动放置！</li>
 * </ol>
 * </p>
 */
public final class StructureLibAutoBuildAction implements IExecutionStep {
    private enum Phase {
        INIT,
        FETCH_PROJECTOR,
        WALKING,
        EQUIP_SYNC,
        CLICKING,
        VERIFY
    }

    private final BlockPos3 controllerPos;
    private final int maxClicks;
    private Phase phase = Phase.INIT;
    private Ae2PickBlockFetchAction fetchProjector;
    /** 已尝试过的多方块控制器视线站位集合，防止自动建造放出的外壳挡住视线后在同一死角反复寻路。 */
    private final java.util.Set<BlockPos3> triedControllerVantages = new java.util.HashSet<>();
    private int swapWaitTicks;
    private int clicksSent;
    private int consecutiveNoChangeClicks;
    private int lastWorldBlockCount = -1;
    private long lastClickMs;
    private int waitSettleTicks;
    private boolean waitingAfterClick;
    private TileEntity controller;
    private WalkAndOpenAction verifyOpen;
    private com.gtnhrts.world.RemoteMteGuiProbe.Read remoteCheck;
    private Boolean remoteFormed;
    private long verifySince;
    private int verifyTicks;
    private boolean verifyingWindow;
    private String statusText;
    private String failureReason = "";

    public StructureLibAutoBuildAction(BlockPos3 controllerPos) {
        this(controllerPos, 64);
    }

    public StructureLibAutoBuildAction(BlockPos3 controllerPos, int maxClicks) {
        this.controllerPos = controllerPos;
        this.maxClicks = Math.max(1, maxClicks);
        this.statusText = RtsI18n.zhEn("全息投影仪 AE2 自动建多方块 @", "Hologram Projector AE2 auto-build @") + controllerPos;
    }

    public BlockPos3 getControllerPos() {
        return controllerPos;
    }

    public int getClicksSent() {
        return clicksSent;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }
        if (!StructureLibBridge.isAvailable()) {
            failureReason = "StructureLib not loaded";
            return Status.FAILED;
        }
        TileEntity te = mc.theWorld.getTileEntity(controllerPos.x, controllerPos.y, controllerPos.z);
        if (controller == null) controller = te;
        if (te != controller || !StructureLibBridge.isSurvivalConstructableController(te)) {
            closeVerification(mc);
            failureReason = "Target @" + controllerPos + " is not a StructureLib survival-constructable controller";
            return Status.FAILED;
        }

        switch (phase) {
            case INIT: {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                int projSlot = StructureLibBridge.findHologramProjectorSlot(mc.thePlayer);
                if (projSlot < 0) {
                    ItemStack proto = StructureLibBridge.createHologramProjectorPrototype();
                    if (proto != null && UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)
                            && UnifiedStorageBridge.isAe2PickBlockSupported()) {
                        fetchProjector = new Ae2PickBlockFetchAction(
                                StructureLibBridge.getHologramProjectorKey(), proto);
                        phase = Phase.FETCH_PROJECTOR;
                        statusText = RtsI18n.zhEn(
                                "从 AE2 拉取全息投影仪以自动建造多方块",
                                "Pulling Hologram Projector from AE2 for multiblock auto-build");
                        return Status.RUNNING;
                    }
                    failureReason = RtsI18n.zhEn(
                            "缺少全息投影仪 (structurelib:item.structurelib.constructableTrigger)",
                            "Missing Hologram Projector (structurelib:item.structurelib.constructableTrigger)");
                    return Status.FAILED;
                }
                return beginWalkOrEquip(mc);
            }

            case FETCH_PROJECTOR: {
                if (fetchProjector == null) {
                    phase = Phase.INIT;
                    return Status.RUNNING;
                }
                Status fs = fetchProjector.tick(mc);
                statusText = fetchProjector.getStatusText();
                if (fs == Status.DONE) {
                    fetchProjector = null;
                    return beginWalkOrEquip(mc);
                } else if (fs == Status.FAILED) {
                    failureReason = RtsI18n.zhEn("AE2 中未找到全息投影仪: ", "Hologram Projector not found in AE2: ")
                            + fetchProjector.getFailureReason();
                    fetchProjector = null;
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case WALKING: {
                InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, controllerPos);
                if (hit != null) {
                    NavigationEngine.get().cancel();
                    return equipProjectorOrClick(mc);
                }
                NavigationEngine.State st = NavigationEngine.get().getState();
                if (st == NavigationEngine.State.ARRIVED || st == NavigationEngine.State.IDLE) {
                    if (InputOverrideHandler.findReachableBlockHit(mc, controllerPos) != null) {
                        return equipProjectorOrClick(mc);
                    }
                    // 到达后若控制器被新建造的方块遮挡，最多轮换 4 个未尝试过的有视线候选站位继续触发构建
                    if (triedControllerVantages.size() < 4) {
                        BlockPos3 nextVantage = selectNextUntriedControllerVantage(mc);
                        if (nextVantage != null) {
                            triedControllerVantages.add(nextVantage);
                            NavigationEngine.get().setGoalAndPath(Goals.block(nextVantage));
                            return Status.RUNNING;
                        }
                    }
                    failureReason = "Arrived near controller @" + controllerPos + " but cannot aim";
                    return Status.FAILED;
                }
                if (st == NavigationEngine.State.FAILED) {
                    failureReason = "Cannot path to multiblock controller @" + controllerPos;
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case EQUIP_SYNC: {
                if (--swapWaitTicks <= 0) {
                    phase = Phase.CLICKING;
                }
                return Status.RUNNING;
            }

            case VERIFY: {
                // 等 GT 复检后先问控制器。新建的机器可能尚未登记，只允许在原建造位置就地核对。
                if (++verifyTicks < 30) return Status.RUNNING;
                if (remoteCheck == null) {
                    remoteCheck = new com.gtnhrts.world.RemoteMteGuiProbe.Read(controllerPos, "machine");
                }
                if (remoteCheck.pending(mc, (sync, window) -> {
                    if (sync.received(window, "machine") instanceof Boolean formed) remoteFormed = formed;
                })) return Status.RUNNING;
                if (Boolean.TRUE.equals(remoteFormed)) {
                    statusText = "控制器已确认结构成型 @" + controllerPos;
                    return Status.DONE;
                }
                if (verifyOpen == null) {
                    verifySince = System.nanoTime();
                    verifyOpen = new WalkAndOpenAction(controllerPos, "核对多方块成型状态");
                    verifyOpen.requireReachableStand();
                }
                if (!verifyingWindow) {
                    Status result = verifyOpen.tick(mc);
                    if (result == Status.RUNNING) return result;
                    if (result == Status.FAILED) {
                        failureReason = "无法确认结构 @" + controllerPos + "，" + verifyOpen.getFailureReason();
                        closeVerification(mc);
                        return Status.FAILED;
                    }
                    verifyingWindow = true;
                    verifyTicks = 30;
                }
                Boolean formed = GtMachineInspector.confirmedStructure(mc.theWorld, controllerPos, verifySince);
                if (!Boolean.TRUE.equals(formed) && verifyTicks < 110
                        && HeadlessContainerHelper.isServerContainerOpen(mc)) return Status.RUNNING;
                closeVerification(mc);
                if (Boolean.TRUE.equals(formed)) {
                    statusText = "控制器已确认结构成型 @" + controllerPos;
                    return Status.DONE;
                }
                failureReason = (formed == null ? "未收到控制器成型状态，建造结果待确认"
                        : "控制器报告结构未成型，请检查缺料、仓室和线圈") + " @" + controllerPos;
                return Status.FAILED;
            }

            case CLICKING: {
                long now = System.currentTimeMillis();
                long intervalMs = StructureLibBridge.getSafeAutoPlaceIntervalMs();
                if (waitingAfterClick) {
                    if (++waitSettleTicks < 6 || (now - lastClickMs) < intervalMs) {
                        return Status.RUNNING;
                    }
                    waitingAfterClick = false;
                    // 将 StructureLib 刚刚自动摆好的方块与 RTS 虚影投影实时对账清除！
                    int clearedGhosts = ProjectionManager.get().reconcileWithWorld(mc.theWorld);
                    int nowBlocks = countNonAirAround(mc.theWorld, controllerPos, 16);
                    int delta = (lastWorldBlockCount >= 0) ? (nowBlocks - lastWorldBlockCount) : 1;
                    lastWorldBlockCount = nowBlocks;
                    if (delta <= 0 && clearedGhosts <= 0) {
                        consecutiveNoChangeClicks++;
                    } else {
                        consecutiveNoChangeClicks = 0;
                        GtnhRtsMod.LOG.info("[StructureLibAutoBuild] Click #{} @{} placed +{} block(s) (cleared {} ghosts)",
                                clicksSent, controllerPos, Math.max(0, delta), clearedGhosts);
                    }
                    if (clicksSent >= maxClicks || consecutiveNoChangeClicks >= 2) {
                        phase = Phase.VERIFY;
                        statusText = "核对多方块成型状态 @" + controllerPos;
                        return Status.RUNNING;
                    }
                }

                InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, controllerPos);
                if (aim == null) {
                    return beginWalkOrEquip(mc);
                }
                int projSlot = StructureLibBridge.findHologramProjectorSlot(mc.thePlayer);
                if (projSlot < 0) {
                    failureReason = "Hologram Projector missing from inventory";
                    return Status.FAILED;
                }
                if (projSlot >= 9) {
                    return equipProjectorOrClick(mc);
                }

                EntityPlayerSP player = mc.thePlayer;
                player.inventory.currentItem = projSlot;
                mc.playerController.updateController();
                ItemStack held = player.inventory.getCurrentItem();
                if (!StructureLibBridge.isHologramProjector(held)) {
                    swapWaitTicks = 2;
                    phase = Phase.EQUIP_SYNC;
                    return Status.RUNNING;
                }

                if (lastWorldBlockCount < 0) {
                    lastWorldBlockCount = countNonAirAround(mc.theWorld, controllerPos, 16);
                }

                // 干净地转向多方块控制器并发送合法的 潜行 + 右键交互！
                // 同时在调用 onPlayerRightClick 期间置位客户端 movementInput.sneak=true，使 MC 客户端跳过
                // Block.onBlockActivated（防止在客户端误弹出控制器 GUI 界面！）
                NavigationEngine.get().input().faceInteraction(player, aim.rotation);
                boolean prevClientSneak = player.movementInput != null && player.movementInput.sneak;
                if (player.movementInput != null) player.movementInput.sneak = true;
                boolean sentSneak = false;
                if (mc.getNetHandler() != null) {
                    mc.getNetHandler().addToSendQueue(new C03PacketPlayer.C05PacketPlayerLook(
                            aim.rotation.yaw, aim.rotation.pitch, player.onGround));
                    if (!prevClientSneak) {
                        mc.getNetHandler().addToSendQueue(new C0BPacketEntityAction(player, 1)); // START_SNEAKING
                        sentSneak = true;
                    }
                }
                try {
                    mc.playerController.onPlayerRightClick(
                            player, mc.theWorld, held,
                            aim.hit.blockX, aim.hit.blockY, aim.hit.blockZ,
                            aim.hit.sideHit, aim.hit.hitVec);
                    player.swingItem();
                } finally {
                    if (player.movementInput != null) player.movementInput.sneak = prevClientSneak;
                    if (sentSneak && mc.getNetHandler() != null) {
                        mc.getNetHandler().addToSendQueue(new C0BPacketEntityAction(player, 2)); // STOP_SNEAKING
                    }
                }

                clicksSent++;
                lastClickMs = System.currentTimeMillis();
                waitSettleTicks = 0;
                waitingAfterClick = true;
                statusText = RtsI18n.zhEn(
                        "全息投影仪从 AE2 自动建多方块中 (第 " + clicksSent + " 轮)",
                        "Hologram Projector auto-building multiblock from AE2 (pass " + clicksSent + ")");
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private Status beginWalkOrEquip(Minecraft mc) {
        if (InputOverrideHandler.findReachableBlockHit(mc, controllerPos) != null) {
            NavigationEngine.get().cancel();
            return equipProjectorOrClick(mc);
        }
        // 优先挑选尚未尝试过的无遮挡控制器视线站位并登记，避免重复走向被外壳挡住的死角
        BlockPos3 vantage = selectNextUntriedControllerVantage(mc);
        if (vantage != null) {
            triedControllerVantages.add(vantage);
            NavigationEngine.get().setGoalAndPath(Goals.block(vantage));
        } else {
            NavigationEngine.get().setGoalAndPath(Goals.near(controllerPos.x, controllerPos.y, controllerPos.z, 2));
        }
        phase = Phase.WALKING;
        statusText = RtsI18n.zhEn("前往多方块控制器 @", "Walking to multiblock controller @") + controllerPos;
        return Status.RUNNING;
    }

    /** 按距离与视线质量依次挑选尚未尝试过的控制器无遮挡交互站位。 */
    private BlockPos3 selectNextUntriedControllerVantage(Minecraft mc) {
        java.util.List<BlockPos3> cands = InputOverrideHandler.findLineOfSightStandCandidates(mc, controllerPos, true);
        if (cands != null) {
            for (BlockPos3 cand : cands) {
                if (cand != null && !triedControllerVantages.contains(cand)) {
                    return cand;
                }
            }
        }
        return null;
    }

    private Status equipProjectorOrClick(Minecraft mc) {
        int slot = StructureLibBridge.findHologramProjectorSlot(mc.thePlayer);
        if (slot < 0) {
            failureReason = "Hologram Projector not in inventory";
            return Status.FAILED;
        }
        if (slot >= 9) {
            int hotbar = 8;
            for (int i = 8; i >= 0; i--) {
                if (mc.thePlayer.inventory.mainInventory[i] == null) {
                    hotbar = i;
                    break;
                }
            }
            HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slot, hotbar);
            swapWaitTicks = 2;
            phase = Phase.EQUIP_SYNC;
            return Status.RUNNING;
        }
        mc.thePlayer.inventory.currentItem = slot;
        mc.playerController.updateController();
        phase = Phase.CLICKING;
        return Status.RUNNING;
    }

    private static int countNonAirAround(World world, BlockPos3 center, int radius) {
        int count = 0;
        int horizRadius = Math.max(16, radius);
        int minX = center.x - horizRadius;
        int maxX = center.x + horizRadius;
        int minZ = center.z - horizRadius;
        int maxZ = center.z + horizRadius;
        int minY = Math.max(1, center.y - 15);
        int maxY = Math.min(254, center.y + Math.max(16, radius));
        net.minecraft.world.chunk.IChunkProvider cp = world.getChunkProvider();
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
            for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                if (cp != null && !cp.chunkExists(cx, cz)) continue;
                net.minecraft.world.chunk.Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
                if (chunk == null || chunk.isEmpty()) continue;
                int x0 = Math.max(minX, cx << 4);
                int x1 = Math.min(maxX, (cx << 4) + 15);
                int z0 = Math.max(minZ, cz << 4);
                int z1 = Math.min(maxZ, (cz << 4) + 15);
                for (int x = x0; x <= x1; x++) {
                    int lx = x & 15;
                    for (int z = z0; z <= z1; z++) {
                        int lz = z & 15;
                        for (int y = minY; y <= maxY; y++) {
                            Block b = chunk.getBlock(lx, y, lz);
                            if (b != null && b != net.minecraft.init.Blocks.air && !b.isAir(world, x, y, z)) {
                                count++;
                            }
                        }
                    }
                }
            }
        }
        return count;
    }

    @Override
    public String getStatusText() {
        return statusText;
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    private void closeVerification(Minecraft mc) {
        if (remoteCheck != null) remoteCheck.cancel();
        remoteCheck = null;
        remoteFormed = null;
        if (verifyingWindow) HeadlessContainerHelper.closeServerContainerSafely(mc);
        else if (verifyOpen != null) verifyOpen.cancel(mc);
        verifyOpen = null;
        verifyingWindow = false;
    }

    @Override
    public void cancel(Minecraft mc) {
        closeVerification(mc);
        if (fetchProjector != null) {
            fetchProjector.cancel(mc);
            fetchProjector = null;
        }
        NavigationEngine.get().cancel();
    }
}
