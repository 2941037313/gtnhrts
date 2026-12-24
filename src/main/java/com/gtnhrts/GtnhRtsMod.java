package com.gtnhrts;

import com.gtnhrts.forge.R2Boot;
import com.gtnhrts.forge.R2Runtime;
import cpw.mods.fml.common.Mod;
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
@Mod(
        modid = GtnhRtsMod.MODID,
        name = GtnhRtsMod.NAME,
        version = Tags.VERSION,
        acceptableRemoteVersions = "*"
)
public final class GtnhRtsMod {
    public static final String MODID = "gtnhrts";
    public static final String NAME = "GTNH RTS Commander";
    public static final Logger LOG = LogManager.getLogger(MODID);

    @Mod.Instance(MODID)
    public static GtnhRtsMod INSTANCE;

    /** R2 runtime owned by this mod instance; old proxies are intentionally never initialized. */
    private R2Runtime runtime;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        if (event.getSide().isServer()) return;
        if (runtime != null) return;
        runtime = R2Boot.start(event);
    }

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        if (event.getSide().isServer()) return;
        R2Boot.init(event, runtime);
    }

    @Mod.EventHandler
    public void postInit(FMLPostInitializationEvent event) {
        if (event.getSide().isServer()) return;
        R2Boot.postInit(event, runtime);
    }
}
