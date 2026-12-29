package com.rtsforeman.telemetry;

import java.io.File;

import net.minecraftforge.common.config.Configuration;

import com.rtsforeman.RtsForeman;

import cpw.mods.fml.common.event.FMLPreInitializationEvent;

public final class TelemetryConfig {

    public static boolean enabled = true;
    public static int port = 25576;
    public static int snapshotIntervalMs = 500;

    private TelemetryConfig() {}

    public static void load(FMLPreInitializationEvent event) {
        try {
            Configuration cfg = new Configuration(
                new File(event.getModConfigurationDirectory(), "rtsforeman.cfg"));
            cfg.load();
            enabled = cfg.getBoolean(
                "enabled",
                "telemetry",
                true,
                "Expose the read-only local telemetry HTTP server (127.0.0.1 only).");
            port = cfg.getInt("port", "telemetry", 25576, 1024, 65535, "Local telemetry HTTP port.");
            snapshotIntervalMs = cfg.getInt(
                "snapshotIntervalMs",
                "telemetry",
                500,
                100,
                10000,
                "Minimum milliseconds between two telemetry snapshots.");
            if (cfg.hasChanged()) cfg.save();
        } catch (Throwable t) {
            RtsForeman.LOG.warn("Could not load telemetry config, using defaults: " + t);
        }
    }
}
