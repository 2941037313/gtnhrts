package com.rtsforeman.legacy.building.topdown.server.progression;

/**
 * 旧版进度门控所使用的服务端 RTS 能力枚举名称。
 *
 * <p>当前分支已移除技能树实现；保留这些功能枚举仅作为精简兼容层，使现有 RTS 服务
 * 在正式插件服务完全接管前仍维持统一的权限守卫入口。
 */
public enum RtsFeature {
    CAMERA,
    LINK_STORAGE,
    STORAGE_BROWSER,
    REMOTE_PLACE,
    REMOTE_BREAK,
    ROTATE_BLOCK,
    INTERACT,
    FUNNEL,
    AUTO_STORE_MINED_DROPS,
    REMOTE_GUI_BINDING,
    CRAFT_TERMINAL,
    JEI_TRANSFER,
    FLUID_HANDLING,
    ULTIMINE,
    AREA_MINE,
    AREA_DESTROY,
    BLUEPRINTS,
    RANGE_CULLING
}
