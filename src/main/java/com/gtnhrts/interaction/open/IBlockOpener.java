package com.gtnhrts.interaction.open;

import com.gtnhrts.interaction.InteractionFailure;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;

/**
 * 走近目标方块并打开其服务端容器窗口的统一前导器接口。
 *
 * <p>使 {@link com.gtnhrts.interaction.session.ContainerInteractionSession} 无需耦合具体开窗实现，
 * 既可接实机寻路开窗，也可在无头单元测试中直接注入模拟窗口。
 */
public interface IBlockOpener {
    enum Status {
        RUNNING,
        OPENED,
        FAILED
    }

    Status tick(Minecraft mc);

    /** 在 {@link Status#OPENED} 后返回已打开的目标服务端容器。 */
    Container openedContainer(Minecraft mc);

    /** 在 {@link Status#FAILED} 后返回标准失败码（如 {@link InteractionFailure#APPROACH_UNREACHABLE} 或 {@link InteractionFailure#OPEN_TIMEOUT}）。 */
    InteractionFailure failure();

    /** 面向日志的简短失败说明。 */
    String failureDetail();

    String statusText();

    /** 若窗口在调用前已经打开并直接复用（未经过本 tick 的右键发包），返回 {@code true} 以便合并本地阶段。 */
    default boolean openedImmediately() { return false; }

    default void cancel(Minecraft mc) {}
}
