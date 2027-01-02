package com.gtnhrts.production.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.building.projection.DemolitionManager;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.mixin.early.MixinPlayerControllerMP;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.control.NavigationInputBridge;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.production.execution.GtnhToolMatchLogic;
import com.gtnhrts.production.execution.GtnhToolMatcher;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.network.play.client.C03PacketPlayer;

/**
 * 100% 合法生存模式的精准方块与 GT 机器拆卸挖掘步骤。
 *
 * <p>核心安全增强特性：
 * <ol>
 *   <li><b>GTNH 工具与挖掘等级匹配（{@link GtnhToolMatcher}）</b>：综合查询 GTNH 内置的
 *       {@code WailaHarvestability}、Forge 挖掘等级、GT5u 扳手 / 剪线钳 / 撬棍、IC2 扳手，
 *       以及匠魂 / IguanaTweaks 工具规则；开启 {@code avoidAoEToolsForDemolition} 时严格拒绝 3x3 AoE 工具！</li>
 *   <li><b>超高速 / 秒破防误拆保护</b>：绝不跨 tick 盲目死按原始 {@code CLICK_LEFT}
 *       （否则使用金刚杵 Vajra、HV/IV 电钻或满急迫钴镐时，一旦目标破损就会顺着 {@code mc.objectMouseOver}
 *       瞬间打穿误拆相邻或后方方块！）。改为直接驱动严格锁定坐标 {@code (pos.x, pos.y, pos.z)} 的
 *       {@code playerController.clickBlock} / {@code onPlayerDamageBlock}，在 {@code relHardness >= 0.35F}
 *       时改用单点脉冲发包，方块破损瞬间立即调用 {@code resetBlockRemoving()} 并强制执行破损后冷却！</li>
 *   <li><b>2 格深坑边缘潜行微调</b>：当导航系统的 {@code GoalBlock} 容差使玩家停在距 2 格深坑沿
 *       差 0.2 格处够不着坑底时，安全按住潜行键探身至坑边。</li>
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
    private int repositionAttempts;
    private final java.util.Set<BlockPos3> vantages = new java.util.LinkedHashSet<>();
    private int missedStands;
    private boolean routeBlocked;

    public boolean routeBlocked() { return routeBlocked; }

    private void approachVantages(Minecraft mc) {
        var nav = NavigationEngine.get();
        nav.approach(new Goals.VisibleStand(pos, vantages, false),
                false, false, !nav.canUseFlightVantages(mc));
    }
    private int vantageNudgeTicks;
    private int swapWaitTicks;
    private int mineTicks;
    private boolean startedDamagePacket;
    private int instantSettleTicks;
    private int instantTapRetries;
    private int postBreakCooldownTicks;
    private int collectTicks;
    private boolean collectWalkStarted;
    /** 当前挖掘阶段选定并锁定的快捷栏工具槽位（0..8），防止多 tick 挖掘中途被意外切走。 */
    private int equippedHotbarSlot = -1;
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

    private boolean requireMatchedTool;
    private DemolitionManager.DemolitionTarget original;
    private boolean queued;
    private net.minecraft.item.ItemStack selectedTool;
    private boolean reselectedTool;

    public MineBlockAction(DemolitionManager.DemolitionTarget original, boolean queued, boolean avoidAoE) {
        this(original.pos, true, avoidAoE);
        this.original = original;
        this.queued = queued;
    }

    private boolean targetStillValid(Minecraft mc) {
        if (original == null) return true;
        DemolitionManager manager = DemolitionManager.get();
        return (!queued || (manager.isAutoDemolishEnabled()
                && manager.getTarget(original.dimensionId, pos) == original)) && original.validIn(mc.theWorld);
    }

    private boolean handStillSafe(Minecraft mc) {
        var held = mc.thePlayer.getCurrentEquippedItem();
        if ((enforceExactToolAndNoAoE || (original != null && RtsConfig.avoidAoEToolsForDemolition))
                && GtnhToolMatcher.isAreaOfEffectTool(held)) return false;
        if (selectedTool == null) return held == null;
        return held != null && held.getItem() == selectedTool.getItem()
                && (!held.getHasSubtypes() || held.getItemDamage() == selectedTool.getItemDamage())
                && net.minecraft.item.ItemStack.areItemStackTagsEqual(selectedTool, held)
                && (lastToolMatch == null || lastToolMatch.slot < 0 || GtnhToolMatcher.isToolStackUsable(held));
    }

    private Status unsafe(Minecraft mc) {
        String reason;
        if (original != null && original.dimensionId != DemolitionManager.dimensionOf(mc.theWorld))
            reason = RtsI18n.zhEn("已离开拆除目标所在维度", "Left the demolition dimension");
        else if (!mc.theWorld.blockExists(pos.x, pos.y, pos.z))
            reason = RtsI18n.zhEn("拆除目标所在区块尚未加载", "Demolition chunk is not loaded");
        else if (!targetStillValid(mc))
            reason = RtsI18n.zhEn("拆除标记或目标方块已变化", "Demolition mark or target block changed");
        else reason = RtsI18n.zhEn("没有可安全使用的单方块工具或空手槽", "No safe single-block tool or free hand");
        cancel(mc);
        failureReason = reason + " @" + pos;
        return Status.FAILED;
    }

    private Status reselectHand(Minecraft mc) {
        if (requireMatchedTool || reselectedTool) return unsafe(mc);
        stopBreaking(mc);
        reselectedTool = true;
        return prepareToolAndStartMining(mc);
    }

    /** 临时拆回带液体的储罐时，工具失效或切换失败都不能退回徒手挖掘。 */
    MineBlockAction requireMatchedTool() {
        requireMatchedTool = true;
        return this;
    }

    public BlockPos3 getPos() {
        return pos;
    }

    public GtnhToolMatcher.MatchResult getLastToolMatch() {
        return lastToolMatch;
    }

    /** 可无头测试的纯 Java 策略：判定第 1 tick 是否满足零寻路原地直接开挖条件。 */
    public static final class InPlacePolicy {
        private InPlacePolicy() {}

        public static boolean shouldStartMiningImmediatelyOnTick1(boolean hasReachableUnobstructedHit,
                                                                  int matchedToolSlot,
                                                                  boolean matchedExactOrBareHand) {
            if (!hasReachableUnobstructedHit) return false;
            if (matchedToolSlot == GtnhToolMatchLogic.SLOT_UNBREAKABLE
                    || matchedToolSlot == GtnhToolMatchLogic.SLOT_REJECTED_ONLY_AOE) {
                return false;
            }
            if (matchedToolSlot == GtnhToolMatchLogic.SLOT_NONE) {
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
        if (original != null && (original.dimensionId != DemolitionManager.dimensionOf(mc.theWorld)
                || !mc.theWorld.blockExists(pos.x, pos.y, pos.z))) return unsafe(mc);
        Block blk = mc.theWorld.getBlock(pos.x, pos.y, pos.z);
        boolean isAir = blk == null || blk.isAir(mc.theWorld, pos.x, pos.y, pos.z);
        if (!isAir && phase != Phase.COLLECT_WAIT && phase != Phase.POST_BREAK_COOLDOWN
                && !targetStillValid(mc)) return unsafe(mc);

        switch (phase) {
            case WALKING: {
                if (isAir) return Status.DONE;
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, pos);
                if (hit != null) {
                    if (pathStarted) {
                        NavigationEngine.get().cancel();
                    } else {
                        NavigationEngine.get().input().clearAllKeys();
                    }
                    Status prep = prepareToolAndStartMining(mc);
                    if (prep == Status.RUNNING && phase == Phase.MINING) {
                        // 当前已处于合法挖掘距离内 + 视线无遮挡 + 对应工具已装备在快捷栏：
                        // 在第 1 tick 直接开始挖掘，无需调用 NavigationEngine.setGoalAndPath！
                        return executeMiningTick(mc, blk, hit);
                    }
                    return prep;
                }
                if (!pathStarted) {
                    pathStarted = true;
                    vantageNudgeTicks = 0;
                    // 当前位置实测没有命中。让一次搜索比较所有能看见且够得到的落脚点和悬停点。
                    missedStands = 0;
                    vantages.clear();
                    vantages.addAll(InputOverrideHandler.fullReachVantages(mc, pos, null));
                    if (!vantages.isEmpty()) {
                        approachVantages(mc);
                    } else {
                        NavigationEngine.get().approach(Goals.near(pos.x, pos.y, pos.z, 2), false, false);
                    }
                    return Status.RUNNING;
                }
                NavigationEngine.State st = NavigationEngine.get().getState();
                if (st == NavigationEngine.State.ARRIVED || st == NavigationEngine.State.IDLE) {
                    InputOverrideHandler.AimHit arrivedHit = InputOverrideHandler.findReachableBlockHit(mc, pos);
                    if (arrivedHit != null) {
                        NavigationEngine.get().input().clearAllKeys();
                        Status prep = prepareToolAndStartMining(mc);
                        if (prep == Status.RUNNING && phase == Phase.MINING) {
                            return executeMiningTick(mc, blk, arrivedHit);
                        }
                        return prep;
                    }
                    var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    if (!vantages.isEmpty() && pos.y < feet.y && mc.thePlayer.onGround
                            && !NavigationEngine.get().isActuallyFlying(mc) && vantageNudgeTicks < 20) {
                        vantageNudgeTicks++;
                        double dx = (pos.x + 0.5D) - mc.thePlayer.posX;
                        double dz = (pos.z + 0.5D) - mc.thePlayer.posZ;
                        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                        InputOverrideHandler in = NavigationEngine.get().input();
                        in.clearAllKeys();
                        in.setLookTarget(new com.gtnhrts.navigation.api.Rotation(yaw, 55.0F), false);
                        in.setInput(InputOverrideHandler.Input.SNEAK, true);
                        in.setInput(InputOverrideHandler.Input.MOVE_FORWARD, true);
                        return Status.RUNNING;
                    }
                    NavigationEngine.get().input().clearAllKeys();
                    if (vantages.remove(feet) && !vantages.isEmpty() && ++missedStands < 3) {
                        vantageNudgeTicks = 0;
                        approachVantages(mc);
                        return Status.RUNNING;
                    }
                    routeBlocked = true;
                    failureReason = RtsI18n.zhEn("当前位置够不到拆除面或视线被挡", "Demolition face is out of reach or obstructed");
                    return Status.FAILED;
                }
                if (st == NavigationEngine.State.FAILED) {
                    routeBlocked = true;
                    failureReason = RtsI18n.zhEn("暂时找不到能触及拆除面的路线", "No reachable demolition stand")
                            + " @" + pos + " (" + vantages.size() + ")";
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
                            NavigationEngine.get().input().faceInteraction(mc.thePlayer, aim.rotation);
                            if (mc.getNetHandler() != null) {
                                mc.getNetHandler().addToSendQueue(new C03PacketPlayer.C05PacketPlayerLook(
                                        aim.rotation.yaw, aim.rotation.pitch, mc.thePlayer.onGround));
                            }
                            if (!targetStillValid(mc)) return unsafe(mc);
                            if (!handStillSafe(mc)) return reselectHand(mc);
                            ((MixinPlayerControllerMP) mc.playerController).gtnhrts$syncCurrentPlayItem();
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
                            NavigationEngine.get().approach(Goals.near(
                                    (int) Math.floor(d.posX), dy, (int) Math.floor(d.posZ), 1), false, false);
                            break;
                        }
                    }
                }
                if (--collectTicks <= 0) {
                    NavigationEngine.get().cancel();
                    return Status.DONE;
                }
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private Status executeMiningTick(Minecraft mc, Block blk, InputOverrideHandler.AimHit precomputedAim) {
        // 每 tick 强制校验并恢复已锁定的快捷栏挖掘工具槽位，确保服务端手持物品与客户端破损计算一致
        if (equippedHotbarSlot >= 0 && equippedHotbarSlot < 9
                && mc.thePlayer.inventory.currentItem != equippedHotbarSlot) {
            mc.thePlayer.inventory.currentItem = equippedHotbarSlot;
            mc.playerController.updateController();
        }
        // Bug #10：挖掘中途一旦检测到工具损坏或濒临碎裂立即中断重配，绝不傻傻空手硬撸 400 tick！
        if (requireMatchedTool && (mc.thePlayer.getCurrentEquippedItem() == null
                || !GtnhToolMatcher.isToolStackUsable(mc.thePlayer.getCurrentEquippedItem())
                || GtnhToolMatcher.isAreaOfEffectTool(mc.thePlayer.getCurrentEquippedItem())
                || !GtnhToolMatcher.collectToolClasses(mc.thePlayer.getCurrentEquippedItem()).contains("wrench"))) {
            stopBreaking(mc);
            failureReason = "临时储罐拆卸工具已变化";
            return Status.FAILED;
        }
        if (lastToolMatch != null && lastToolMatch.slot >= 0) {
            net.minecraft.item.ItemStack curHeld = mc.thePlayer.inventory.getCurrentItem();
            if (curHeld == null || ToolSet1710.isBrokenOrNearBreaking(curHeld)) {
                stopBreaking(mc);
                return prepareToolAndStartMining(mc);
            }
        }
        MixinPlayerControllerMP accessor =
                (MixinPlayerControllerMP) mc.playerController;
        if (++mineTicks > 400) {
            boolean wasHitting = accessor != null && accessor.gtnhrts$isHittingBlock();
            float lastDmg = accessor != null ? accessor.gtnhrts$getBlockDamage() : 0.0F;
            stopBreaking(mc);
            GtnhRtsMod.LOG.warn("[MineBlock] Mining @{} timed out after 400 ticks (hitting={}, dmg={}, slot={}, diag={})",
                    pos, wasHitting, lastDmg, mc.thePlayer.inventory.currentItem,
                    lastToolMatch != null ? lastToolMatch.diagnostic : "none");
            failureReason = "Mining @" + pos + " timed out after 400 ticks";
            return Status.FAILED;
        }
        // 仅当达到 90 tick 倍数且挖掘破损进度确实停滞在 <= 0.01F 时才重新寻路换站位，绝不打断正在正常推进的高硬度方块挖掘
        if (GtnhToolMatchLogic.shouldRepositionDuringMining(
                mineTicks,
                repositionAttempts,
                accessor != null && accessor.gtnhrts$isHittingBlock(),
                accessor != null ? accessor.gtnhrts$getBlockDamage() : 0.0F)) {
            repositionAttempts++;
            stopBreaking(mc);
            pathStarted = false;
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

        if (!targetStillValid(mc)) return unsafe(mc);
        if (!handStillSafe(mc)) return reselectHand(mc);
        // 实时超速 / 秒破风险分级处理：
        // 1) 真正的 1-tick 瞬间秒破（liveRel >= 1.0F，例如金刚杵、效率 V + 急迫 II 挖软方块）：
        //    严禁按下 CLICK_LEFT！仅发送唯一一个锁定目标坐标的 clickBlock(pos) 并转入 WAIT_INSTANT_SETTLE，
        //    确保绝无任何多余数据包泄露误伤到相邻或后方方块！
        EntityPlayerSP player = mc.thePlayer;
        float liveRel = blk.getPlayerRelativeBlockHardness(player, mc.theWorld, pos.x, pos.y, pos.z);
        if (liveRel >= 1.0F) {
            // 单 tick 秒破方块前先解除持续挖掘保护标志，并同步当前手持槽位后直接发送单击破坏包
            NavigationInputBridge.setBreakingBlock(false);
            NavigationEngine.get().input().setInput(InputOverrideHandler.Input.CLICK_LEFT, false);
            NavigationEngine.get().input().faceInteraction(player, aim.rotation);
            if (mc.getNetHandler() != null) {
                mc.getNetHandler().addToSendQueue(new C03PacketPlayer.C05PacketPlayerLook(
                        aim.rotation.yaw, aim.rotation.pitch, player.onGround));
            }
            // 秒破点击前强制同步服务端当前快捷栏手持槽位，确保工具挖掘等级立即生效
            accessor.gtnhrts$syncCurrentPlayItem();
            mc.playerController.clickBlock(pos.x, pos.y, pos.z, aim.hit.sideHit);
            player.swingItem();
            instantSettleTicks = 0;
            phase = Phase.WAIT_INSTANT_SETTLE;
            return Status.RUNNING;
        }

        // 2) 多 tick 持续挖掘（0 < liveRel < 1.0F，例如 GT 扳手、电钻、普通镐、木头）：
        //    - 当打开了 3D 建造/指挥官 GUI、启用了 RTS 外部视角相机、处于生产视角保持模式或游戏窗口未获焦点时，
        //      MC 1.7.10 会跳过 func_147115_a() 或因 !inGameHasFocus 每 tick 调用 resetBlockRemoving()！
        //      此时必须置位 NavigationInputBridge.setBreakingBlock(true) 激活 MixinPlayerControllerMPGuard，
        //      并直接驱动合法生存模式的 playerController.clickBlock / onPlayerDamageBlock，
        //      严格锁定目标坐标 (pos.x, pos.y, pos.z) 并同步发送 C05PacketPlayerLook。
        //    - 否则在常规第一人称聚焦状态下，锁定视角朝向、核验 mc.objectMouseOver == pos，
        //      并按住 CLICK_LEFT（一旦在 Phase.START 检测到 isAir==true 立即松开 -> 零附带误伤）。
        InputOverrideHandler in = NavigationEngine.get().input();
        in.setLookTarget(aim.rotation, false);
        in.faceInteraction(player, aim.rotation);
        boolean directControllerMode = GtnhToolMatchLogic.shouldUseDirectControllerBreaking(
                mc.currentScreen != null,
                mc.renderViewEntity != player,
                mc.inGameHasFocus,
                in.keepsPlayerView());
        if (directControllerMode || original != null) {
            in.setInput(InputOverrideHandler.Input.CLICK_LEFT, false);
            // 置位持续挖掘守卫标志以阻止失焦/GUI 状态下原版 resetBlockRemoving() 每 tick 清零破损进度，并在挖掘状态丢失时重发 clickBlock
            NavigationInputBridge.setBreakingBlock(
                    GtnhToolMatchLogic.requiresBreakingBlockGuard(true, false));
            accessor.gtnhrts$syncCurrentPlayItem();
            if ((!startedDamagePacket || !accessor.gtnhrts$isHittingBlock() || (mineTicks % 4 == 0))
                    && mc.getNetHandler() != null) {
                mc.getNetHandler().addToSendQueue(new C03PacketPlayer.C05PacketPlayerLook(
                        aim.rotation.yaw, aim.rotation.pitch, player.onGround));
            }
            if (!startedDamagePacket || !accessor.gtnhrts$isHittingBlock()) {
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
            // 准星已精确锁定目标方块时，通过 aimToBreak 持续保持朝向并按下左键推进挖掘
            in.aimToBreak(pos, aim);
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
        if (requireMatchedTool && (match.slot < 0 || !match.matchedExactToolAndLevel)) {
            failureReason = "没有可安全拆回临时储罐的工具";
            return Status.FAILED;
        }
        // 记录本次精准挖掘选出的工具槽位与匹配诊断摘要以便排查挖掘超时
        GtnhRtsMod.LOG.info("[MineBlock] Preparing mine @{} (matchedSlot={}, diag={})",
                pos, match.slot, match.diagnostic);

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
            // 软方块无对口工具回退（如无铲/斧挖泥土、木头、作物架）：主动切走任何 AoE 范围工具！
            if (!selectNonAoEHandSlot(mc)) return unsafe(mc);
            rememberHand(player);
            equippedHotbarSlot = player.inventory.currentItem;
            startedDamagePacket = false;
            phase = Phase.MINING;
            return Status.RUNNING;
        }
        if (match.slot == GtnhToolMatcher.SLOT_NONE) {
            // 徒手即可安全挖掘的方块：确保手中没有误握任何 AoE 范围工具！
            if (!selectNonAoEHandSlot(mc)) return unsafe(mc);
            rememberHand(player);
            equippedHotbarSlot = player.inventory.currentItem;
            startedDamagePacket = false;
            phase = Phase.MINING;
            return Status.RUNNING;
        }

        selectedTool = player.inventory.mainInventory[match.slot].copy();
        if (match.slot < 9) {
            player.inventory.currentItem = match.slot;
            // 锁定已切入的快捷栏目标工具槽位，供挖掘循环逐 tick 守护
            equippedHotbarSlot = match.slot;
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
            if (requireMatchedTool || enforceExactToolAndNoAoE) {
                failureReason = "无法切换已选拆卸工具";
                return Status.FAILED;
            }
            GtnhRtsMod.LOG.warn("[MineBlock] Failed to swap tool from inv slot {} to hotbar {} for @{}; falling back to safe non-AoE slot",
                    match.slot, hotbarSlot, pos);
            if (!selectNonAoEHandSlot(mc)) return unsafe(mc);
            rememberHand(player);
            equippedHotbarSlot = player.inventory.currentItem;
            startedDamagePacket = false;
            phase = Phase.MINING;
            return Status.RUNNING;
        }
        // 工具已从主背包交换至快捷栏并选中，记录当前快捷栏槽位后等待同步生效
        equippedHotbarSlot = player.inventory.currentItem;
        mc.playerController.updateController();
        swapWaitTicks = 2;
        phase = Phase.EQUIP_SYNC;
        return Status.RUNNING;
    }

    private void rememberHand(EntityPlayerSP player) {
        var held = player.getCurrentEquippedItem();
        selectedTool = held == null ? null : held.copy();
    }

    private static boolean selectNonAoEHandSlot(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return false;
        int cur = mc.thePlayer.inventory.currentItem;
        if (cur >= 0 && cur < 9 && !GtnhToolMatcher.isAreaOfEffectTool(mc.thePlayer.inventory.mainInventory[cur])) {
            return true;
        }
        for (int i = 0; i < 9; i++) {
            if (mc.thePlayer.inventory.mainInventory[i] == null) {
                mc.thePlayer.inventory.currentItem = i;
                mc.playerController.updateController();
                return true;
            }
        }
        for (int i = 0; i < 9; i++) {
            if (!GtnhToolMatcher.isAreaOfEffectTool(mc.thePlayer.inventory.mainInventory[i])) {
                mc.thePlayer.inventory.currentItem = i;
                mc.playerController.updateController();
                return true;
            }
        }
        return false;
    }

    private void stopBreaking(Minecraft mc) {
        // 停止或取消挖掘时立即复位持续挖掘 Mixin 保护标志位，恢复原版控制器行为
        NavigationInputBridge.setBreakingBlock(false);
        InputOverrideHandler input = NavigationEngine.get().input();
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
        NavigationEngine.get().cancel();
    }
}
