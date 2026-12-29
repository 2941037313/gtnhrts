package com.rtsforeman;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.SidedProxy;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;

@Mod(
    modid = RtsForeman.MODID,
    name = RtsForeman.NAME,
    version = Tags.VERSION,
    acceptedMinecraftVersions = "[1.7.10]")
public class RtsForeman {

    public static final String MODID = "rtsforeman";
    public static final String NAME = "RTS Foreman";
    public static final Logger LOG = LogManager.getLogger(MODID);

    @SidedProxy(clientSide = "com.rtsforeman.ClientProxy", serverSide = "com.rtsforeman.CommonProxy")
    public static CommonProxy proxy;

    /**
     * 2026-12-24 merge: the former gtnhrts kernel now lives in this jar as com.rtsforeman.legacy.*
     * (renamed from com.gtnhrts.* by script).  Its GtnhRtsMod is no longer a @Mod; this class is the
     * single mod entry and forwards the three FML lifecycle events to it.
     */
    private com.rtsforeman.legacy.GtnhRtsMod legacy;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        proxy.preInit(event);
        LOG.info("RTS Foreman initializing (merged gtnhrts kernel)");
        com.rtsforeman.legacy.GtnhRtsMod kernel = new com.rtsforeman.legacy.GtnhRtsMod();
        com.rtsforeman.legacy.GtnhRtsMod.INSTANCE = kernel;
        com.rtsforeman.legacy.GtnhRtsMod.proxy = event.getSide().isClient()
                ? new com.rtsforeman.legacy.ClientProxy()
                : new com.rtsforeman.legacy.CommonProxy();
        this.legacy = kernel;
        kernel.preInit(event);
    }

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        if (legacy != null) legacy.init(event);
    }

    @Mod.EventHandler
    public void postInit(FMLPostInitializationEvent event) {
        if (legacy != null) legacy.postInit(event);
    }
}
