package com.rtsforeman.legacy.external;

/**
 * 外部工具层（{@code autobuild_creative_*}）依赖的「创造模式免材料建造」端口。
 *
 * <p>这个接口只用 JDK 类型，不引用任何 RTS / Minecraft 类；具体实现由
 * {@link RtsCreativeModeAdapter} 直接绑定（显式类引用，无反射/服务查找）。以后要脱离 RTS 时，
 * 换一个实现即可，工具层/页面 JSON 契约不变。</p>
 */
public interface CreativeModePort {
    /** 配置开关的当前值（与是否处于创造模式无关的持久偏好）。 */
    boolean configured();

    /** 本地玩家此刻是否确实处于创造模式（capabilities + PlayerController 都确认）。 */
    boolean playerCreative();

    /** 免材料建造此刻是否真正生效（= configured && playerCreative）。 */
    boolean active();

    /** 写入配置开关（持久化）。不改变创造力判定：非创造时即使开启也不生效。 */
    void setConfigured(boolean enabled);
}
