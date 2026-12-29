package com.gtnhrts.interaction.session;

import com.gtnhrts.interaction.IInteractionSession;
import com.gtnhrts.interaction.InteractionFailure;
import com.gtnhrts.interaction.InteractionResult;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.interaction.open.IBlockOpener;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;

import java.util.Objects;

/**
 * 统一的容器交互会话引擎。
 *
 * <p>把所有容器类操作（箱子存料、箱子取料、单方块机器装收、工作台合成）共用的 6 段生命周期收口在一处：
 * <ol>
 *   <li>{@link Phase#OPENING}：委托 {@link IBlockOpener} 走近并打开目标容器；</li>
 *   <li>{@link Phase#WAITING_SYNC}：等待箱子/容器初始同步包（{@link ChestWindowSync}），超时报 {@link InteractionFailure#OPEN_TIMEOUT}；</li>
 *   <li>{@link Phase#OPERATING}：在窗口有效且点击回执屏障空闲时，推进 {@link ContainerInteractionScript} 与 {@link GuiClickDriver}；</li>
 *   <li>{@link Phase#SETTLING_RECEIPTS}：等待最后一笔点击回执确认并尽量清空光标；</li>
 *   <li>{@link Phase#CLOSING}：执行脚本收尾（如写回缓存 / 等待终端刷新）并安全关闭服务端容器；</li>
 *   <li>{@link Phase#FINISHED}：输出不可变 {@link InteractionResult}。</li>
 * </ol>
 */
public final class ContainerInteractionSession implements IInteractionSession {
    public enum Phase {
        OPENING,
        WAITING_SYNC,
        OPERATING,
        SETTLING_RECEIPTS,
        CLOSING,
        FINISHED
    }

    /** 将客户端静态环境抽象成可替换端口，方便无头 JUnit 完整测试每一段状态转换与故障分支。 */
    public interface RuntimeBridge {
        RuntimeBridge LIVE = new RuntimeBridge() {
            @Override
            public boolean isWindowStillValid(Minecraft mc, Container expected) {
                if (mc == null || mc.thePlayer == null || expected == null) return false;
                if (HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return false;
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                return open == expected && expected.windowId > 0;
            }

            @Override
            public boolean isWaitingWindowSync(Container window) {
                return ChestWindowSync.waiting(window);
            }

            @Override
            public boolean hasUnsettledReceipts() {
                return ClickReceipts.live().unsettled();
            }

            @Override
            public boolean hasCursorItem(Minecraft mc) {
                return mc != null && mc.thePlayer != null
                        && mc.thePlayer.inventory != null
                        && mc.thePlayer.inventory.getItemStack() != null;
            }

            @Override
            public boolean tickClicks(Minecraft mc, GuiClickDriver clicks) {
                return clicks.tick(mc);
            }

            @Override
            public boolean tryReturnCursorItem(Minecraft mc, Container window, GuiClickDriver clicks) {
                if (mc == null || window == null) return false;
                if (!clicks.ensureCursorEmpty(mc, window)) {
                    clicks.tick(mc);
                    return true;
                }
                return false;
            }

            @Override
            public void closeWindowSafely(Minecraft mc) {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
            }
        };

        boolean isWindowStillValid(Minecraft mc, Container expected);
        boolean isWaitingWindowSync(Container window);
        boolean hasUnsettledReceipts();
        boolean hasCursorItem(Minecraft mc);
        boolean tickClicks(Minecraft mc, GuiClickDriver clicks);
        default boolean tryReturnCursorItem(Minecraft mc, Container window, GuiClickDriver clicks) { return false; }
        void closeWindowSafely(Minecraft mc);
    }

    private static final int DEFAULT_SYNC_TIMEOUT_TICKS = 60;
    private static final int DEFAULT_SETTLE_TIMEOUT_TICKS = 140;

    private final BlockPos3 targetPos;
    private final IBlockOpener opener;
    private final ContainerInteractionScript script;
    private final RuntimeBridge runtime;
    private final GuiClickDriver clicks;
    private final int syncTimeoutTicks;
    private final int settleTimeoutTicks;
    private boolean coalescedLocalPhases;

    private Phase phase = Phase.OPENING;
    private Container window;
    private int windowId;
    private int phaseTicks;
    private InteractionResult finalResult;

    public ContainerInteractionSession(BlockPos3 targetPos, IBlockOpener opener, ContainerInteractionScript script) {
        this(targetPos, opener, script, RuntimeBridge.LIVE, DEFAULT_SYNC_TIMEOUT_TICKS, DEFAULT_SETTLE_TIMEOUT_TICKS);
    }

    public ContainerInteractionSession(BlockPos3 targetPos, IBlockOpener opener, ContainerInteractionScript script,
                                       RuntimeBridge runtime, int syncTimeoutTicks, int settleTimeoutTicks) {
        this(targetPos, opener, script, runtime, new GuiClickDriver(), syncTimeoutTicks, settleTimeoutTicks);
    }

    public ContainerInteractionSession(BlockPos3 targetPos, IBlockOpener opener, ContainerInteractionScript script,
                                       RuntimeBridge runtime, GuiClickDriver clicks,
                                       int syncTimeoutTicks, int settleTimeoutTicks) {
        this.targetPos = targetPos;
        this.opener = Objects.requireNonNull(opener, "opener");
        this.script = Objects.requireNonNull(script, "script");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.clicks = Objects.requireNonNull(clicks, "clicks");
        this.syncTimeoutTicks = Math.max(1, syncTimeoutTicks);
        this.settleTimeoutTicks = Math.max(1, settleTimeoutTicks);
    }

    /** 启用后允许在同一 tick 内连续跨过纯本地、无发包的阶段切换（例如复用已开工作台窗口、空网格快速收尾）。 */
    public ContainerInteractionSession withCoalescedLocalPhases(boolean enabled) {
        this.coalescedLocalPhases = enabled;
        return this;
    }

    public Phase phase() {
        return phase;
    }

    public Container window() {
        return window;
    }

    public GuiClickDriver clicks() {
        return clicks;
    }

    public boolean hasActiveClicks() {
        return clicks.hasQueuedOps();
    }

    @Override
    public State tick(Minecraft mc) {
        if (phase == Phase.FINISHED) return State.FINISHED;
        int maxSteps = coalescedLocalPhases ? 5 : 1;
        for (int step = 0; step < maxSteps && phase != Phase.FINISHED; step++) {
            Phase before = phase;
            phaseTicks++;

            switch (phase) {
                case OPENING -> tickOpening(mc);
                case WAITING_SYNC -> tickWaitingSync(mc);
                case OPERATING -> tickOperating(mc);
                case SETTLING_RECEIPTS -> tickSettling(mc);
                case CLOSING -> tickClosing(mc);
                case FINISHED -> {}
            }
            if (!coalescedLocalPhases || phase == before || phase == Phase.FINISHED
                    || !clicks.isIdle() || runtime.hasUnsettledReceipts()) {
                break;
            }
            if (before == Phase.OPENING && !opener.openedImmediately()) {
                break;
            }
        }
        return phase == Phase.FINISHED ? State.FINISHED : State.RUNNING;
    }

    private void tickOpening(Minecraft mc) {
        IBlockOpener.Status status = opener.tick(mc);
        if (status == IBlockOpener.Status.RUNNING) return;
        if (status == IBlockOpener.Status.FAILED) {
            InteractionFailure code = opener.failure() != null ? opener.failure() : InteractionFailure.OPEN_TIMEOUT;
            finishFail(code, opener.failureDetail());
            return;
        }
        window = opener.openedContainer(mc);
        windowId = window == null ? -1 : window.windowId;
        if (window == null || !runtime.isWindowStillValid(mc, window)) {
            finishFail(InteractionFailure.WINDOW_CHANGED, "Container closed immediately after opening");
            return;
        }
        enter(Phase.WAITING_SYNC);
    }

    private void tickWaitingSync(Minecraft mc) {
        if (!ownsWindow(mc)) {
            finishFail(InteractionFailure.WINDOW_CHANGED, "Container closed before initial sync");
            return;
        }
        if (runtime.isWaitingWindowSync(window)) {
            if (phaseTicks >= syncTimeoutTicks) {
                runtime.closeWindowSafely(mc);
                finishFail(InteractionFailure.OPEN_TIMEOUT, "Timed out waiting for container contents sync");
            }
            return;
        }
        try {
            script.onWindowReady(mc, window, clicks);
            enter(Phase.OPERATING);
        } catch (ClickReceipts.Hold hold) {
            finishFail(InteractionFailure.RECEIPT_UNCERTAIN, hold.getMessage());
        }
    }

    /** tick 在冷却时也返回 false。必须在递减之前区分等待和派发失败。 */
    private void dispatchDefault(Minecraft mc) {
        boolean cooling = clicks.isCoolingDown();
        if (!runtime.tickClicks(mc, clicks) && !cooling) {
            clicks.clear();
            finishFail(InteractionFailure.RECEIPT_UNCERTAIN, "Click dispatch aborted");
        }
    }

    private void tickOperating(Minecraft mc) {
        if (!isWindowAndTargetValid(mc)) {
            failWindowOrTargetChanged("Container or target changed during interaction");
            return;
        }
        if (runtime.hasUnsettledReceipts()) return;

        try {
            ContainerInteractionScript.ClickDispatch dispatch = script.handlePendingClicks(mc, window, clicks);
            if (dispatch == ContainerInteractionScript.ClickDispatch.CONSUMED) {
                return;
            }
            if (dispatch == ContainerInteractionScript.ClickDispatch.FAILED) {
                abortWithScriptFailure(mc);
                return;
            }

            if (!clicks.isIdle()) {
                dispatchDefault(mc);
                return;
            }
            ContainerInteractionScript.StepState step = script.tickOpen(mc, window, clicks);
            if (step == ContainerInteractionScript.StepState.CONTINUE) {
                if (ImmediateDispatch.ready(clicks.isIdle(), clicks.isCoolingDown(), runtime.hasUnsettledReceipts())) {
                    if (!isWindowAndTargetValid(mc)) {
                        failWindowOrTargetChanged("Container or target changed while scheduling clicks");
                        return;
                    }
                    // Script-owned batches must still validate their slot/cursor snapshots before sending.
                    ContainerInteractionScript.ClickDispatch immediate = script.handlePendingClicks(mc, window, clicks);
                    if (immediate == ContainerInteractionScript.ClickDispatch.FAILED) {
                        abortWithScriptFailure(mc);
                    } else if (immediate == ContainerInteractionScript.ClickDispatch.UNHANDLED
                            && ImmediateDispatch.ready(clicks.isIdle(), clicks.isCoolingDown(), runtime.hasUnsettledReceipts())) {
                        if (isWindowAndTargetValid(mc)) dispatchDefault(mc);
                        else failWindowOrTargetChanged("Container or target changed before click dispatch");
                    }
                }
            } else if (step == ContainerInteractionScript.StepState.COMPLETE) {
                enter(Phase.SETTLING_RECEIPTS);
            } else {
                abortWithScriptFailure(mc);
            }
        } catch (ClickReceipts.Hold hold) {
            clicks.clear();
            finishFail(InteractionFailure.RECEIPT_UNCERTAIN, hold.getMessage());
        }
    }

    private void tickSettling(Minecraft mc) {
        if (!isWindowAndTargetValid(mc)) {
            failWindowOrTargetChanged("Container or target changed while settling receipts");
            return;
        }
        if (runtime.hasUnsettledReceipts()) {
            if (phaseTicks >= settleTimeoutTicks) {
                finishFail(InteractionFailure.RECEIPT_UNCERTAIN, "Timed out waiting for final click receipt");
            }
            return;
        }
        if (!clicks.isIdle()) {
            try {
                ContainerInteractionScript.ClickDispatch dispatch = script.handlePendingClicks(mc, window, clicks);
                if (dispatch == ContainerInteractionScript.ClickDispatch.FAILED) {
                    abortWithScriptFailure(mc);
                    return;
                }
                if (dispatch == ContainerInteractionScript.ClickDispatch.UNHANDLED) {
                    dispatchDefault(mc);
                }
            } catch (ClickReceipts.Hold hold) {
                clicks.clear();
                finishFail(InteractionFailure.RECEIPT_UNCERTAIN, hold.getMessage());
            }
            return;
        }
        if (runtime.hasCursorItem(mc)) {
            if (phaseTicks < settleTimeoutTicks && runtime.tryReturnCursorItem(mc, window, clicks)) {
                return;
            }
            finishFail(InteractionFailure.CURSOR_STUCK, "Item remained on cursor after container interaction");
            return;
        }
        enter(Phase.CLOSING);
    }

    private void tickClosing(Minecraft mc) {
        if (!isWindowAndTargetValid(mc)) {
            failWindowOrTargetChanged("Container or target changed before closing");
            return;
        }
        try {
            ContainerInteractionScript.StepState prep = script.prepareClose(mc, window, clicks);
            if (prep == ContainerInteractionScript.StepState.CONTINUE) {
                if (!clicks.isIdle()) {
                    dispatchDefault(mc);
                }
                return;
            }
            if (prep == ContainerInteractionScript.StepState.FAILED) {
                abortWithScriptFailure(mc);
                return;
            }
        } catch (ClickReceipts.Hold hold) {
            clicks.clear();
            finishFail(InteractionFailure.RECEIPT_UNCERTAIN, hold.getMessage());
            return;
        }
        if (!script.keepWindowOpenOnSuccess()) {
            runtime.closeWindowSafely(mc);
        }
        finalResult = script.buildSuccessResult(targetPos);
        enter(Phase.FINISHED);
    }

    private boolean isWindowAndTargetValid(Minecraft mc) {
        return ownsWindow(mc) && script.isTargetStillValid(mc, window);
    }

    private boolean ownsWindow(Minecraft mc) {
        return window != null && window.windowId == windowId && runtime.isWindowStillValid(mc, window);
    }

    private void failWindowOrTargetChanged(String detail) {
        // 先判断在途状态，清空队列后会丢失尚未完成的操作证据。
        InteractionFailure code = script.hasPendingTransfer() || clicks.hasQueuedOps() || runtime.hasUnsettledReceipts()
                ? InteractionFailure.RECEIPT_UNCERTAIN
                : InteractionFailure.WINDOW_CHANGED;
        clicks.clear();
        finishFail(code, detail);
    }

    private void abortWithScriptFailure(Minecraft mc) {
        clicks.clear();
        InteractionFailure code = script.scriptFailure() != null
                ? script.scriptFailure() : InteractionFailure.INTERNAL_ERROR;
        if (!code.requiresManualCheck() && !runtime.hasCursorItem(mc)) {
            runtime.closeWindowSafely(mc);
        }
        finishFail(code, script.scriptFailureDetail());
    }

    private void enter(Phase next) {
        phase = next;
        phaseTicks = 0;
    }

    private void finishFail(InteractionFailure failure, String detail) {
        finalResult = script.buildFailureResult(targetPos, failure, detail);
        enter(Phase.FINISHED);
    }

    @Override
    public InteractionResult result() {
        return finalResult;
    }

    @Override
    public String statusText() {
        return switch (phase) {
            case OPENING -> opener.statusText();
            case WAITING_SYNC -> "等待容器同步";
            case OPERATING -> {
                String text = script.statusText();
                yield text == null || text.isEmpty() ? "容器交互中" : text;
            }
            case SETTLING_RECEIPTS -> "核对点击回执";
            case CLOSING -> "关闭容器";
            case FINISHED -> finalResult != null && finalResult.isOk() ? "完成" : "失败";
        };
    }

    @Override
    public void cancel(Minecraft mc) {
        if (phase == Phase.FINISHED) return;
        if (phase == Phase.OPENING) opener.cancel(mc);
        script.onCancel(mc);
        clicks.clear();
        if (ownsWindow(mc) && !script.keepWindowOpenOnCancel(mc)
                && !runtime.hasCursorItem(mc) && !runtime.hasUnsettledReceipts()) {
            runtime.closeWindowSafely(mc);
        }
        finishFail(InteractionFailure.CANCELED, "Session canceled");
    }
}
