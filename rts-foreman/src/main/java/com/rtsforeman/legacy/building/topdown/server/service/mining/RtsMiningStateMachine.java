package com.rtsforeman.legacy.building.topdown.server.service.mining;

import com.rtsforeman.legacy.building.topdown.BuildingModule;
import com.rtsforeman.legacy.building.topdown.server.history.HistoryBlockRecord;
import com.rtsforeman.legacy.building.topdown.server.history.ServerHistoryManager;
import com.rtsforeman.legacy.building.topdown.server.pipeline.core.PipelineContext;
import com.rtsforeman.legacy.building.topdown.server.pipeline.core.PipelinePipe;
import com.rtsforeman.legacy.building.topdown.server.pipeline.core.WorkflowPipeline;
import com.rtsforeman.legacy.building.topdown.server.pipeline.sync.HistoryRecordPipe;
import com.rtsforeman.legacy.building.topdown.server.pipeline.tool.ToolReturnPipe;
import com.rtsforeman.legacy.building.topdown.server.pipeline.validation.SessionValidatePipe;
import com.rtsforeman.legacy.building.topdown.server.loadout.RtsMiningRules;
import com.rtsforeman.legacy.building.topdown.server.protection.RtsClaimProtectionService;
import com.rtsforeman.legacy.building.topdown.server.service.ServiceRegistry;
import com.rtsforeman.legacy.building.topdown.server.service.placement.RtsPlacementSound;
import com.rtsforeman.legacy.building.topdown.server.storage.resolver.RtsLinkedStorageResolver;
import com.rtsforeman.legacy.building.topdown.server.storage.session.RtsStorageSession;
import com.rtsforeman.legacy.building.topdown.server.task.RtsEffectAccumulator;
import com.rtsforeman.legacy.building.topdown.server.task.mining.MiningSliceResult;
import com.rtsforeman.legacy.building.topdown.server.task.mining.MiningTaskCodec;
import com.rtsforeman.legacy.building.topdown.server.task.mining.MiningTaskState;
import com.rtsforeman.legacy.building.topdown.server.task.mining.MiningWaitHint;
import com.rtsforeman.legacy.building.topdown.server.workflow.core.RtsWorkflowEngine;
import com.rtsforeman.legacy.building.topdown.platform.block.BlockState;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import com.rtsforeman.legacy.building.topdown.platform.math.EnumFacing;
import com.rtsforeman.legacy.building.topdown.platform.interaction.EnumHand;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import net.minecraft.world.WorldServer;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Collections;
import java.util.Optional;

/**
 * 单方块远程挖掘进度的服务端状态机。
 *
 * <p>此类负责每 tick 的挖掘进度累积循环（{@link #tickActiveMining}）以及底层方块破坏辅助方法
 * （{@link #destroyMinedBlock}、{@link #computeRemoteDestroyStep}）。所有方法均为无状态实现——
 * 全部可变状态均保存在 {@link RtsStorageSession} 中。</p>
 *
 * <p><b>相比早期单体实现的改进：</b>
 * <ul>
 *   <li>不再错误排除含水方块（waterlogged blocks）。</li>
 *   <li>原版连带破坏的多格结构（门、床、双格植物等）现在也会被纳入历史记录跟踪。</li>
 *   <li>临时切换玩家上下文的辅助方法保持为包级私有。</li>
 * </ul>
 */
public final class RtsMiningStateMachine {

    /**
     * 工作流条目 ID 现在存储在 {@link com.rtsforeman.legacy.building.topdown.server.storage.state.RtsMiningState#workflowEntryId}
     * 中，而非使用独立的静态 WORKFLOW_ENTRY_IDS 映射。
     * 消除了两套平行追踪系统导致的不一致风险。
     */

    private RtsMiningStateMachine() {
    }

    // =========================================================================
    //  挖掘作业队列
    // =========================================================================

    /**
     * 单个排队等待中的挖掘作业，在当前挖掘操作完成后激活执行。
     *
     * <p>类似于 {@link com.rtsforeman.legacy.building.topdown.server.service.placement.RtsPlacementBatch.PlaceBatchJob}，
     * 但专门面向挖掘操作。每个作业都携带独立的工作流条目 ID 与目标坐标列表，
     * 使多个范围挖掘任务可以在先进先出（FIFO）队列中共存。</p>
     *
     * @param workflowEntryId 跟踪该作业进度的工作流条目 ID
     * @param targets         待破坏的目标方块坐标列表
     * @param totalTargets    校验损耗前的初始目标方块总数
     */
    public static final class MiningJob {
        private final int workflowEntryId; private final Deque<BlockPos> targets; private final int totalTargets;
        public MiningJob(int workflowEntryId, Deque<BlockPos> targets, int totalTargets) {
            this.workflowEntryId=workflowEntryId; this.targets=targets; this.totalTargets=totalTargets;
        }
        public int workflowEntryId(){return workflowEntryId;} public Deque<BlockPos> targets(){return targets;}
        public int totalTargets(){return totalTargets;}
    }

    /** 单次任务调度片产生的真实挖掘结果。 */
    public static final class MiningAdvance {
        private final int processedUnits,succeededUnits,failedUnits;
        private final boolean operationEnded,waitingForBuffer;
        public MiningAdvance(int processedUnits,int succeededUnits,int failedUnits,
                boolean operationEnded,boolean waitingForBuffer){this.processedUnits=processedUnits;
            this.succeededUnits=succeededUnits;this.failedUnits=failedUnits;this.operationEnded=operationEnded;
            this.waitingForBuffer=waitingForBuffer;}
        public int processedUnits(){return processedUnits;} public int succeededUnits(){return succeededUnits;}
        public int failedUnits(){return failedUnits;} public boolean operationEnded(){return operationEnded;}
        public boolean waitingForBuffer(){return waitingForBuffer;}
        public static MiningAdvance idle() {
            return new MiningAdvance(0, 0, 0, false, false);
        }

        public static MiningAdvance ended(int processed, int succeeded, int failed) {
            return new MiningAdvance(processed, succeeded, failed, true, false);
        }

        public static MiningAdvance bufferBlocked() {
            return new MiningAdvance(0, 0, 0, false, true);
        }

        public MiningAdvance plus(MiningAdvance other) {
            return new MiningAdvance(
                    processedUnits + other.processedUnits,
                    succeededUnits + other.succeededUnits,
                    failedUnits + other.failedUnits,
                    operationEnded || other.operationEnded,
                    waitingForBuffer || other.waitingForBuffer);
        }
    }

    /**
     * 激活队列中的下一个挖掘作业：将其数据加载至会话的活动挖掘状态字段中，
     * 并更新工作流条目 ID 跟踪映射。
     */
    public static void tickActiveMining(EntityPlayerMP player, RtsStorageSession session) {
        tickActiveMining(player, session, RtsMiningValidator.ultimineBlocksPerTick(), Long.MAX_VALUE);
    }

    /** 在统一任务引擎分配的双预算内推进挖掘。 */
    public static MiningAdvance tickActiveMining(EntityPlayerMP player, RtsStorageSession session,
            int maxUnits, long deadlineNanos) {
        if (session.miningDropBuffer.isFull()) {
            return MiningAdvance.bufferBlocked();
        }
        // 工作流是否仍存在由 Task Engine 执行器校验；暂停状态只由 TaskRecord 决定。
        int entryId = session.mining.workflowEntryId;
        if (entryId >= 0) {
            Optional<?> tokenOpt = RtsWorkflowEngine.getInstance().from(player, entryId);
            if (!tokenOpt.isPresent()) {
                BuildingModule.LOGGER.warn("[RtsMiningStateMachine] tickActiveMining: workflow token not found for entryId={}, stopping for {}", entryId, player.getGameProfile().getName());
                // 工作流已被关闭（删除），停止挖掘操作
                cancelMiningTask(player, session, entryId);
                return MiningAdvance.ended(0, 0, 0);
            }
        }

        if (session.mining.miningPos == null) {
            if (!session.mining.ultimineTargets.isEmpty()) {
                return RtsUltimineProcessor.processUltimineTargets(player, session, maxUnits, deadlineNanos);
            }
            return MiningAdvance.ended(0, 0, 0);
        }
        if (!RtsLinkedStorageResolver.canAccessWorldTarget(player, session.mining.miningPos)) {
            stopCurrentMiningTask(player, session);
            return MiningAdvance.ended(1, 0, 1);
        }
        if (!RtsClaimProtectionService.canBreakBlock(player, session.mining.miningPos, session.mining.miningFace)) {
            stopCurrentMiningTask(player, session);
            return MiningAdvance.ended(1, 0, 1);
        }

        WorldServer level = player.getServerForPlayer();
        BlockPos pos = session.mining.miningPos;
        BlockState state = BlockState.fromWorld(level, pos);
        // 修复：不再错误排除含水方块
        if (!RtsMiningValidator.isBreakableBlock(state)
                || !RtsMiningValidator.hasValidDestroySpeed(state, level, pos)) {
            stopCurrentMiningTask(player, session);
            return MiningAdvance.ended(1, 0, 1);
        }
        if (RtsMiningValidator.isToolNearBreak(player, session)) {
            stopCurrentMiningTask(player, session);
            return MiningAdvance.ended(1, 0, 1);
        }

        float step = MiningSpeedCalculator.computeRemoteDestroyStep(player, state, pos, session.mining.miningToolSlot,
                session.mining.miningToolLease.stack(), session.mining.miningSelectedToolRequested);
        if (step <= 0.0F) {
            return MiningAdvance.idle();
        }

        session.mining.miningProgress += step;
        if (session.mining.miningProgress < 1.0F) {
            int stage = RtsMiningValidator.visibleMiningStage(session.mining.miningProgress);
            if (stage != session.mining.miningStage) {
                com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.sendBlockBreakProgress(level, player.getEntityId(), pos, stage);
                RtsMiningNetworkHelper.sendMineProgress(player, pos, stage);
                session.mining.miningStage = stage;
            }
            return MiningAdvance.idle();
        }

        // --- 挖掘进度已满：执行方块破坏 ---

        // 捕获破坏前的方块状态以记录撤销历史（必须在真正破坏前执行）
        HistoryBlockRecord preRecord = ServerHistoryManager.captureBlock(player.getServerForPlayer(), pos);
        // 同时捕获相邻六方向方块状态，用于跟踪多格结构连带破坏
        List<HistoryBlockRecord> neighborRecords = MultiBlockTracker.captureNeighborRecords(player.getServerForPlayer(), pos);

        MiningBreakResult result = destroyMinedBlock(player, session, pos, session.mining.miningToolSlot);
        com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.sendBlockBreakProgress(level, player.getEntityId(), pos, -1);

        if (result.broken() && !session.mining.ultimineTargets.isEmpty()) {
            // 属于连锁挖掘批次的一部分 —— 推进至下一个目标方块
            removeUltimineTarget(session, pos);
            session.mining.ultimineProcessedTargets = Math.max(session.mining.ultimineProcessedTargets, 1);
            session.mining.ultimineBrokenTargets++;
            if (preRecord != null) {
                session.mining.ultimineProcessedPositions.add(preRecord);
            }
            // 记录连带破坏的多格结构附属方块
            MultiBlockTracker.recordCollateralBlocks(player.getServerForPlayer(), session, neighborRecords, pos);
            reportWorkflowResult(player, session, 1, 0);
            // 连锁挖掘中途进度：只延迟标脏，避免每方块一次同步刷新储存页。
            // 完整的 afterModification（含页面刷新和持久化）在 finalizeMiningOperation 中执行
            session.mining.miningPos = null;
            session.mining.miningProgress = 0.0F;
            session.mining.miningStage = -1;
            MiningAdvance tail = RtsUltimineProcessor.processUltimineTargets(
                    player, session, Math.max(0, maxUnits - 1), deadlineNanos);
            return new MiningAdvance(1, 1, 0, false, false).plus(tail);
        }

        // 单方块挖掘模式 —— 完成并收尾
        RtsMiningNetworkHelper.clearMineProgress(player, pos);
        List<HistoryBlockRecord> miningRecords = new ArrayList<HistoryBlockRecord>();
        if (result.broken()) {
            if (preRecord != null) {
                miningRecords.add(preRecord);
            }
            // 追加连带破坏的附属方块记录
            for (HistoryBlockRecord nr : neighborRecords) {
                BlockState currentState = BlockState.fromWorld(player.getServerForPlayer(), nr.pos());
                if (currentState.getBlock() == Blocks.air && nr.state().getBlock() != Blocks.air) {
                    miningRecords.add(nr);
                }
            }
        }
        reportWorkflowResult(player, session, result.broken() ? 1 : 0, result.broken() ? 0 : 1);
        finalizeMiningOperation(player, session, miningRecords, session.mining.miningFace);
        return MiningAdvance.ended(1, result.broken() ? 1 : 0, result.broken() ? 0 : 1);
    }

    /**
     * 将当前活动挖掘冻结成纯值状态；后续 detached slice 不再读取这些 Session cursor 字段。
     */
    public static MiningTaskState snapshotDetachedActive(RtsStorageSession session) {
        if (session == null) throw new IllegalArgumentException("session 不能为空");
        com.rtsforeman.legacy.building.topdown.server.storage.state.RtsMiningState mining = session.mining;
        List<BlockPos> remaining = new ArrayList<BlockPos>();
        MiningTaskState.Mode mode;
        if (mining.miningPos != null) {
            mode = MiningTaskState.Mode.PROGRESSIVE_SINGLE;
            remaining.add(mining.miningPos.toImmutable());
            for (BlockPos target : mining.ultimineTargets) {
                if (!target.equals(mining.miningPos)) remaining.add(target.toImmutable());
            }
        } else {
            mode = MiningTaskState.Mode.BATCH;
            for (BlockPos target : mining.ultimineTargets) remaining.add(target.toImmutable());
        }
        if (remaining.isEmpty()) throw new IllegalArgumentException("当前 Session 没有活动挖掘目标");
        int cursor = Math.max(0, mining.ultimineProcessedTargets);
        int succeeded = Math.max(0, Math.min(cursor, mining.ultimineBrokenTargets));
        int total = Math.max(cursor + remaining.size(), Math.max(1, mining.ultimineTotalTargets));
        List<NBTTagCompound> history = new ArrayList<NBTTagCompound>();
        for (HistoryBlockRecord record : mining.ultimineProcessedPositions) history.add(MiningTaskCodec.encodeHistory(record));
        return new MiningTaskState(
                mode, mining.workflowEntryId, remaining,
                total, cursor, succeeded, Math.max(0, cursor - succeeded),
                mining.miningFace, mining.miningToolSlot,
                mining.miningSelectedToolRequested, mining.miningToolProtectionEnabled,
                Math.max(0.0F, Math.min(0.999999F, mining.miningProgress)),
                Math.max(-1, Math.min(9, mining.miningStage)), history);
    }

    /** 将旧队列中的一个 MiningJob 冻结成独立 BATCH task。 */
    public static MiningTaskState snapshotDetachedQueued(
            RtsStorageSession session, MiningJob job) {
        if (session == null || job == null || job.targets() == null || job.targets().isEmpty()) {
            throw new IllegalArgumentException("session/job 不能为空且必须包含目标");
        }
        return new MiningTaskState(
                MiningTaskState.Mode.BATCH,
                job.workflowEntryId(),
                immutablePositions(job.targets()),
                Math.max(job.totalTargets(), job.targets().size()),
                0, 0, 0,
                session.mining.miningFace,
                session.mining.miningToolSlot,
                session.mining.miningSelectedToolRequested,
                session.mining.miningToolProtectionEnabled,
                0.0F, -1, Collections.<NBTTagCompound>emptyList());
    }

    private static List<BlockPos> immutablePositions(Iterable<BlockPos> positions) {
        List<BlockPos> copy = new ArrayList<BlockPos>();
        for (BlockPos pos : positions) if (pos != null) copy.add(pos.toImmutable());
        return copy;
    }

    /**
     * 推进一个不依赖 Session mining cursor/queue 的主线程调度片。
     * Session 只提供真实工具租约、库存、掉落缓冲和 Capability；目标与生命周期只读写返回 snapshot。
     */
    public static MiningSliceResult tickDetachedMiningSlice(
            EntityPlayerMP player, RtsStorageSession session, MiningTaskState state,
            int maxUnits, long deadlineNanos) {
        if (player == null || session == null || state == null) {
            throw new IllegalArgumentException("player/session/state 不能为空");
        }
        if (state.complete()) {
            return new MiningSliceResult(state, 0, 0, 0, 0,
                    MiningSliceResult.Outcome.COMPLETE, null);
        }
        if (session.miningDropBuffer.isFull()) {
            return new MiningSliceResult(state, 0, 0, 0, 0,
                    MiningSliceResult.Outcome.WAITING, MiningWaitHint.buffer());
        }

        EnumFacing originalFace = session.mining.miningFace;
        int originalToolSlot = session.mining.miningToolSlot;
        boolean originalSelectedTool = session.mining.miningSelectedToolRequested;
        boolean originalToolProtection = session.mining.miningToolProtectionEnabled;
        session.mining.miningFace = state.face();
        session.mining.miningToolSlot = state.toolSlot();
        session.mining.miningSelectedToolRequested = state.selectedToolRequested();
        session.mining.miningToolProtectionEnabled = state.toolProtectionEnabled();
        try {
            return executeDetachedMiningSlice(player, session, state, maxUnits, deadlineNanos);
        } finally {
            // 只恢复借用的运行环境；destroyMinedBlock 对真实 tool lease 的损耗必须保留。
            session.mining.miningFace = originalFace;
            session.mining.miningToolSlot = originalToolSlot;
            session.mining.miningSelectedToolRequested = originalSelectedTool;
            session.mining.miningToolProtectionEnabled = originalToolProtection;
        }
    }

    private static MiningSliceResult executeDetachedMiningSlice(
            EntityPlayerMP player, RtsStorageSession session, MiningTaskState state,
            int maxUnits, long deadlineNanos) {
        List<BlockPos> remaining = new ArrayList<BlockPos>(state.remainingTargets());
        // 热路径保留已经编码的历史，只为本批新增记录编码一次；完整解码延后到终态。
        List<NBTTagCompound> history = new ArrayList<NBTTagCompound>();
        state.appendFrozenHistoryTo(history);
        MiningTaskState.Mode mode = state.mode();
        int processed = 0;
        int succeeded = 0;
        int failed = 0;
        float progress = state.blockProgress();
        int stage = state.visibleStage();
        int unitLimit = Math.max(0, Math.min(RtsMiningValidator.ultimineBlocksPerTick(), maxUnits));
        MiningWaitHint waitHint = null;
        boolean deferUntilNextTick = false;

        if (mode == MiningTaskState.Mode.PROGRESSIVE_SINGLE && !remaining.isEmpty()
                && unitLimit > 0 && System.nanoTime() < deadlineNanos) {
            BlockPos target = remaining.get(0);
            if (!com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.isBlockLoaded(player.getServerForPlayer(), target)) {
                waitHint = MiningWaitHint.chunk(player.dimension, target);
            } else if (RtsMiningValidator.isToolNearBreak(player, session)) {
                waitHint = MiningWaitHint.tool();
            } else if (!canDetachedMineTarget(player, target, state.face())) {
                clearDetachedProgress(player, target);
                remaining.remove(0);
                processed++;
                failed++;
                progress = 0.0F;
                stage = -1;
            } else {
                BlockState targetState = BlockState.fromWorld(player.getServerForPlayer(), target);
                float step = MiningSpeedCalculator.computeRemoteDestroyStep(
                        player, targetState, target, state.toolSlot(),
                        session.mining.miningToolLease.stack(), state.selectedToolRequested());
                if (step <= 0.0F) {
                    waitHint = MiningWaitHint.tool();
                } else {
                    progress += step;
                    if (progress < 1.0F) {
                        deferUntilNextTick = true;
                        int nextStage = RtsMiningValidator.visibleMiningStage(progress);
                        if (nextStage != stage) {
                            com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.sendBlockBreakProgress(player.getServerForPlayer(), player.getEntityId(), target, nextStage);
                            RtsMiningNetworkHelper.sendMineProgress(player, target, nextStage);
                            stage = nextStage;
                        }
                    } else {
                        boolean broken = destroyDetachedTarget(player, session, target, history);
                        clearDetachedProgress(player, target);
                        remaining.remove(0);
                        processed++;
                        if (broken) {
                            succeeded++;
                        } else {
                            failed++;
                        }
                        progress = 0.0F;
                        stage = -1;
                        if (!remaining.isEmpty()) mode = MiningTaskState.Mode.BATCH;
                    }
                }
            }
            /*
             * 只有真正完成首块蓄力后才能进入批处理。
             * 若首块已被另一项重叠任务挖掉，这里只跳过它；下一块仍要从本任务自己的进度 0 开始。
             */
        }

        while (waitHint == null && mode == MiningTaskState.Mode.BATCH
                && processed < unitLimit && System.nanoTime() < deadlineNanos && !remaining.isEmpty()) {
            if (RtsMiningValidator.isToolNearBreak(player, session)) {
                waitHint = MiningWaitHint.tool();
                break;
            }
            BlockPos target = remaining.get(0);
            if (!com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.isBlockLoaded(player.getServerForPlayer(), target)) {
                waitHint = MiningWaitHint.chunk(player.dimension, target);
                break;
            }
            if (!canDetachedMineTarget(player, target, state.face())) {
                remaining.remove(0);
                processed++;
                failed++;
                continue;
            }
            BlockState targetState = BlockState.fromWorld(player.getServerForPlayer(), target);
            float step = MiningSpeedCalculator.computeRemoteDestroyStep(
                    player, targetState, target, state.toolSlot(),
                    session.mining.miningToolLease.stack(), state.selectedToolRequested());
            if (step <= 0.0F) {
                waitHint = MiningWaitHint.tool();
                break;
            }
            boolean broken = destroyDetachedTarget(player, session, target, history);
            remaining.remove(0);
            processed++;
            if (broken) {
                succeeded++;
            } else {
                failed++;
            }
        }

        int nextCursor = state.cursorUnits() + processed;
        int nextSucceeded = state.succeededUnits() + succeeded;
        int nextFailed = state.failedUnits() + failed;
        MiningTaskState next = state.next(
                remaining.isEmpty() ? MiningTaskState.Mode.BATCH : mode,
                remaining, nextCursor, nextSucceeded, nextFailed, progress, stage, history);

        MiningSliceResult.Outcome outcome;
        if (waitHint != null) outcome = MiningSliceResult.Outcome.WAITING;
        else if (next.complete()) outcome = MiningSliceResult.Outcome.COMPLETE;
        else if (deferUntilNextTick) outcome = MiningSliceResult.Outcome.NEXT_TICK;
        else outcome = MiningSliceResult.Outcome.CONTINUE;
        if (outcome == MiningSliceResult.Outcome.COMPLETE) {
            finalizeDetachedMining(player, session, decodeDetachedHistory(player, history), state.face());
        }
        return new MiningSliceResult(next, processed, processed, succeeded, failed, outcome, waitHint);
    }

    private static boolean canDetachedMineTarget(EntityPlayerMP player, BlockPos target, EnumFacing face) {
        if (!RtsLinkedStorageResolver.canAccessWorldTarget(player, target)
                || !RtsClaimProtectionService.canBreakBlock(player, target, face)) return false;
        BlockState targetState = BlockState.fromWorld(player.getServerForPlayer(), target);
        return RtsMiningValidator.isBreakableBlock(targetState)
                && RtsMiningValidator.hasValidDestroySpeed(targetState, player.getServerForPlayer(), target);
    }

    private static boolean destroyDetachedTarget(
            EntityPlayerMP player, RtsStorageSession session, BlockPos target,
            List<NBTTagCompound> history) {
        HistoryBlockRecord before = ServerHistoryManager.captureBlock(player.getServerForPlayer(), target);
        List<HistoryBlockRecord> neighbors = MultiBlockTracker.captureNeighborRecords(player.getServerForPlayer(), target);
        MiningBreakResult result = destroyMinedBlock(player, session, target, session.mining.miningToolSlot);
        if (!result.broken()) return false;
        if (before != null) history.add(MiningTaskCodec.encodeHistory(before));
        for (HistoryBlockRecord neighbor : neighbors) {
            if (!neighbor.pos().equals(target)
                    && BlockState.fromWorld(player.getServerForPlayer(), neighbor.pos()).getBlock() == Blocks.air
                    && neighbor.state().getBlock() != Blocks.air) {
                history.add(MiningTaskCodec.encodeHistory(neighbor));
            }
        }
        return true;
    }

    private static void clearDetachedProgress(EntityPlayerMP player, BlockPos target) {
        com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.sendBlockBreakProgress(player.getServerForPlayer(), player.getEntityId(), target, -1);
        RtsMiningNetworkHelper.clearMineProgress(player, target);
    }

    private static void finalizeDetachedMining(
            EntityPlayerMP player, RtsStorageSession session,
            List<HistoryBlockRecord> history, EnumFacing face) {
        if (!history.isEmpty()) ServerHistoryManager.recordBreakWithRecords(player, history, face);
        if (session.mining.miningToolLease != null && !session.mining.miningToolLease.isEmpty()) {
            RtsToolLeaseManager.returnMiningTool(player, session, session.mining.miningToolLease);
            session.mining.miningToolLease = RtsToolLease.empty();
        }
        RtsEffectAccumulator.INSTANCE.markStorageViewDirty(player.getUniqueID(), player.dimension);
        RtsEffectAccumulator.INSTANCE.markPersistence(player.getUniqueID(), player.dimension);
    }

    private static List<HistoryBlockRecord> decodeDetachedHistory(
            EntityPlayerMP player, List<NBTTagCompound> history) {
        List<HistoryBlockRecord> decoded = new ArrayList<HistoryBlockRecord>();
        for (NBTTagCompound tag : history) decoded.add(MiningTaskCodec.decodeHistory(tag));
        return decoded;
    }

    /** 取消 detached mining 时仅收尾已经发生的历史与工具租约，不再读取 Session cursor。 */
    public static void finalizeDetachedCancellation(
            EntityPlayerMP player, RtsStorageSession session, MiningTaskState state) {
        if (player == null || session == null || state == null) return;
        if (state.mode() == MiningTaskState.Mode.PROGRESSIVE_SINGLE
                && !state.remainingTargets().isEmpty()) {
            clearDetachedProgress(player, state.remainingTargets().get(0));
        }
        List<HistoryBlockRecord> history = decodeDetachedHistory(player, state.historyRecords());
        finalizeDetachedMining(player, session, history, state.face());
    }

    /** 将真实成功/失败投影到工作流，网络发送由 Tick 末合并。 */
    private static void reportWorkflowResult(EntityPlayerMP player, RtsStorageSession session,
            int succeeded, int failed) {
        int entryId = session.mining.workflowEntryId;
        if (entryId < 0) return;
        RtsWorkflowEngine.getInstance().from(player, entryId).ifPresent(token -> {
            if (succeeded > 0) token.updateProgress(succeeded, null);
            if (failed > 0) token.recordFailures(failed);
        });
    }

    // =========================================================================
    //  停止挖掘
    // =========================================================================

    /**
     * 停止指定会话中所有正在进行的挖掘/连锁挖掘活动，清除客户端破坏裂纹粒子，
     * 归还借用的工具，并重置会话的挖掘状态。
     *
     * @param preserveEntry 若为 {@code true}，则<b>不</b>取消关联的工作流条目——仅清除运行时挖掘状态。
     *                      适用于工作流条目已被提前暂停（例如退出 RTS 模式时）且仍需保留在 UI 列表中的场景。
     */
    public static void stopActiveMining(EntityPlayerMP player, RtsStorageSession session, boolean preserveEntry) {
        BuildingModule.LOGGER.info("[RtsMiningStateMachine] stopActiveMining: player={}, miningPos={}, ultimineTargets={}, preserveEntry={}",
                player.getGameProfile().getName(),
                session.mining.miningPos,
                session.mining.ultimineTargets.size(),
                preserveEntry);
        boolean hadMiningState = session.mining.miningPos != null
                || session.mining.ultimineProgressPos != null
                || !session.mining.ultimineTargets.isEmpty()
                || !session.mining.miningToolLease.isEmpty();
        boolean hadUltimine = session.mining.ultimineProgressPos != null || !session.mining.ultimineTargets.isEmpty();

        // 若当前处于单方块挖掘模式，通过条目 ID 将工作流标记为完成
        BlockPos progressPos = session.mining.miningPos != null ? session.mining.miningPos : session.mining.ultimineProgressPos;
        if (progressPos != null) {
            com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.sendBlockBreakProgress(player.getServerForPlayer(), player.getEntityId(), progressPos, -1);
            RtsMiningNetworkHelper.sendMineProgress(player, progressPos, -1);
        }
        if (hadUltimine) {
            RtsMiningNetworkHelper.sendUltimineProgress(player, -1, 0);
        }

        if (!preserveEntry) {
            // 在归还工具前先取消关联的工作流条目（若存在）
            int entryId = session.mining.workflowEntryId;
            session.mining.workflowEntryId = -1;
            if (entryId >= 0) {
                RtsWorkflowEngine.getInstance().from(player, entryId)
                        .ifPresent(token -> token.cancel());
            }

        }

        RtsToolLeaseManager.returnMiningTool(player, session, session.mining.miningToolLease);
        if (hadMiningState) {
            ServiceRegistry.getInstance().page().markStorageViewDirty(player, session);
        }
        resetMiningState(session);
    }

    /**
     * 停止所有正在进行的挖掘/连锁挖掘活动并取消关联的工作流条目。
     * 等价于调用 {@code stopActiveMining(player, session, false)}。
     *
     * @see #stopActiveMining(ServerPlayer, RtsStorageSession, boolean)
     */
    public static void stopActiveMining(EntityPlayerMP player, RtsStorageSession session) {
        stopActiveMining(player, session, false);
    }

    private static void stopCurrentMiningTask(EntityPlayerMP player, RtsStorageSession session) {
        int entryId = session.mining.workflowEntryId;
        if (entryId >= 0) {
            RtsWorkflowEngine.getInstance().from(player, entryId).ifPresent(token -> token.cancel());
            cancelMiningTask(player, session, entryId);
        } else {
            stopActiveMining(player, session);
        }
    }

    /**
     * 只取消指定工作流对应的挖掘任务。与旧 stopActiveMining 不同，本方法不会误清空其它排队任务。
     */
    public static boolean cancelMiningTask(EntityPlayerMP player, RtsStorageSession session, int workflowEntryId) {
        if (player == null || session == null || workflowEntryId < 0) return false;
        if (session.mining.workflowEntryId == workflowEntryId) {
            BlockPos progressPos = session.mining.miningPos != null
                    ? session.mining.miningPos : session.mining.ultimineProgressPos;
            if (progressPos != null) {
                RtsMiningNetworkHelper.clearMineProgress(player, progressPos);
            }
            List<HistoryBlockRecord> records = new ArrayList<HistoryBlockRecord>(session.mining.ultimineProcessedPositions);
            if (!records.isEmpty()) {
                ServerHistoryManager.recordBreakWithRecords(player, records, session.mining.miningFace);
            }
            session.mining.workflowEntryId = -1;
            if (session.mining.miningToolLease != null
                    && !session.mining.miningToolLease.isEmpty()) {
                RtsToolLeaseManager.returnMiningTool(player, session, session.mining.miningToolLease);
            }
            resetMiningState(session);
            markMiningCleanupDirty(player);
            return true;
        }

        return false;
    }

    private static void markMiningCleanupDirty(EntityPlayerMP player) {
        RtsEffectAccumulator.INSTANCE.markStorageViewDirty(player.getUniqueID(), player.dimension);
        RtsEffectAccumulator.INSTANCE.markWorkflow(player.getUniqueID(), player.dimension);
        RtsEffectAccumulator.INSTANCE.markPersistence(player.getUniqueID(), player.dimension);
    }

    /**
     * 仅释放挖掘占用的临时资源（借用的工具、破坏裂纹粒子），而不取消工作流条目，
     * 也不清除运行时挖掘状态。
     *
     * <p>当关闭 RTS 模式时调用此方法——工作流条目会由外部通过 {@code pauseAllActive()}
     * 单独暂停；当玩家重新开启 RTS 模式并取消暂停时，由于挖掘状态（{@code miningPos}、
     * {@code ultimineTargets} 等）完整保留，挖掘操作能够从中断处无缝继续。</p>
     *
     * <p>注意此方法刻意<b>不等价于</b> {@code stopActiveMining(player, session, true)}——
     * 后者仍会调用 {@code resetMiningState()} 清空运行时状态，导致无法断点续挖。</p>
     */
    public static void releaseMiningResources(EntityPlayerMP player, RtsStorageSession session) {
        // 清除客户端的方块破坏阶段裂纹粒子
        BlockPos progressPos = session.mining.miningPos != null
                ? session.mining.miningPos
                : session.mining.ultimineProgressPos;
        if (progressPos != null) {
            com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.sendBlockBreakProgress(player.getServerForPlayer(), player.getEntityId(), progressPos, -1);
            RtsMiningNetworkHelper.sendMineProgress(player, progressPos, -1);
        }
        boolean hadUltimine = session.mining.ultimineProgressPos != null
                || !session.mining.ultimineTargets.isEmpty();
        if (hadUltimine) {
            RtsMiningNetworkHelper.sendUltimineProgress(player, -1, 0);
        }

        // 归还借用的工具（若有）—— 确保物品回到玩家手中/存储中
        RtsToolLeaseManager.returnMiningTool(player, session, session.mining.miningToolLease);

        // 完整保留挖掘进度状态 —— 不要重置 miningPos、ultimineTargets
        // 或工作流条目 ID。工作流条目已由调用方（pauseAllActive）暂停，
        // tickActiveMining() 会自动跳过已暂停的条目；恢复后即可从原处继续挖掘。
        // （因此此处保留全部目标队列与进度字段。）
        // 仅重置工具借用租约，因为工具已在上方归还。
        session.mining.miningToolLease = RtsToolLease.empty();
        session.mining.miningSelectedToolRequested = false;
    }

    // =========================================================================
    //  挖掘状态初始化
    // =========================================================================

    /**
     * 为指定方块坐标初始化远程挖掘状态，并清除之前不同目标残留的破坏阶段裂纹效果。
     */
    public static void beginRemoteMining(EntityPlayerMP player, RtsStorageSession session, BlockPos pos, EnumFacing face,
            int toolSlot) {
        if (session.mining.miningPos != null && !session.mining.miningPos.equals(pos)) {
            RtsMiningNetworkHelper.clearMineProgress(player, session.mining.miningPos);
        }
        session.mining.miningPos = pos.toImmutable();
        session.mining.miningFace = face == null ? EnumFacing.DOWN : face;
        session.mining.miningToolSlot = RtsMiningValidator.clampHotbarSlot(toolSlot);
        session.mining.miningProgress = 0.0F;
        session.mining.miningStage = -1;
    }

    // =========================================================================
    //  方块破坏执行
    // =========================================================================

    /**
     * {@link #destroyMinedBlock} 调用的执行结果。
     *
     * @param broken    目标方块是否成功破坏
     * @param remainder 破坏方块后剩余的工具物品栈（可能损耗耐久或损坏为空）
     */
    public static final class MiningBreakResult {
        private final boolean broken; private final ItemStack remainder;
        public MiningBreakResult(boolean broken,ItemStack remainder){this.broken=broken;this.remainder=remainder;}
        public boolean broken(){return broken;} public ItemStack remainder(){return remainder;}
    }

    /**
     * 破坏 {@code pos} 处的方块：优先使用借用的工具租约（跟踪损耗后的剩余工具栈），
     * 否则临时切换玩家选中的快捷栏槽位执行破坏。
     */
    public static MiningBreakResult destroyMinedBlock(EntityPlayerMP player, RtsStorageSession session, BlockPos pos, int toolSlot) {
        EnumFacing face = session != null && session.mining.miningFace != null ? session.mining.miningFace : EnumFacing.DOWN;
        if (!RtsClaimProtectionService.canBreakBlock(player, pos, face)) {
            return new MiningBreakResult(false, null);
        }
        BlockState beforeState = BlockState.fromWorld(player.getServerForPlayer(), pos);
        if (RtsMiningRules.requiredLevel(beforeState) > 0
                && !RtsMiningValidator.canHarvestWithTool(
                beforeState, RtsMiningValidator.activeMiningTool(player, session, toolSlot), player.capabilities.isCreativeMode)) {
            return new MiningBreakResult(false, null);
        }
        return RtsMiningDropCapture.capture(player, session, pos, () -> {
            boolean broken;
            ItemStack remainder;
            if (session.mining.miningToolLease != null && !session.mining.miningToolLease.isEmpty()) {
                RtsToolLease lease = session.mining.miningToolLease;
                MiningBreakResult outcome = destroyBlockWithTemporaryMainHand(player, pos, lease.stack());
                remainder = RtsToolLeaseManager.protectBorrowedToolRemainder(player, lease, outcome.remainder());
                session.mining.miningToolLease = lease.withStack(remainder);
                broken = outcome.broken();
            } else if (session.mining.miningSelectedToolRequested) {
                broken = false;
                remainder = null;
            } else {
                int previousSlot = player.inventory.currentItem;
                player.inventory.currentItem = RtsMiningValidator.clampHotbarSlot(toolSlot);
                try { broken = player.theItemInWorldManager.tryHarvestBlock(
                        pos.getX(), pos.getY(), pos.getZ()); }
                finally { player.inventory.currentItem = previousSlot; }
                remainder = null;
            }
            if (broken) {
                BlockState resultState = BlockState.fromWorld(player.getServerForPlayer(), pos);
                RtsMiningNetworkHelper.sendBreakAnimation(player, pos, beforeState, resultState);
                RtsPlacementSound.playRemoteBlockBreakSound(player, player.getServerForPlayer(), pos, beforeState);
            }
            return new MiningBreakResult(broken, remainder);
        });
    }

    // =========================================================================
    //  Progress Calculation — 已迁移至 MiningSpeedCalculator
    // =========================================================================

    /** @deprecated 使用 {@link MiningSpeedCalculator#computeRemoteDestroyStep} */
    @Deprecated
    public static float computeRemoteDestroyStep(EntityPlayerMP player, BlockState state, BlockPos pos, int toolSlot,
            ItemStack linkedTool, boolean selectedToolRequested) {
        return MiningSpeedCalculator.computeRemoteDestroyStep(player, state, pos, toolSlot, linkedTool, selectedToolRequested);
    }

    // =========================================================================
    //  MiningDestroyOutcome（主手工具临时交换器）
    // =========================================================================

    /**
     * 将玩家主手物品临时替换为指定工具栈，执行方块破坏，读回（可能消耗了耐久的）
     * 剩余工具栈，并恢复玩家原本的主手物品。
     */
    static MiningBreakResult destroyBlockWithTemporaryMainHand(EntityPlayerMP player, BlockPos pos, ItemStack tool) {
        ItemStack previousMainHand = player.getHeldItem();
        com.rtsforeman.legacy.building.topdown.platform.player.PlayerCompat.setHeldItem(player, EnumHand.MAIN_HAND, tool);
        boolean broken;
        ItemStack remainder;
        try {
            broken = player.theItemInWorldManager.tryHarvestBlock(
                    pos.getX(), pos.getY(), pos.getZ());
        } finally {
            remainder = com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.copyOrNull(
                    player.getHeldItem());
            com.rtsforeman.legacy.building.topdown.platform.player.PlayerCompat.setHeldItem(player, EnumHand.MAIN_HAND, previousMainHand);
        }
        return new MiningBreakResult(broken, remainder);
    }

    // =========================================================================
    //  挖掘完成收尾（共享清理流程）
    // =========================================================================

    /**
     * 完成一次挖掘操作的收尾处理：依次委托给清理管道（{@link ToolReturnPipe}、
     * {@link HistoryRecordPipe}），随后刷新存储页并重置挖掘状态。
     *
     * <p>此方法根据当前会话状态构造 {@link PipelineContext}，使清理管道能够按照与
     * 同步阶段管道一致的数据契约运行。清理过程采用尽力而为策略：异常会通过
     * {@link WorkflowPipeline#runCleanupSequence} 记录日志，但不会阻断后续清理步骤。</p>
     *
     * @param player  服务端玩家实体
     * @param session 玩家的存储会话
     * @param records 方块破坏前捕获的历史记录列表（可为空）
     * @param face    挖掘使用的方块朝向面（可为 null）
     */
    static void finalizeMiningOperation(EntityPlayerMP player, RtsStorageSession session,
            List<HistoryBlockRecord> records, @Nullable EnumFacing face) {

        // ── 根据会话状态构造管道上下文 ────────────────
        PipelineContext ctx = new PipelineContext(player, Collections.<String, Object>emptyMap());

        // 会话引用（ToolReturnPipe 与 HistoryRecordPipe 必需）
        ctx.setData(SessionValidatePipe.KEY_SESSION, session);

        // 工作流条目 ID（取自 session.mining）
        int wfEntryId = session.mining.workflowEntryId;
        session.mining.workflowEntryId = -1;
        if (wfEntryId >= 0) {
            ctx.setData(PipelineContext.KEY_WORKFLOW_ENTRY_ID, wfEntryId);
        }

        BuildingModule.LOGGER.info("[RtsMiningStateMachine] finalizeMiningOperation: entryId={}, records={} for {}", wfEntryId, records.size(), player.getGameProfile().getName());

        // 借用的工具租约 —— 仅在当前是队列中最后一个作业时才归还
        if (session.mining.miningToolLease != null
                && !session.mining.miningToolLease.isEmpty()) {
            ctx.setData(ToolReturnPipe.KEY_TOOL_LEASE, session.mining.miningToolLease);
        }

        // 历史记录列表（破坏前预先捕获的方块快照）
        if (!records.isEmpty()) {
            ctx.setData(HistoryRecordPipe.ARG_HISTORY_RECORDS, records);
            ctx.setData(HistoryRecordPipe.ARG_HISTORY_FACE, face != null ? face : EnumFacing.DOWN);
        }

        // ── 通过 WorkflowPipeline 执行清理序列 ───────────
        // 当队列中还有排队作业时，跳过 ToolReturnPipe（工具由下一个作业继续使用）
        List<PipelinePipe<? super PipelineContext>> cleanupPipes = new ArrayList<PipelinePipe<? super PipelineContext>>();
        cleanupPipes.add(new ToolReturnPipe());
        cleanupPipes.add(new HistoryRecordPipe());
        WorkflowPipeline.runCleanupSequence(ctx, cleanupPipes);

        // 触发储存页面刷新以保证GUI实时更新
        ServiceRegistry.getInstance().serviceOp().afterModification(player, session);
        resetMiningState(session);
    }

    // =========================================================================
    //  状态重置
    // =========================================================================

    public static void resetMiningState(RtsStorageSession session) {
        session.mining.miningPos = null;
        session.mining.ultimineTargets.clear();
        session.mining.ultimineProgressPos = null;
        session.mining.ultimineTotalTargets = 0;
        session.mining.ultimineProcessedTargets = 0;
        session.mining.ultimineBrokenTargets = 0;
        session.mining.ultimineProcessedPositions.clear();
        session.mining.ultimineNotifyAccumulator = 0;
        session.mining.ultimineAbsorbedDrops = false;
        session.mining.miningFace = EnumFacing.DOWN;
        session.mining.miningProgress = 0.0F;
        session.mining.miningStage = -1;
        session.mining.miningToolLease = RtsToolLease.empty();
        session.mining.miningSelectedToolRequested = false;
        session.mining.miningToolProtectionEnabled = true;
        session.mining.workflowEntryId = -1;
    }


    /**
     * 从连锁挖掘目标队列中移除指定坐标。
     */
    private static void removeUltimineTarget(RtsStorageSession session, BlockPos pos) {
        session.mining.ultimineTargets.removeIf(target -> target.equals(pos));
    }
}
