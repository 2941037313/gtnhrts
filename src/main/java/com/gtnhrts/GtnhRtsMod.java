package com.gtnhrts;

import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.SidedProxy;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Pure client-side GTNH automation mod:
 * - Baritone-style 1.7.10 pathfinding & legit physical interaction
 * - Multi-stage production planner (preferring world machines, falling back to crafting stations)
 * - NEI + GT5u + Vanilla machine & crafting-station execution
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

    @SidedProxy(
            clientSide = "com.gtnhrts.ClientProxy",
            serverSide = "com.gtnhrts.CommonProxy"
    )
    public static CommonProxy proxy;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        if (event.getSide().isServer()) return;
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
