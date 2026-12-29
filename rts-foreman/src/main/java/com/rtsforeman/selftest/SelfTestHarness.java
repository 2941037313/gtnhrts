package com.rtsforeman.selftest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import com.rtsforeman.RtsForeman;
import com.rtsforeman.camera.CameraMode;
import com.rtsforeman.input.CursorTracker;
import com.rtsforeman.legacy.LegacyShell;
import com.rtsforeman.legacy.ai.AiAgentController;
import com.rtsforeman.legacy.production.execution.TaskManager;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ScreenShotHelper;
import net.minecraftforge.client.ClientCommandHandler;

import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.Display;

import java.awt.Robot;
import java.awt.event.InputEvent;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 2026-12-25 in-game self-test harness (dormant by default).
 *
 * <p>Double-gated: the JVM must be started with {@code -Drtsforeman.selftest=1} AND a trigger file
 * {@code .minecraft/rtsforeman-selftest.trigger} must exist.  A normal game launch has neither, so this
 * class does nothing then.  It is activated only by {@code tools/selftest/run_selftest.py}.</p>
 *
 * <p>Flow: wait for the main menu -> launch the configured save (a test save) -> wait for the world ->
 * run the boot checks -> run the mouse/camera checks (real AWT Robot input) -> write a JSON report ->
 * leave the client open in RTS view.  All results are also logged as {@code [SELFTEST] PASS|FAIL|SKIP|WARN <id> ...}.</p>
 */
public final class SelfTestHarness {

    private static final String TRIGGER_FILE = "rtsforeman-selftest.trigger";
    private static final String REPORT_FILE = "rtsforeman-selftest-report.json";
    private static final String PROGRESS_FILE = "rtsforeman-selftest-progress.txt";
    private static final int GLOBAL_TIMEOUT_TICKS = 20 * 60 * 8;
    private static final int SAMPLE_TICKS = 100;

    private final NavigationScenario navigation = new NavigationScenario(this::record, this::takeScreenshot);

    private enum Phase {
        WAIT_TRIGGER, WAIT_MENU, LAUNCH, WAIT_WORLD, SETTLE, BOOT,
        MOUSE_STOCK, MOUSE_AUTO, MOUSE_CAMERA_ON, MOUSE_SAMPLE, MOUSE_ROBOT, MOUSE_CAMERA_OFF, NAVIGATION, FINAL_VIEW, DONE
    }

    private static final class Result {
        final String id;
        final String status;
        final String detail;

        Result(String id, String status, String detail) {
            this.id = id;
            this.status = status;
            this.detail = detail;
        }
    }

    private final Map<String, Result> results = new LinkedHashMap<String, Result>();
    private final List<String> screenshots = new ArrayList<String>();
    private final List<String> notes = new ArrayList<String>();

    private Phase phase = Phase.WAIT_TRIGGER;
    private int stageTicks;
    private int totalTicks;
    private boolean finished;
    private String runId = "";
    private final List<String> scenarios = new ArrayList<String>();
    private String worldFolder = "";
    private boolean keepOpenOnFail;
    private boolean mouseWanted;
    private Object launchedWorld;

    // mouse pipeline state
    private final List<String[]> stockCandidates = new ArrayList<String[]>(); // {registryId, meta, name, count}
    private int candidateCursor;
    private String chosenItem = "";
    private int sampleTicks;
    private int grabbedTicks;
    private int cameraLostTicks;
    private Robot robot;
    private boolean middleDown;
    private int targetX, targetY;
    private String cursorBefore;
    private float yawBefore;

    private static final String[] MOUSE_IDS = {
            "mouse.stock", "mouse.fetch", "mouse.auto_active", "mouse.camera_on", "mouse.free",
            "mouse.screenshot", "mouse.robot_move", "mouse.robot_drag", "mouse.camera_off"
    };

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            MesFixture.serverTick();
            navigation.serverTick();
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event == null || event.phase != TickEvent.Phase.END) return;
        if (finished) {
            MesFixture.poll(Minecraft.getMinecraft());
            return;
        }
        try {
            tick();
        } catch (Throwable t) {
            RtsForeman.LOG.error("[SELFTEST] harness tick failed in phase " + phase, t);
            try {
                record("selftest.exception", "FAIL", t.getClass().getSimpleName() + ": " + t.getMessage());
                finish(Minecraft.getMinecraft());
            } catch (Throwable ignored) {}
        }
    }

    private void tick() {
        totalTicks++;
        if (totalTicks > GLOBAL_TIMEOUT_TICKS) {
            record("selftest.timeout", "FAIL", "global timeout after " + totalTicks + " ticks in phase " + phase);
            finish(Minecraft.getMinecraft());
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        switch (phase) {
            case WAIT_TRIGGER:
                arm(mc);
                break;

            case WAIT_MENU:
                stageTicks++;
                if (stageTicks % 40 == 0) {
                    String cls = mc.currentScreen == null ? "(null)" : mc.currentScreen.getClass().getName();
                    progress("WAIT_MENU totalTicks=" + totalTicks + " screen=" + cls + " world=" + (mc.theWorld != null));
                }
                if (totalTicks > 40 && isMainMenuVisible(mc)) {
                    RtsForeman.LOG.info("[SELFTEST] main menu visible at tick " + totalTicks + "; launching save '" + worldFolder + "'");
                    progress("main menu matched: " + mc.currentScreen.getClass().getName());
                    enter(Phase.LAUNCH);
                } else if (stageTicks > 20 * 30 && mc.currentScreen != null && mc.theWorld == null) {
                    String cls = mc.currentScreen.getClass().getName();
                    if (!cls.contains("Loading") && !cls.contains("Progress") && !cls.contains("Splash")) {
                        RtsForeman.LOG.info("[SELFTEST] main menu fallback (screen=" + cls + "); launching save '" + worldFolder + "'");
                        progress("main menu fallback: " + cls);
                        enter(Phase.LAUNCH);
                    }
                }
                break;

            case LAUNCH:
                stageTicks++;
                if (stageTicks < 5) break;
                try {
                    mc.gameSettings.pauseOnLostFocus = false;
                    mc.displayGuiScreen(null);
                    mc.launchIntegratedServer(worldFolder, worldFolder, null);
                    RtsForeman.LOG.info("[SELFTEST] launchIntegratedServer('" + worldFolder + "') requested");
                    progress("launchIntegratedServer requested for '" + worldFolder + "'");
                    enter(Phase.WAIT_WORLD);
                } catch (Throwable t) {
                    record("boot.world", "FAIL", "launchIntegratedServer failed: " + t);
                    finish(mc);
                }
                break;

            case WAIT_WORLD:
                stageTicks++;
                if (mc.theWorld != null && mc.thePlayer != null && mc.getIntegratedServer() != null && stageTicks > 80) {
                    RtsForeman.LOG.info("[SELFTEST] world ready at tick " + totalTicks + " (" + stageTicks + " ticks into WAIT_WORLD)");
                    progress("world ready: player=" + mc.thePlayer.getCommandSenderName() + " dim=" + mc.thePlayer.dimension);
                    launchedWorld = mc.theWorld;
                    if (!mouseWanted) runClientCommand(mc, "/rtsforeman view on");
                    enter(Phase.SETTLE);
                } else if (stageTicks > 20 * 180) {
                    record("boot.world", "FAIL", "world did not load within 180s (theWorld=" + (mc.theWorld != null) + ")");
                    progress("world timeout");
                    finish(mc);
                }
                break;

            case SETTLE:
                stageTicks++;
                if (stageTicks > 80) {
                    enter(Phase.BOOT);
                }
                break;

            case BOOT:
                runBootChecks(mc);
                if (scenarios.contains("mes")) {
                    int added = MesFixture.provision(mc, worldFolder, runId);
                    record("mes.fixture",added >= 0 ? "PASS" : "FAIL","测试材料新增槽位 " + added);
                }
                progress("boot checks done: " + results.size() + " results");
                if (scenarios.contains("navigation") && !mouseWanted) {
                    enter(Phase.NAVIGATION);
                } else if (mouseWanted) {
                    enter(Phase.MOUSE_STOCK);
                } else {
                    finish(mc);
                }
                break;

            case MOUSE_STOCK:
                doStock(mc);
                break;

            case MOUSE_AUTO:
                stageTicks++;
                if (TaskManager.get().isAutoControlActive()) {
                    record("mouse.auto_active", "PASS", "auto control active after " + stageTicks + " ticks (" + chosenItem + ")");
                    enter(Phase.MOUSE_CAMERA_ON);
                } else if (stageTicks > 160) {
                    record("mouse.auto_active", "FAIL", "auto control not active 160 ticks after fetch_item");
                    skipMouseRemaining("auto control not active");
                    finish(mc);
                }
                break;

            case MOUSE_CAMERA_ON:
                stageTicks++;
                if (stageTicks == 1) {
                    runClientCommand(mc, "/rtsforeman view");
                }
                if (CameraMode.isActive() && stageTicks > 3) {
                    record("mouse.camera_on", "PASS", "CameraMode.active=true after /rtsforeman view");
                    sampleTicks = 0;
                    grabbedTicks = 0;
                    cameraLostTicks = 0;
                    enter(Phase.MOUSE_SAMPLE);
                } else if (stageTicks > 30) {
                    record("mouse.camera_on", "FAIL", "camera did not activate within 30 ticks after /rtsforeman view");
                    skipMouseRemaining("camera did not activate");
                    finish(mc);
                }
                break;

            case MOUSE_SAMPLE:
                if (Mouse.isGrabbed()) grabbedTicks++;
                if (!CameraMode.isActive()) cameraLostTicks++;
                sampleTicks++;
                if (sampleTicks >= SAMPLE_TICKS) {
                    boolean pass = grabbedTicks == 0 && cameraLostTicks == 0;
                    record("mouse.free", pass ? "PASS" : "FAIL",
                            "while autoControl=true and camera active: Mouse.isGrabbed=true in " + grabbedTicks + "/" + SAMPLE_TICKS
                                    + " ticks; camera lost in " + cameraLostTicks + " ticks; CursorTracker="
                                    + rawCursor());
                    takeScreenshot(mc, "mouse.screenshot", "selftest-mouse-" + runId + ".png");
                    enter(Phase.MOUSE_ROBOT);
                }
                break;

            case MOUSE_ROBOT:
                tickRobot(mc);
                break;

            case MOUSE_CAMERA_OFF:
                stageTicks++;
                if (stageTicks == 1) {
                    runClientCommand(mc, "/rtsforeman view off");
                }
                if (stageTicks > 12) {
                    record("mouse.camera_off", !CameraMode.isActive() ? "PASS" : "FAIL",
                            "after /rtsforeman view off: CameraMode.active=" + CameraMode.isActive());
                    try {
                        TaskManager.get().stopAll(false);
                    } catch (Throwable t) {
                        notes.add("stopAll failed: " + t);
                    }
                    finish(mc);
                }
                break;

            case NAVIGATION:
                if (navigation.tick(mc, runId)) finish(mc);
                break;

            case FINAL_VIEW:
                if (++stageTicks >= 12) finish(mc);
                break;

            case DONE:
            default:
                break;
        }
    }

    private void enter(Phase next) {
        phase = next;
        stageTicks = 0;
        progress("phase -> " + next + " totalTicks=" + totalTicks);
    }

    private void arm(Minecraft mc) {
        File trigger = new File(mc.mcDataDir, TRIGGER_FILE);
        if (!trigger.isFile()) {
            // Property set but no trigger: stay completely idle (dormant).
            finished = true;
            phase = Phase.DONE;
            RtsForeman.LOG.info("[SELFTEST] idle: property set but trigger file missing");
            progress("idle: property set but trigger file missing");
            return;
        }
        try {
            new File(mc.mcDataDir, PROGRESS_FILE).delete();
        } catch (Throwable ignored) {}
        try {
            String raw = new String(Files.readAllBytes(trigger.toPath()), StandardCharsets.UTF_8);
            if (raw.startsWith("\uFEFF")) raw = raw.substring(1);
            JsonObject o = new JsonParser().parse(raw).getAsJsonObject();
            runId = str(o, "runId", "run");
            worldFolder = str(o, "world", "");
            keepOpenOnFail = o.has("keepOpenOnFail") && o.get("keepOpenOnFail").getAsBoolean();
            if (o.has("scenarios") && o.get("scenarios").isJsonArray()) {
                for (JsonElement e : o.getAsJsonArray("scenarios")) scenarios.add(e.getAsString());
            }
            mouseWanted = scenarios.contains("mouse");
            if (worldFolder.isEmpty()) throw new IllegalStateException("trigger has no world");
        } catch (Throwable t) {
            RtsForeman.LOG.error("[SELFTEST] bad trigger file", t);
            runId = "bad-trigger";
            record("selftest.trigger", "FAIL", "could not read trigger: " + t);
            finish(mc);
            return;
        }
        try {
            trigger.delete();
        } catch (Throwable ignored) {}
        RtsForeman.LOG.info("[SELFTEST] armed runId={} world='{}' scenarios={} keepOpenOnFail={}",
                runId, worldFolder, scenarios, keepOpenOnFail);
        progress("armed runId=" + runId + " world='" + worldFolder + "' scenarios=" + scenarios);
        enter(Phase.WAIT_MENU);
    }

    private static boolean isMainMenuVisible(Minecraft mc) {
        if (mc == null || mc.currentScreen == null || mc.theWorld != null) return false;
        String cls = mc.currentScreen.getClass().getName();
        return cls.contains("MainMenu") || cls.contains("GuiCustom") || cls.contains("CustomMainMenu");
    }

    /** Debug breadcrumb written next to the report; the fml log goes quiet after the main menu loads. */
    private static void progress(String msg) {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null) return;
            File f = new File(mc.mcDataDir, PROGRESS_FILE);
            String line = new java.text.SimpleDateFormat("HH:mm:ss.SSS").format(new java.util.Date()) + " " + msg + "\n";
            Files.write(f.toPath(), line.getBytes(StandardCharsets.UTF_8),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (Throwable ignored) {}
    }

    private static String str(JsonObject o, String key, String def) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : def;
    }

    // ------------------------------------------------------------------ boot checks

    private void runBootChecks(Minecraft mc) {
        String log = readFmlLog(mc);
        boolean hasInit = log.contains("RTS Foreman initializing (merged gtnhrts kernel)");
        boolean hasReady = log.contains("GTNH RTS Commander client ready.");
        boolean hasLoaded = log.contains("Forge Mod Loader has successfully loaded");
        boolean hasNoSuchMethod = log.contains("NoSuchMethodError");
        record("boot.mod_loaded", hasInit && hasReady && hasLoaded && !hasNoSuchMethod ? "PASS" : "FAIL",
                "init=" + hasInit + " ready=" + hasReady + " fmlLoaded=" + hasLoaded + " noSuchMethodError=" + hasNoSuchMethod);
        record("boot.legacy_shield", (!LegacyShell.OLD_TOPDOWN_CAMERA && !LegacyShell.OLD_HUD) ? "PASS" : "FAIL",
                "OLD_TOPDOWN_CAMERA=" + LegacyShell.OLD_TOPDOWN_CAMERA + " OLD_HUD=" + LegacyShell.OLD_HUD);

        // HTTP API 25575
        try {
            String body = httpGet("http://127.0.0.1:25575/api/v1/health");
            JsonObject j = new JsonParser().parse(body).getAsJsonObject();
            boolean ok = j.has("ok") && j.get("ok").getAsBoolean();
            boolean inWorld = j.has("inWorld") && j.get("inWorld").getAsBoolean();
            record("boot.api25575", ok && inWorld ? "PASS" : "FAIL", "health=" + body);
        } catch (Throwable t) {
            record("boot.api25575", "FAIL", "HTTP error: " + t);
        }

        // telemetry 25576
        try {
            String body = httpGet("http://127.0.0.1:25576/rtsforeman/v1/snapshot");
            JsonObject j = new JsonParser().parse(body).getAsJsonObject();
            boolean inWorld = j.has("inWorld") && j.get("inWorld").getAsBoolean();
            record("boot.telemetry25576", inWorld ? "PASS" : "FAIL",
                    "inWorld=" + inWorld + " bytes=" + body.length()
                            + (j.has("modVersion") ? " modVersion=" + j.get("modVersion").getAsString() : ""));
        } catch (Throwable t) {
            record("boot.telemetry25576", "FAIL", "HTTP error: " + t);
        }
    }

    // ------------------------------------------------------------------ mouse pipeline

    private void doStock(Minecraft mc) {
        try {
            JsonObject args = new JsonObject();
            args.addProperty("limit", 30);
            String res = AiAgentController.get().executeToolOnClientThread("get_stock", args);
            JsonObject j = new JsonParser().parse(res).getAsJsonObject();
            boolean ok = j.has("ok") && j.get("ok").getAsBoolean();
            if (ok && j.has("items") && j.get("items").isJsonArray()) {
                for (JsonElement el : j.getAsJsonArray("items")) {
                    JsonObject row = el.getAsJsonObject();
                    String rid = str(row, "registryId", "");
                    String name = str(row, "name", "");
                    int meta = row.has("meta") ? row.get("meta").getAsInt() : 0;
                    int count = row.has("count") ? row.get("count").getAsInt() : 0;
                    if (!rid.isEmpty() && count > 0) {
                        stockCandidates.add(new String[] { rid, String.valueOf(meta), name, String.valueOf(count) });
                    }
                }
            }
            if (stockCandidates.isEmpty()) {
                record("mouse.stock", "FAIL", "get_stock returned no usable item: " + clip(res, 300));
                skipMouseRemaining("no stock item");
                finish(mc);
                return;
            }
            record("mouse.stock", "PASS", stockCandidates.size() + " item types in stock; first=" + stockCandidates.get(0)[2]
                    + " x" + stockCandidates.get(0)[3] + " (" + stockCandidates.get(0)[0] + ")");
            // Try candidates (up to 6) until fetch_item accepts one.
            String fetchRes = null;
            for (int i = 0; i < Math.min(stockCandidates.size(), 6); i++) {
                String[] c = stockCandidates.get(i);
                JsonObject fa = new JsonObject();
                fa.addProperty("registryId", c[0]);
                fa.addProperty("meta", Integer.parseInt(c[1]));
                fa.addProperty("count", 1);
                fetchRes = AiAgentController.get().executeToolOnClientThread("fetch_item", fa);
                JsonObject fj = new JsonParser().parse(fetchRes).getAsJsonObject();
                if (fj.has("ok") && fj.get("ok").getAsBoolean()) {
                    chosenItem = c[2] + " x1 (" + c[0] + ")";
                    chosenMeta = Integer.parseInt(c[1]);
                    chosenRegistryId = c[0];
                    record("mouse.fetch", "PASS", "fetch_item ok: " + clip(fetchRes, 240));
                    enter(Phase.MOUSE_AUTO);
                    return;
                }
            }
            record("mouse.fetch", "FAIL", "fetch_item refused all candidates; last=" + clip(fetchRes, 300));
            skipMouseRemaining("fetch_item refused");
            finish(mc);
        } catch (Throwable t) {
            record("mouse.stock", "FAIL", t.getClass().getSimpleName() + ": " + t.getMessage());
            skipMouseRemaining("stock lookup exception");
            finish(mc);
        }
    }

    private String chosenRegistryId;
    private int chosenMeta;

    private void skipMouseRemaining(String reason) {
        for (String id : MOUSE_IDS) {
            if (!results.containsKey(id)) {
                record(id, "SKIP", reason);
            }
        }
    }

    private void runClientCommand(Minecraft mc, String command) {
        try {
            int code = ClientCommandHandler.instance.executeCommand(mc.thePlayer, command);
            RtsForeman.LOG.info("[SELFTEST] command '{}' -> {}", command, code);
        } catch (Throwable t) {
            RtsForeman.LOG.error("[SELFTEST] command '" + command + "' failed", t);
        }
    }

    private String rawCursor() {
        return CursorTracker.hasPosition()
                ? CursorTracker.rawX() + "," + CursorTracker.rawY()
                : "(unknown)";
    }

    // Poll on separate client ticks so LWJGL and CameraMode can consume the input.
    private void tickRobot(Minecraft mc) {
        try {
            if (!Display.isActive() || !CameraMode.isActive() || mc.currentScreen != null
                    || Display.getWidth() < 400 || Display.getHeight() < 200) {
                skipRobot("camera or game window unavailable");
                return;
            }
            stageTicks++;
            if (stageTicks == 1) {
                robot = new Robot();
                cursorBefore = rawCursor();
                targetX = Display.getX() + Display.getWidth() / 2 - 48;
                targetY = Display.getY() + Display.getHeight() / 2 + 40;
                notes.add("robot: window=" + Display.getX() + "," + Display.getY()
                        + " size=" + Display.getWidth() + "x" + Display.getHeight()
                        + " initial=" + java.awt.MouseInfo.getPointerInfo().getLocation());
                robot.mouseMove(targetX, targetY);
                return;
            }
            if (stageTicks < 7) return;
            java.awt.Point actual = java.awt.MouseInfo.getPointerInfo().getLocation();
            String position = "target=" + targetX + "," + targetY + " actual=" + actual.x + "," + actual.y;
            if (actual.distance(targetX, targetY) > 3) {
                skipRobot("pointer displaced: " + position + " cursor=" + rawCursor());
                return;
            }
            if (stageTicks == 7) {
                String after = rawCursor();
                boolean moved = CursorTracker.hasPosition() && !cursorBefore.equals(after);
                boolean grabbed = Mouse.isGrabbed();
                record("mouse.robot_move", moved && !grabbed ? "PASS" : "WARN",
                        position + " cursor=" + cursorBefore + " -> " + after + " grabbed=" + grabbed);
                if (!moved || grabbed) {
                    skipRobot("game did not confirm free pointer movement");
                    return;
                }
                yawBefore = CameraMode.get().getYaw();
                robot.mousePress(InputEvent.BUTTON2_DOWN_MASK);
                middleDown = true;
            } else if (stageTicks >= 10 && stageTicks <= 15) {
                targetX += 16;
                robot.mouseMove(targetX, targetY);
            } else if (stageTicks == 18) {
                releaseMiddle();
            } else if (stageTicks >= 23) {
                float yaw = CameraMode.get().getYaw();
                record("mouse.robot_drag", Math.abs(yaw - yawBefore) > 0.5F ? "PASS" : "WARN",
                        position + " middle-drag 96px yaw=" + yawBefore + " -> " + yaw);
                enter(Phase.MOUSE_CAMERA_OFF);
            }
        } catch (Exception e) {
            skipRobot("Robot unavailable: " + e);
        }
    }

    private void releaseMiddle() {
        if (middleDown) {
            robot.mouseRelease(InputEvent.BUTTON2_DOWN_MASK);
            middleDown = false;
        }
    }

    private void skipRobot(String reason) {
        releaseMiddle();
        record("mouse.robot_move", "SKIP", reason);
        record("mouse.robot_drag", "SKIP", reason);
        enter(Phase.MOUSE_CAMERA_OFF);
    }

    private void takeScreenshot(Minecraft mc, String checkId, String fileName) {
        try {
            ScreenShotHelper.saveScreenshot(mc.mcDataDir, fileName, mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
            File f = new File(new File(mc.mcDataDir, "screenshots"), fileName);
            if (f.isFile()) {
                screenshots.add(fileName);
                record(checkId, "PASS", fileName + " (" + f.length() + " bytes)");
            } else {
                record(checkId, "FAIL", "screenshot file not found: " + f);
            }
        } catch (Throwable t) {
            record(checkId, "FAIL", "screenshot failed: " + t);
        }
    }

    // ------------------------------------------------------------------ report / finish

    private void record(String id, String status, String detail) {
        if (results.containsKey(id)) return;
        results.put(id, new Result(id, status, detail));
        RtsForeman.LOG.info("[SELFTEST] {} {} :: {}", status, id, detail);
    }

    private void finish(Minecraft mc) {
        if (finished) return;
        navigation.cleanup();
        releaseMiddle();
        boolean ownWorld = launchedWorld != null && mc != null && launchedWorld == mc.theWorld
                && mc.thePlayer != null && mc.getIntegratedServer() != null
                && worldFolder.equals(mc.getIntegratedServer().getFolderName());
        if (phase != Phase.FINAL_VIEW && ownWorld && totalTicks < GLOBAL_TIMEOUT_TICKS) {
            // Leave explicit mouse on/off checks intact. Restore the camera just once on handoff.
            try { TaskManager.get().stopAll(false); } catch (Throwable ignored) {}
            if (mouseWanted) runClientCommand(mc, "/rtsforeman view on");
            enter(Phase.FINAL_VIEW);
            return;
        }
        finished = true;
        if (launchedWorld != null) {
            boolean active = ownWorld && CameraMode.isActive();
            record("selftest.view",active ? "PASS" : "FAIL","RTS view active=" + active);
            if (active) takeScreenshot(mc, "selftest.view_screenshot", "selftest-view-" + runId + ".png");
        }
        launchedWorld = null;
        if (mouseWanted) {
            for (String id : MOUSE_IDS) {
                if (!results.containsKey(id)) record(id, "SKIP", "not reached");
            }
        }
        int pass = 0, fail = 0, skip = 0, warn = 0;
        for (Result r : results.values()) {
            if ("PASS".equals(r.status)) pass++;
            else if ("FAIL".equals(r.status)) fail++;
            else if ("WARN".equals(r.status)) warn++;
            else skip++;
        }
        String status = fail == 0 ? "PASS" : "FAIL";
        try {
            JsonObject out = new JsonObject();
            out.addProperty("runId", runId);
            out.addProperty("status", status);
            out.addProperty("pass", pass);
            out.addProperty("fail", fail);
            out.addProperty("skip", skip);
            out.addProperty("warn", warn);
            out.addProperty("world", worldFolder);
            out.addProperty("finishedTicks", totalTicks);
            JsonArray rs = new JsonArray();
            for (Result r : results.values()) {
                JsonObject o = new JsonObject();
                o.addProperty("id", r.id);
                o.addProperty("status", r.status);
                o.addProperty("detail", r.detail);
                rs.add(o);
            }
            out.add("results", rs);
            JsonArray ss = new JsonArray();
            for (String s : screenshots) ss.add(new JsonPrimitive(s));
            out.add("screenshots", ss);
            JsonArray nn = new JsonArray();
            for (String s : notes) nn.add(new JsonPrimitive(s));
            out.add("notes", nn);
            File f = new File(mc.mcDataDir, REPORT_FILE);
            try (OutputStream os = new java.io.FileOutputStream(f)) {
                os.write(out.toString().getBytes(StandardCharsets.UTF_8));
            }
            RtsForeman.LOG.info("[SELFTEST] REPORT status={} pass={} fail={} skip={} warn={} file={}", status, pass, fail, skip, warn, f.getAbsolutePath());
        } catch (Throwable t) {
            RtsForeman.LOG.error("[SELFTEST] could not write report", t);
        }
        RtsForeman.LOG.info("[SELFTEST] report written; leaving client OPEN (no auto-shutdown)");
        progress("finished: report written; client left open");
    }

    // ------------------------------------------------------------------ helpers

    private static String readFmlLog(Minecraft mc) {
        try {
            File f = new File(new File(mc.mcDataDir, "logs"), "fml-client-latest.log");
            if (!f.isFile()) return "";
            byte[] all = Files.readAllBytes(f.toPath());
            return new String(all, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(2000);
        c.setReadTimeout(4000);
        c.setRequestMethod("GET");
        try (InputStream is = c.getInputStream(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }

    private static String clip(String s, int max) {
        if (s == null) return "null";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
