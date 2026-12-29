package com.rtsforeman.legacy;

/**
 * 2026-12-25 "胖版先屏蔽、后删除" 的总闸（fat → slim）。
 *
 * <p>每个布尔 = 一层旧 RTS 指挥官行为。{@code false} = 屏蔽（旧行为停用，代码仍在，可一键恢复）；
 * {@code true} = 旧行为照旧。流程：屏蔽 → 构建/装包/实机验证 → 下一轮把这些代码真正删掉
 * （删的时候连着对应开关一起删）。</p>
 *
 * <p>不在这里开关的东西：内核业务逻辑（合成/工单/工作流/执行）、25575 API、25576 遥测 —— 原样保留。</p>
 */
public final class LegacyShell {

    private LegacyShell() {}

    /**
     * S1（旧俯视 RTS 相机 / 旧输入）：G 键进入俯视模式、旧相机 tick、旧 Ctrl+右键寻路 tick。
     * 屏蔽后只有 rtsforeman 自己的 /rtsforeman view 相机与右键走路/指挥线接管。
     */
    public static final boolean OLD_TOPDOWN_CAMERA = false;

    /**
     * S2（旧 HUD）：RtsHudOverlay 的 HUD overlay / Angelica post-hook / 灵动岛（RtsDynamicIsland）及其点击路由。
     * 屏蔽后旧 HUD 不再画、也不再吃鼠标；交互屏（B 指挥台等）不受影响。
     */
    public static final boolean OLD_HUD = false;
}
