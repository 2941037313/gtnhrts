package com.rtsforeman.legacy;

import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.SidedProxy;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * 纯客户端 GTNH 自动化模组：
 * - 1.7.10 自动寻路与合法物理交互
 * - 多阶段生产规划器（优先使用世界内机器，回退至合成台/工作站）
 * - NEI + GT5U + 原版机器与合成站自动执行
 */
// 2026-12-24 merge: the @Mod annotation was removed from this legacy entry; rtsforeman's
// RtsForeman (@Mod, modid=rtsforeman) is the single mod entry now and calls preInit/init/postInit
// below.  INSTANCE/proxy are assigned by RtsForeman.preInit (FML no longer injects them here).
public final class GtnhRtsMod {
    public static final String MODID = "gtnhrts";
    public static final String NAME = "GTNH RTS Commander";
    public static final Logger LOG = LogManager.getLogger(MODID);

    @Mod.Instance(MODID)
    public static GtnhRtsMod INSTANCE;

    @SidedProxy(
            clientSide = "com.rtsforeman.legacy.ClientProxy",
            serverSide = "com.rtsforeman.legacy.CommonProxy"
    )
    public static CommonProxy proxy;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        if (event.getSide().isServer()) return;
        FailureLog.configure(event.getModConfigurationDirectory().toPath().toAbsolutePath().getParent());
        proxy.preInit(event);
    }

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        if (event.getSide().isServer()) return;
        proxy.init(event);
    }

    @Mod.EventHandler
    public void postInit(FMLPostInitializationEvent event) {
        if (event.getSide().isServer()) return;
        proxy.postInit(event);
    }
}
