package com.gtnhrts.interaction.session;

import com.gtnhrts.interaction.InteractionFailure;
import com.gtnhrts.interaction.InteractionResult;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;

/**
 * 在容器窗口已打开并同步完成后执行的纯交互脚本（例如存料、取料、装机、工作台摆格）。
 *
 * <p>走位、开窗、等待 S30 同步、点击回执屏障、光标安全检查与最终关窗全部由
 * {@link ContainerInteractionSession} 统一兜底，脚本只关注“当前窗口该点哪几格、实移了多少”。
 */
public interface ContainerInteractionScript {
    enum StepState {
        /** 仍需继续排队点击或等待下一次窗口观察。 */
        CONTINUE,
        /** 本次交互操作全部排完，进入回执结算与关窗阶段。 */
        COMPLETE,
        /** 脚本主动判定失败（例如实存不足、背包已满）。 */
        FAILED
    }

    enum ClickDispatch {
        /** 脚本不介入，交由会话默认驱动 {@code clicks.tick(mc)} 与 {@link #tickOpen}。 */
        UNHANDLED,
        /** 脚本已接管本 tick 的点击派发或自定义回执等待，本 tick 结束。 */
        CONSUMED,
        /** 脚本在点击派发或回执等待中判定失败，立即终止会话。 */
        FAILED
    }

    /** 窗口首次就绪（已完成初始同步）时回调一次。 */
    default void onWindowReady(Minecraft mc, Container window, GuiClickDriver clicks) {}

    /** 除标准 windowId 与玩家归属校验外，脚本可附加校验宿主机 TileEntity 或终端一致性。 */
    default boolean isTargetStillValid(Minecraft mc, Container window) { return true; }

    /** 当窗口或目标意外变化时，是否存在尚未核对完成的在途转移（若有则升级为 {@link InteractionFailure#RECEIPT_UNCERTAIN}）。 */
    default boolean hasPendingTransfer() { return false; }

    /**
     * 可选的点击派发钩子（如仓储对账 {@code StorageTransferBalance.dispatch} 或端口回执捕获）。
     * 仅在窗口仍有效且全局点击回执屏障空闲时，每 tick 先于默认派发调用。
     */
    default ClickDispatch handlePendingClicks(Minecraft mc, Container window, GuiClickDriver clicks) {
        return ClickDispatch.UNHANDLED;
    }

    /**
     * 当点击队列空闲且所有在途点击回执均已确认时，每 tick 调用一次。
     * 脚本可以继续往 {@code clicks} 入队，或返回 {@link StepState#COMPLETE} / {@link StepState#FAILED}。
     */
    StepState tickOpen(Minecraft mc, Container window, GuiClickDriver clicks);

    /**
     * 进入关窗阶段后、真正关闭服务端容器之前的收尾钩子（例如等待 AE2 终端观测完成、写回箱子缓存）。
     * 返回 {@link StepState#CONTINUE} 继续等待下一 tick；{@link StepState#COMPLETE} 执行关窗并完成；
     * {@link StepState#FAILED} 终止并上报失败。
     */
    default StepState prepareClose(Minecraft mc, Container window, GuiClickDriver clicks) {
        return StepState.COMPLETE;
    }

    /** 会话被外部取消时的脚本清理回调。 */
    default void onCancel(Minecraft mc) {}

    /** 操作成功后是否应保持窗口打开（例如工作台连续复用）；默认关闭服务端容器。 */
    default boolean keepWindowOpenOnSuccess() { return false; }

    /** 被取消时是否应保留窗口（例如合成格仍有未收回物品，需移交玩家手动处理）；默认允许安全关窗。 */
    default boolean keepWindowOpenOnCancel(Minecraft mc) { return false; }

    /** 正常完成并全部回执结算后，构造最终实移账单。 */
    InteractionResult buildSuccessResult(BlockPos3 targetPos);

    /**
     * 发生失败时构造回执账单（可把已经确认发生的部分实移量写入结果）。
     * 若脚本自身返回 {@link StepState#FAILED}，{@code failure} 与 {@code detail} 由脚本提供。
     */
    default InteractionResult buildFailureResult(BlockPos3 targetPos, InteractionFailure failure, String detail) {
        return InteractionResult.fail(failure, targetPos, detail).build();
    }

    /** 脚本返回 {@link StepState#FAILED} 或 {@link ClickDispatch#FAILED} 时对应的失败码。 */
    default InteractionFailure scriptFailure() { return InteractionFailure.INTERNAL_ERROR; }

    /** 脚本返回失败时的简短说明。 */
    default String scriptFailureDetail() { return ""; }

    default String statusText() { return ""; }
}
