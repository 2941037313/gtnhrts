package com.rtsforeman.telemetry;

import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.rtsforeman.RtsForeman;
import com.rtsforeman.Tags;
import com.rtsforeman.scan.ForemanStations;

/**
 * 只读遥测快照（25576）。
 *
 * <p>2026-12-24 M1：gtnhrts 已移除，快照只含 rtsforeman 自有数据（player / stations / counts.stations /
 * rtsBridge 的账本计数）。原 gtnhrts 的 taskReport/queue/activeJob/counts.queue… 字段不再出现。</p>
 */
public final class TelemetrySampler {

    private static final Gson GSON = new GsonBuilder().serializeNulls()
        .create();
    private static final String INITIAL_JSON = "{\"schema\":1,\"inWorld\":false,\"initializing\":true}";

    private static volatile String latestJson = INITIAL_JSON;
    private static long lastCaptureMs;

    private TelemetrySampler() {}

    public static String latestJson() {
        return latestJson;
    }

    /** Called from {@code ClientTickHandler} at the END of every client tick. */
    public static void onGtnhrtsTick() {
        if (!TelemetryConfig.enabled) return;
        long now = System.currentTimeMillis();
        if (now - lastCaptureMs < Math.max(100, TelemetryConfig.snapshotIntervalMs)) return;
        lastCaptureMs = now;
        try {
            latestJson = GSON.toJson(buildSnapshot());
        } catch (Throwable t) {
            RtsForeman.LOG.warn("Telemetry snapshot failed: " + t);
            latestJson = errorJson(t);
        }
    }

    private static JsonObject buildSnapshot() {
        JsonObject root = new JsonObject();
        root.addProperty("schema", 1);
        root.addProperty("modVersion", Tags.VERSION);
        root.addProperty("generatedAt", System.currentTimeMillis());

        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            root.addProperty("inWorld", false);
            return root;
        }
        root.addProperty("inWorld", true);
        try {
            JourneyMapStore.setContext(mc.mcDataDir, mc.theWorld.provider.dimensionId);
        } catch (Throwable ignored) {}
        root.add("player", playerJson(mc));

        JsonObject counts = new JsonObject();
        try {
            List<ForemanStations.Entry> entries = ForemanStations.get().snapshot();
            root.add("stations", stationsJson());
            counts.addProperty("stations", ForemanStations.get().count());
            root.add("rtsBridge", rtsBridgeJson(entries, ForemanStations.get().currentDim()));
        } catch (Throwable t) {
            root.addProperty("stationsError", String.valueOf(t));
        }
        root.add("counts", counts);
        return root;
    }

    private static JsonObject playerJson(Minecraft mc) {
        EntityClientPlayerMP p = mc.thePlayer;
        JsonObject o = new JsonObject();
        o.addProperty("name", String.valueOf(p.getCommandSenderName()));
        o.addProperty("x", round(p.posX));
        o.addProperty("y", round(p.posY));
        o.addProperty("z", round(p.posZ));
        o.addProperty("yaw", round(p.rotationYaw));
        o.addProperty("pitch", round(p.rotationPitch));
        o.addProperty("dim", mc.theWorld.provider.dimensionId);
        o.addProperty("dimName", String.valueOf(mc.theWorld.provider.getDimensionName()));
        o.addProperty("health", round(p.getHealth()));
        o.addProperty("food", p.getFoodStats().getFoodLevel());
        return o;
    }

    private static JsonElement stationsJson() {
        JsonArray arr = new JsonArray();
        List<ForemanStations.Entry> entries = ForemanStations.get().snapshot();
        for (ForemanStations.Entry e : entries) {
            JsonObject o = new JsonObject();
            o.addProperty("dim", e.dim);
            o.addProperty("online", ForemanStations.get().isLive(e));
            o.addProperty("type", e.type);
            o.addProperty("machineId", e.machineId);
            o.addProperty("name", e.name);
            o.addProperty("tier", e.tier);
            o.addProperty("metaTileId", e.metaTileId);
            o.addProperty("configuredCircuit", e.configuredCircuit);
            o.addProperty("heatCapacity", e.heatCapacity);
            o.addProperty("insideCleanroom", e.insideCleanroom);
            o.addProperty("underpowered", e.underpowered);
            o.addProperty("updatedAt", e.updatedAt);
            o.addProperty("binding", e.binding);
            o.addProperty("boundAt", e.boundAt);
            o.addProperty("rtsRegistered", ForemanStations.get().isRegisteredInRts(e));
            o.addProperty("rtsActive", ForemanStations.get().isActiveInRts(e));
            o.addProperty("inStorageContents", ForemanStations.get().hasStorageContentsEntry(e));
            JsonArray pos = new JsonArray();
            pos.add(new JsonPrimitive(e.x));
            pos.add(new JsonPrimitive(e.y));
            pos.add(new JsonPrimitive(e.z));
            o.add("pos", pos);
            o.add("inputBuses", posArray(e.inputBuses));
            o.add("outputBuses", posArray(e.outputBuses));
            o.add("inputHatches", posArray(e.inputHatches));
            o.add("outputHatches", posArray(e.outputHatches));
            arr.add(o);
        }
        return arr;
    }

    /**
     * Diagnostic bridge over Foreman's ledger counts (M1: gtnhrts UI/registry counts are gone;
     * registryStations/activeStations now just mirror the live ledger entries).
     */
    private static JsonObject rtsBridgeJson(List<ForemanStations.Entry> entries, int currentDim) {
        ForemanStations stations = ForemanStations.get();
        JsonObject o = new JsonObject();
        int ledgerCurrent = 0;
        int registered = 0;
        int active = 0;
        for (ForemanStations.Entry e : entries) {
            if (e.dim != currentDim) continue;
            ledgerCurrent++;
            if (stations.isRegisteredInRts(e)) registered++;
            if (stations.isActiveInRts(e)) active++;
        }
        o.addProperty("ledgerStations", ledgerCurrent);
        o.addProperty("ledgerStationsAllDimensions", entries.size());
        o.addProperty("registryStations", registered);
        o.addProperty("activeStations", active);
        o.addProperty("lastSyncAttemptAt", stations.lastSyncAttemptAtMs());
        o.addProperty("lastSyncAt", stations.lastSyncAtMs());
        String error = stations.lastSyncError();
        if (error == null || error.isEmpty()) o.add("lastSyncError", JsonNull.INSTANCE);
        else o.addProperty("lastSyncError", error);
        return o;
    }

    private static JsonArray posArray(List<int[]> list) {
        JsonArray out = new JsonArray();
        if (list != null) {
            for (int[] p : list) {
                if (p == null || p.length < 3) continue;
                JsonArray a = new JsonArray();
                a.add(new JsonPrimitive(p[0]));
                a.add(new JsonPrimitive(p[1]));
                a.add(new JsonPrimitive(p[2]));
                out.add(a);
            }
        }
        return out;
    }

    private static double round(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return value;
        return Math.round(value * 100.0D) / 100.0D;
    }

    private static String errorJson(Throwable t) {
        JsonObject root = new JsonObject();
        root.addProperty("schema", 1);
        root.addProperty("modVersion", Tags.VERSION);
        root.addProperty("generatedAt", System.currentTimeMillis());
        root.addProperty("inWorld", true);
        root.addProperty("error", String.valueOf(t));
        return GSON.toJson(root);
    }

}
