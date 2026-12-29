package com.rtsforeman.legacy.building.topdown.server.pipeline.sync;

import com.rtsforeman.legacy.building.topdown.server.pipeline.core.PipelineContext;
import com.rtsforeman.legacy.building.topdown.server.pipeline.core.PipelinePipe;
import com.rtsforeman.legacy.building.topdown.server.pipeline.core.PipelineResult;
import com.rtsforeman.legacy.building.topdown.server.pipeline.core.TypedKey;
import com.rtsforeman.legacy.building.topdown.server.pipeline.validation.SessionValidatePipe;
import com.rtsforeman.legacy.building.topdown.server.storage.session.RtsStorageSession;
import com.rtsforeman.legacy.building.topdown.server.task.RtsEffectAccumulator;

/**
 * 在工作流操作完成后刷新存储/UI 页面。
 *
 * <p>需要在共享数据中有一个键为
 * {@link SessionValidatePipe#KEY_SESSION} 的会话。</p>
 *
 * <p>预期的上下文参数（可选）：</p>
 * <ul>
 *   <li>{@code "pageNumber"} —— {@code int} 要刷新的页面（默认：会话的当前页面）</li>
 * </ul>
 */
public final class UiRefreshPipe implements PipelinePipe<PipelineContext> {

    public static final TypedKey<Integer> ARG_PAGE_NUMBER =
            new TypedKey<>("pageNumber", Integer.class);

    @Override
    public PipelineResult execute(PipelineContext ctx) {
        RtsStorageSession session = ctx.getData(SessionValidatePipe.KEY_SESSION);
        if (session == null) {
            return PipelineResult.success(); // 非关键步骤，安全跳过即可
        }

        int page = ctx.hasData(ARG_PAGE_NUMBER)
                ? ctx.getData(ARG_PAGE_NUMBER)
                : session.browser.page;

        // 放置/挖掘管线只留下脏标记；Tick 末统一构建一次页面。
        session.browser.page = page;
        RtsEffectAccumulator.INSTANCE.markStorageViewDirty(
                ctx.player().getUniqueID(), ctx.player().dimension);
        RtsEffectAccumulator.INSTANCE.markPersistence(
                ctx.player().getUniqueID(), ctx.player().dimension);

        return PipelineResult.success();
    }
}
