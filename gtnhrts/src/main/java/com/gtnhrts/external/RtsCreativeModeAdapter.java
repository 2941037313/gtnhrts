package com.gtnhrts.external;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.building.construction.CreativeBuildMode;
import net.minecraft.client.Minecraft;

/**
 * {@link CreativeModePort} 的 RTS 实现：只在这里碰 {@link RtsConfig} 与 {@link CreativeBuildMode}。
 * 外部工具层不直接依赖这些类。
 */
public final class RtsCreativeModeAdapter implements CreativeModePort {
    public static final RtsCreativeModeAdapter INSTANCE = new RtsCreativeModeAdapter();

    private RtsCreativeModeAdapter() {}

    @Override
    public boolean configured() {
        return RtsConfig.creativeFreeBuild;
    }

    @Override
    public boolean playerCreative() {
        return CreativeBuildMode.isCreativeClient(Minecraft.getMinecraft());
    }

    @Override
    public boolean active() {
        return CreativeBuildMode.isActive(Minecraft.getMinecraft());
    }

    @Override
    public void setConfigured(boolean enabled) {
        RtsConfig.creativeFreeBuild = enabled;
        RtsConfig.save();
    }
}
