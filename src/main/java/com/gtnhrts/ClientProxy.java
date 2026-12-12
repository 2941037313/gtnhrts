package com.gtnhrts;

import com.gtnhrts.baritone.render.PathRenderer;
import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.dev.RtsDevE2EHarness;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.hud.RtsHudOverlay;
import com.gtnhrts.nei.NeiBridge;
import com.gtnhrts.oresim.OreSimConfig;
import com.gtnhrts.oresim.OreSimManager;
import com.gtnhrts.oresim.render.OreSimOverlayRenderer;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.common.MinecraftForge;

public class ClientProxy extends CommonProxy {
    @Override
    public void preInit(FMLPreInitializationEvent event) {
        super.preInit(event);
        RtsConfig.load(event.getModConfigurationDirectory());
        OreSimConfig.load(event.getModConfigurationDirectory());
    }

    @Override
    public void init(FMLInitializationEvent event) {
        super.init(event);
        GtnhRtsMod.LOG.info("GTNH RTS Commander client initializing (Auto-Crafting + Hcrab RTS Building + OreSim/SeedCracker)...");

        RtsKeyHandler.registerKeyBindings();
        AutoInputGuard inputGuard = new AutoInputGuard();
        FMLCommonHandler.instance().bus().register(new RtsKeyHandler());
        FMLCommonHandler.instance().bus().register(inputGuard);
        FMLCommonHandler.instance().bus().register(TaskManager.get());
        FMLCommonHandler.instance().bus().register(OreSimManager.get());
        FMLCommonHandler.instance().bus().register(com.gtnhrts.core.ClientWarmupManager.get());
        FMLCommonHandler.instance().bus().register(com.gtnhrts.features.thaumcraft.Tc4ResearchAutoController.get());
        FMLCommonHandler.instance().bus().register(com.gtnhrts.ai.AiAgentController.get());

        MinecraftForge.EVENT_BUS.register(inputGuard);
        MinecraftForge.EVENT_BUS.register(com.gtnhrts.execution.HeadlessContainerHelper.get());
        MinecraftForge.EVENT_BUS.register(com.gtnhrts.features.thaumcraft.Tc4ResearchAutoController.get());
        MinecraftForge.EVENT_BUS.register(new PathRenderer());
        MinecraftForge.EVENT_BUS.register(new com.gtnhrts.projection.ProjectionRenderer());
        MinecraftForge.EVENT_BUS.register(new OreSimOverlayRenderer());
        MinecraftForge.EVENT_BUS.register(new RtsHudOverlay());
        MinecraftForge.EVENT_BUS.register(com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay.get());

        com.gtnhrts.ui.glass.AngelicaHudHook.installPostHudHook(new Runnable() {
            @Override
            public void run() {
                RtsHudOverlay.onAngelicaPostRenderHud();
            }
        });

        if (!com.gtnhrts.dev.UiPerfBenchmarkHarness.initIfEnabled()) {
            RtsDevE2EHarness.initIfEnabled();
        }
        try {
            com.gtnhrts.dev.RtsCommanderBridge.initIfEnabled();
        } catch (LinkageError e) {
            GtnhRtsMod.LOG.info("Skipping RtsCommanderBridge (optional GT5u/ModularUI dependency absent): {}", e.getMessage());
        }
    }

    @Override
    public void postInit(FMLPostInitializationEvent event) {
        NeiBridge.init();
        com.gtnhrts.core.ClientWarmupManager.get().registerRecipeReloadListener();
        com.gtnhrts.ai.AiAgentController.get().startLocalServerIfEnabled();
        GtnhRtsMod.LOG.info("GTNH RTS Commander client ready.");
    }
}
