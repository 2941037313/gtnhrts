package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.InteractionFailure;
import com.gtnhrts.interaction.open.IBlockOpener;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;

import java.util.Objects;

/**
 * 将现有 {@link WalkAndOpenAction} 适配为独立交互底座的 {@link IBlockOpener}，
 * 供 {@link com.gtnhrts.interaction.session.ContainerInteractionSession} 直接复用完整的
 * 寻路、多站位尝试、避开高风险手持物、选面右键与开窗重试逻辑。
 */
public final class WalkAndOpenOpener implements IBlockOpener {
    private final WalkAndOpenAction walkAction;
    private InteractionFailure failure;
    private String failureDetail = "";

    public WalkAndOpenOpener(WalkAndOpenAction walkAction) {
        this.walkAction = Objects.requireNonNull(walkAction, "walkAction");
        this.walkAction.delegateWindowClosingToSession();
    }

    public static WalkAndOpenOpener of(WalkAndOpenAction walkAction) {
        return new WalkAndOpenOpener(walkAction);
    }

    public WalkAndOpenAction delegate() {
        return walkAction;
    }

    @Override
    public Status tick(Minecraft mc) {
        IExecutionStep.Status status = walkAction.tick(mc);
        if (status == IExecutionStep.Status.RUNNING) {
            return Status.RUNNING;
        }
        if (status == IExecutionStep.Status.DONE) {
            return Status.OPENED;
        }
        failure = walkAction.failedBeforeOpen()
                ? InteractionFailure.APPROACH_UNREACHABLE
                : InteractionFailure.OPEN_TIMEOUT;
        failureDetail = walkAction.getFailureReason() != null ? walkAction.getFailureReason() : "";
        return Status.FAILED;
    }

    @Override
    public Container openedContainer(Minecraft mc) {
        return HeadlessContainerHelper.getOpenServerContainer(mc);
    }

    @Override
    public InteractionFailure failure() {
        return failure;
    }

    @Override
    public String failureDetail() {
        return failureDetail;
    }

    @Override
    public String statusText() {
        return walkAction.getStatusText();
    }

    public String diagnosticDetail() {
        return walkAction.diagnosticDetail();
    }

    @Override
    public void cancel(Minecraft mc) {
        walkAction.cancel(mc);
    }
}
