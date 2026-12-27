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

    /** 窗口首次就绪（已完成初始同步）时回调一次。 */
    default void onWindowReady(Minecraft mc, Container window, GuiClickDriver clicks) {}

    /**
     * 当点击队列空闲且所有在途点击回执均已确认时，每 tick 调用一次。
     * 脚本可以继续往 {@code clicks} 入队，或返回 {@link StepState#COMPLETE} / {@link StepState#FAILED}。
     */
    StepState tickOpen(Minecraft mc, Container window, GuiClickDriver clicks);

    /** 操作成功后是否应保持窗口打开（例如工作台连续复用）；默认关闭服务端容器。 */
    default boolean keepWindowOpenOnSuccess() { return false; }

    /** 正常完成并全部回执结算后，构造最终实移账单。 */
    InteractionResult buildSuccessResult(BlockPos3 targetPos);

    /**
     * 发生失败时构造回执账单（可把已经确认发生的部分实移量写入结果）。
     * 若脚本自身返回 {@link StepState#FAILED}，{@code failure} 与 {@code detail} 由脚本提供。
     */
    default InteractionResult buildFailureResult(BlockPos3 targetPos, InteractionFailure failure, String detail) {
        return InteractionResult.fail(failure, targetPos, detail).build();
    }

    /** 脚本返回 {@link StepState#FAILED} 时对应的失败码。 */
    default InteractionFailure scriptFailure() { return InteractionFailure.INTERNAL_ERROR; }

    /** 脚本返回 {@link StepState#FAILED} 时的失败说明。 */
    default String scriptFailureDetail() { return ""; }

    default String statusText() { return ""; }
}
