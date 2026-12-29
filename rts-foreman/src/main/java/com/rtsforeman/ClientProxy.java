package com.rtsforeman;

import com.rtsforeman.telemetry.TelemetryConfig;
import com.rtsforeman.telemetry.TelemetryServer;
import com.rtsforeman.command.ForemanCommand;
import com.rtsforeman.camera.CameraOverlayHandler;
import com.rtsforeman.camera.CameraWalkGuideRenderer;
import com.rtsforeman.input.CursorTracker;
import com.rtsforeman.scan.StationEvents;

import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.FMLCommonHandler;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.common.MinecraftForge;

public class ClientProxy extends CommonProxy {

    @Override
    public void preInit(FMLPreInitializationEvent event) {
        super.preInit(event);
        MinecraftForge.EVENT_BUS.register(new StationEvents());
        MinecraftForge.EVENT_BUS.register(new CameraOverlayHandler());
        MinecraftForge.EVENT_BUS.register(new CameraWalkGuideRenderer());
        FMLCommonHandler.instance()
            .bus()
            .register(new ClientTickHandler());
        // Samples Mouse.getEventX/Y inside Minecraft's Mouse.next() loop so the cursor-view HUD can
        // hit-test even while the pointer is ungrabbed (lwjgl3ify: Mouse.getX/Y read 0 then).
        FMLCommonHandler.instance()
            .bus()
            .register(new CursorTracker());
        ClientCommandHandler.instance.registerCommand(new ForemanCommand());
        TelemetryConfig.load(event);
        if (TelemetryConfig.enabled) TelemetryServer.start(TelemetryConfig.port);
        // 2026-12-25 in-game self-test harness: dormant unless BOTH -Drtsforeman.selftest=1 and the
        // trigger file exist (the harness itself checks the trigger file on its first tick).
        String selftestPropVal = System.getProperty("rtsforeman.selftest", "");
        boolean selftestProp = "true".equalsIgnoreCase(selftestPropVal) || "1".equals(selftestPropVal);
        java.io.File selftestTrigger = new java.io.File(
                event.getModConfigurationDirectory().getParentFile(), "rtsforeman-selftest.trigger");
        if (selftestProp || selftestTrigger.isFile()) {
            RtsForeman.LOG.info("[SELFTEST] preInit gate: prop={} trigger={}", selftestProp, selftestTrigger.isFile());
        }
        if (selftestProp) {
            FMLCommonHandler.instance().bus().register(new com.rtsforeman.selftest.SelfTestHarness());
        }
    }
}
