package com.gtnhrts.interaction;

import net.minecraft.client.Minecraft;

/**
 * 一次原子客户端物理交互的统一会话接口（例如：走近箱子取料、打开机器装收、工作台合成、方块右键交互）。
 *
 * <p>交互层只关心“把这一次物理操作安全做完并汇报真实发生了什么”，不感知生产计划、工序依赖或库存预留。
 * 上层每 tick 驱动一次 {@link #tick(Minecraft)}，在返回 {@link State#FINISHED} 后读取 {@link #result()}。
 */
public interface IInteractionSession {
    enum State {
        /** 会话仍在进行中（走位、等待开窗、发送点击、等待服务端回执或归还光标）。 */
        RUNNING,
        /** 会话已结束（成功或失败均见 {@link #result()}）。 */
        FINISHED
    }

    /** 推进一个客户端 tick。会话结束后重复调用应保持幂等并返回 {@link State#FINISHED}。 */
    State tick(Minecraft mc);

    /** 会话处于 {@link State#FINISHED} 后返回最终回执；进行中返回 {@code null}。 */
    InteractionResult result();

    /** 面向日志或状态栏的简短当前步骤说明。 */
    String statusText();

    /** 主动中止会话，释放导航/按键占用并触发必要的窗口清理。 */
    default void cancel(Minecraft mc) {}
}
