package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.IInteractionSession;
import com.gtnhrts.interaction.InteractionResult;
import net.minecraft.client.Minecraft;

import java.util.Objects;

/**
 * 生产执行层（{@link IExecutionStep}）到独立交互底座（{@link IInteractionSession}）的轻量适配器。
 * 阶段 3 起新迁移的交互实现可直接通过该适配器接入 {@code ProductionJob}，无需修改任务总控循环。
 */
public final class InteractionSessionStep implements IExecutionStep {
    private final IInteractionSession session;
    private InteractionResult result;

    public InteractionSessionStep(IInteractionSession session) {
        this.session = Objects.requireNonNull(session, "session");
    }

    public InteractionResult result() {
        return result;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (session.tick(mc) != IInteractionSession.State.FINISHED) {
            return Status.RUNNING;
        }
        result = session.result();
        return result != null && result.isOk() ? Status.DONE : Status.FAILED;
    }

    @Override
    public String getStatusText() {
        return session.statusText();
    }

    @Override
    public String getFailureReason() {
        if (result == null || result.isOk()) return "";
        return result.detail().isEmpty() ? result.failure().name() : result.detail();
    }

    @Override
    public void cancel(Minecraft mc) {
        session.cancel(mc);
        result = session.result();
    }
}
