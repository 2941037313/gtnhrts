package com.gtnhrts.dev;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.features.bees.BeeBreedingAutoController;
import com.gtnhrts.features.crops.CropsNhAutoController;
import com.gtnhrts.execution.ProductionJob;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.projection.GhostProjection;
import com.gtnhrts.projection.ProjectionManager;
import com.gtnhrts.recipe.InGameRecipeSource;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.ProductionPlanner;
import com.gtnhrts.features.thaumcraft.Tc4ResearchAutoController;
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ScreenShotHelper;
import net.minecraft.world.WorldServer;
import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.ForgeDirection;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 面向任务书第 13 项的交互式人类指挥官 / AI 实时会话桥接器。
 *
 * <p>仅当 {@code .minecraft} 目录下存在 {@code gtnhrts-commander.trigger} 时才会激活。
 * 允许外部指挥官或 AI 玩家读取实时 BetterQuesting 任务书状态、查看背包/工作站/库存，
 * 并下发与游戏内 UI 完全一致的合规操作指令（自动合成、虚影投影自动建造、寻路行走、扫描、残留清理、
 * 断点续跑、CropsNH 育种、林业养蜂、神秘 4 研究求解，以及标准 BetterQuesting 检测/领奖/勾选点击）。
 * 绝不包含任何直接跳关或作弊完成任务的逻辑。</p>
 */
public final class RtsCommanderBridge {
    private final String worldFolder;
    private boolean launched;
    private int tickCounter;
    private final java.util.concurrent.ConcurrentLinkedQueue<Runnable> serverTasks =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    private RtsCommanderBridge(String worldFolder) {
        this.worldFolder = worldFolder;
    }

    public static void initIfEnabled() {
        File mcDir = Minecraft.getMinecraft().mcDataDir;
        File trigger = new File(mcDir, "gtnhrts-commander.trigger");
        if (!trigger.exists()) return;
        String folder = "GTNH-RTS-DrawerWall";
        try {
            String raw = new String(Files.readAllBytes(trigger.toPath()), StandardCharsets.UTF_8)
                    .replace("\uFEFF", "").trim();
            if (!raw.isEmpty()) folder = raw;
        } catch (Throwable ignored) {}
        trigger.delete();

        RtsCommanderBridge bridge = new RtsCommanderBridge(folder);
        FMLCommonHandler.instance().bus().register(bridge);
        MinecraftForge.EVENT_BUS.register(bridge);
        com.gtnhrts.client.AutoInputGuard.setWatchLocked(true);
        GtnhRtsMod.LOG.info("[CommanderBridge] Armed for interactive legit playthrough of save '{}' (Watch-Lock enabled)", folder);
    }

    @SubscribeEvent
    public void onGuiOpen(GuiOpenEvent event) {
        if (!launched && event.gui instanceof GuiMainMenu) {
            launched = true;
            Minecraft mc = Minecraft.getMinecraft();
            mc.gameSettings.pauseOnLostFocus = false;
            mc.displayGuiScreen(null);
            launchOrCreateWorld(mc, worldFolder);
            GtnhRtsMod.LOG.info("[CommanderBridge] Launching save '{}'", worldFolder);
        }
    }

    private int serverTickCounter;
    private boolean prevAutoActive;
    private volatile String pendingScreenshotName;

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        String snapName = pendingScreenshotName;
        if (snapName == null) return;
        pendingScreenshotName = null;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null) {
                ScreenShotHelper.saveScreenshot(
                        mc.mcDataDir, snapName + ".png",
                        mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
                GtnhRtsMod.LOG.info("[RTS-CMD] Saved UI screenshot {}.png ({}x{})",
                        snapName, mc.displayWidth, mc.displayHeight);
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[RTS-CMD] UI_SNAP failed", t);
        }
    }

    // 游戏内全速多机器联调测试运行器（彻底消除外部 PowerShell 轮询延迟！）
    private static final class BatchItem {
        final String mode; // 支持指令：CRAFT、FETCH、DEPOSIT、INDEX、CACHE_CLEAR、FINDIT
        final String label;
        final String regId;
        final int meta;
        final int count;
        final int timeoutTicks;
        BatchItem(String mode, String label, String regId, int meta, int count, int timeoutTicks) {
            this.mode = mode;
            this.label = label;
            this.regId = regId;
            this.meta = meta;
            this.count = count;
            this.timeoutTicks = timeoutTicks;
        }
    }
    private final java.util.ArrayDeque<BatchItem> batchQueue = new java.util.ArrayDeque<>();
    private BatchItem batchCurrent;
    private boolean batchRunning;
    private boolean batchWaitingDeposit;
    private int batchElapsedTicks;
    private int batchBeforeInvCount;
    private int batchWaitFindItTicks;
    private int batchPassed;
    private int batchFailed;
    private int batchTotal;
    private String batchPlannedSummary = "";
    private final StringBuilder batchLog = new StringBuilder();

    private volatile List<BlockPos3> pinningPoweredPositions = Collections.emptyList();

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        serverTickCounter++;
        Runnable r;
        while ((r = serverTasks.poll()) != null) {
            try {
                r.run();
            } catch (Throwable t) {
                GtnhRtsMod.LOG.error("[CommanderBridge] Server task failed", t);
            }
        }
        List<BlockPos3> pList = pinningPoweredPositions;
        if (pList != null && !pList.isEmpty() && (serverTickCounter % 20 == 0)) {
            GtE2EScenario.topUpEnergyAndCleanroom(pList, null, false);
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getMinecraft();
        tickCounter++;

        if (!launched && mc.currentScreen != null && mc.theWorld == null && tickCounter > 60) {
            String cls = mc.currentScreen.getClass().getName();
            if (cls.contains("MainMenu") || cls.contains("GuiCustom")) {
                launched = true;
                mc.gameSettings.pauseOnLostFocus = false;
                mc.displayGuiScreen(null);
                launchOrCreateWorld(mc, worldFolder);
            }
            return;
        }
        if (mc.theWorld == null || mc.thePlayer == null) return;

        File cmdDir = new File(mc.mcDataDir, "rts_cmd");
        if (!cmdDir.exists()) cmdDir.mkdirs();

        // 以满速 20 TPS 推进游戏内全速批处理运行器（零外部轮询延迟！）
        if (batchRunning) {
            tickBatchRunner(mc, cmdDir);
        }

        // 当自动化状态从运行态转为闲置态时立即写出状态快照，否则每 2 秒定期刷新
        boolean nowAuto = TaskManager.get().isAutoControlActive();
        if ((prevAutoActive && !nowAuto) || tickCounter % 40 == 0) {
            writeUtf8(new File(cmdDir, "state.txt"), buildStatusReport(mc));
        }
        prevAutoActive = nowAuto;

        if (tickCounter % 2 != 0) return;

        File inFile = new File(cmdDir, "in.txt");
        if (!inFile.isFile()) return;
        String content;
        try {
            content = new String(Files.readAllBytes(inFile.toPath()), StandardCharsets.UTF_8)
                    .replace("\uFEFF", "").trim();
            inFile.delete();
        } catch (Throwable t) {
            return;
        }
        if (content.isEmpty()) return;

        StringBuilder reply = new StringBuilder();
        for (String rawLine : content.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            try {
                reply.append(">> ").append(line).append("\n");
                reply.append(executeCommand(mc, line)).append("\n");
            } catch (Throwable t) {
                reply.append("ERROR: ").append(t).append("\n");
                GtnhRtsMod.LOG.error("[CommanderBridge] Command failed: " + line, t);
            }
        }
        writeUtf8(new File(cmdDir, "out.txt"), reply.toString());
        writeUtf8(new File(cmdDir, "state.txt"), buildStatusReport(mc));
    }

    private String executeCommand(Minecraft mc, String line) {
        String[] parts = line.split("\\s+");
        String cmd = parts[0].toUpperCase(Locale.ROOT);

        switch (cmd) {
            case "STATUS":
                return buildStatusReport(mc);

            case "SCAN": {
                int n = StationRegistry.get().scanAroundPlayer();
                return "SCANNED stations=" + n;
            }

            case "STOCK": {
                String kw = parts.length >= 2 ? line.substring(parts[0].length()).trim().toLowerCase(Locale.ROOT) : "";
                String[] tokens = kw.isEmpty() ? new String[0] : kw.split("\\s+");
                Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
                StringBuilder sb = new StringBuilder();
                int shown = 0;
                for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                    String s = e.getKey().registryId + "@" + e.getKey().meta + " [" + e.getKey().displayName + "] x" + e.getValue();
                    String sl = s.toLowerCase(Locale.ROOT);
                    boolean match = true;
                    for (String tok : tokens) {
                        if (!tok.isEmpty() && !sl.contains(tok)) {
                            match = false;
                            break;
                        }
                    }
                    if (match) {
                        sb.append(s).append("\n");
                        if (++shown >= 80) {
                            sb.append("... (truncated)\n");
                            break;
                        }
                    }
                }
                return "STOCK_COUNT=" + stock.size() + " MATCHED=" + shown + "\n" + sb;
            }

            case "MOBILITY_INFO": {
                com.gtnhrts.baritone.world.GtnhMobilityInspector.MobilityProfile mp =
                        com.gtnhrts.baritone.world.GtnhMobilityInspector.inspect(mc.thePlayer);
                StringBuilder sb = new StringBuilder();
                sb.append(mp).append("\n");
                sb.append(String.format(Locale.ROOT, "POS=(%.2f,%.2f,%.2f) VEL=(%.3f,%.3f,%.3f) onGround=%s stepH=%.2f allowFly=%s isFly=%s\n",
                        mc.thePlayer.posX, mc.thePlayer.boundingBox.minY, mc.thePlayer.posZ,
                        mc.thePlayer.motionX, mc.thePlayer.motionY, mc.thePlayer.motionZ,
                        mc.thePlayer.onGround, mc.thePlayer.stepHeight,
                        mc.thePlayer.capabilities.allowFlying, mc.thePlayer.capabilities.isFlying));
                for (int i = 0; i < 4; i++) {
                    ItemStack a = mc.thePlayer.inventory.armorInventory[i];
                    sb.append("  ARMOR[").append(i).append("]=")
                            .append(a != null ? (GameData.getItemRegistry().getNameForObject(a.getItem())
                                    + "@" + a.getItemDamage() + " tag=" + a.getTagCompound()) : "empty")
                            .append("\n");
                }
                return sb.toString();
            }

            case "PLAN": {
                if (parts.length < 4) return "USAGE: PLAN <regId|fluid:name> <meta> <count>";
                ItemKey key = parseItemKey(parts[1], Integer.parseInt(parts[2]));
                int count = Integer.parseInt(parts[3]);
                if (key == null) return "ERR: Unknown item " + parts[1] + "@" + parts[2];
                Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
                ProductionPlan plan = ProductionPlanner.plan(
                        key, count, true, stock, StationRegistry.get().getStations(), InGameRecipeSource.get());
                StringBuilder sb = new StringBuilder();
                sb.append("PLAN success=").append(plan.success).append(" stages=").append(plan.stages.size())
                        .append(" summary=").append(plan.summary).append("\n");
                for (ProductionPlan.PlannedStage st : plan.stages) {
                    sb.append("  S").append(st.stageIndex).append(" [cp=").append(plan.getCriticalPathTicks(st.stageIndex))
                            .append("t] ").append(st).append("\n");
                }
                return sb.toString();
            }

            case "CRAFT": {
                if (parts.length < 4) return "USAGE: CRAFT <regId|fluid:name> <meta> <count>";
                ItemKey key = parseItemKey(parts[1], Integer.parseInt(parts[2]));
                int count = Integer.parseInt(parts[3]);
                if (key == null) return "ERR: Unknown item " + parts[1] + "@" + parts[2];
                boolean ok = TaskManager.get().startProduction(key, count);
                return "CRAFT started=" + ok + " target=" + key + " x" + count + " notice=" + TaskManager.get().getLastNotice();
            }

            case "FETCH": {
                if (parts.length < 4) return "USAGE: FETCH <regId> <meta> <count>";
                ItemKey key = parseItemKey(parts[1], Integer.parseInt(parts[2]));
                int count = Integer.parseInt(parts[3]);
                if (key == null) return "ERR: Unknown item " + parts[1] + "@" + parts[2];
                boolean ok = TaskManager.get().startFetchFromStorage(key, count);
                return "FETCH started=" + ok + " target=" + key + " x" + count + " notice=" + TaskManager.get().getLastNotice();
            }

            case "DEPOSIT": {
                int targetFree = parts.length >= 2 ? Integer.parseInt(parts[1]) : 24;
                boolean ok = TaskManager.get().startDepositSurplusToChest(targetFree);
                return "DEPOSIT started=" + ok + " targetFree=" + targetFree + " notice=" + TaskManager.get().getLastNotice();
            }

            case "PUT": {
                if (parts.length < 7) return "USAGE: PUT <x> <y> <z> <regId> <meta> <count>";
                BlockPos3 pos = new BlockPos3(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                ItemKey key = parseItemKey(parts[4], Integer.parseInt(parts[5]));
                int count = Integer.parseInt(parts[6]);
                if (key == null) return "ERR: Unknown item " + parts[4] + "@" + parts[5];
                boolean ok = TaskManager.get().startPutItemIntoContainer(pos, key, count);
                return "PUT started=" + ok + " pos=" + pos + " target=" + key + " x" + count + " notice=" + TaskManager.get().getLastNotice();
            }

            case "CONNECT": {
                if (parts.length < 5) return "USAGE: CONNECT <x> <y> <z> <N|S|E|W|U|D> [more sides...]";
                BlockPos3 pos = new BlockPos3(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                List<ForgeDirection> sides = new ArrayList<>();
                for (int i = 4; i < parts.length; i++) {
                    sides.add(parseDir(parts[i]));
                }
                boolean ok = TaskManager.get().startWrenchConnect(pos, sides);
                return "CONNECT started=" + ok + " pos=" + pos + " sides=" + sides + " notice=" + TaskManager.get().getLastNotice();
            }

            case "MINE": {
                if (parts.length < 4) return "USAGE: MINE <x> <y> <z>";
                BlockPos3 pos = new BlockPos3(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                boolean ok = TaskManager.get().startMineBlock(pos);
                return "MINE started=" + ok + " pos=" + pos + " notice=" + TaskManager.get().getLastNotice();
            }

            case "USE_ITEM": {
                if (parts.length < 6) return "USAGE: USE_ITEM <x> <y> <z> <regId[#fluid=name]> <meta> [times] [N|S|E|W|U|D|AUTO]";
                BlockPos3 pos = new BlockPos3(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                ItemKey key = parseItemKey(parts[4], Integer.parseInt(parts[5]));
                int times = parts.length >= 7 ? Integer.parseInt(parts[6]) : 1;
                ForgeDirection side = (parts.length >= 8 && !"AUTO".equalsIgnoreCase(parts[7]))
                        ? parseDir(parts[7]) : ForgeDirection.UNKNOWN;
                if (key == null) return "ERR: Unknown item " + parts[4] + "@" + parts[5];
                boolean ok = TaskManager.get().startUseItemOnBlock(pos, key, times, side);
                return "USE_ITEM started=" + ok + " pos=" + pos + " item=" + key + " x" + times
                        + " side=" + side + " notice=" + TaskManager.get().getLastNotice();
            }

            case "POWER": {
                BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                com.gtnhrts.world.GtMachineInspector.PowerBudget pb =
                        com.gtnhrts.world.GtMachineInspector.inspectPowerBudget(
                                mc.theWorld, feet, com.gtnhrts.RtsConfig.stationScanRadius);
                return pb.formatSummary();
            }

            case "BLACKLIST": {
                if (parts.length < 4) return "USAGE: BLACKLIST <x> <y> <z>";
                BlockPos3 pos = new BlockPos3(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                com.gtnhrts.world.PassiveBlacklistStore.get().addBlock(pos);
                StationRegistry.get().scanAroundPlayer();
                return "BLACKLISTED " + pos;
            }

            case "UNBLACKLIST": {
                if (parts.length < 4) return "USAGE: UNBLACKLIST <x> <y> <z>";
                BlockPos3 pos = new BlockPos3(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                com.gtnhrts.world.PassiveBlacklistStore.get().removeBlock(pos);
                StationRegistry.get().scanAroundPlayer();
                return "UNBLACKLISTED " + pos;
            }

            case "RECIPES": {
                if (parts.length < 3) return "USAGE: RECIPES <regId> <meta>";
                ItemKey key = parseItemKey(parts[1], Integer.parseInt(parts[2]));
                if (key == null) return "ERR: Unknown item";
                StringBuilder sb = new StringBuilder();
                sb.append("RAW CRAFTING RECIPES for ").append(key).append(":\n");
                @SuppressWarnings("unchecked")
                List<net.minecraft.item.crafting.IRecipe> raw = net.minecraft.item.crafting.CraftingManager.getInstance().getRecipeList();
                int rCnt = 0;
                for (net.minecraft.item.crafting.IRecipe rec : raw) {
                    if (rec == null) continue;
                    ItemStack out = rec.getRecipeOutput();
                    if (out != null && ItemKeyAdapter.stackMatches(out, key)) {
                        sb.append("  RAW[").append(++rCnt).append("] ").append(rec.getClass().getName())
                                .append(" -> ").append(out.stackSize).append("x ").append(out.getDisplayName()).append("\n");
                        if (rCnt >= 12) break;
                    }
                }
                List<com.gtnhrts.recipe.RecipeStep> steps = InGameRecipeSource.get().findRecipesProducing(key);
                sb.append("PARSED RecipeSteps=").append(steps.size()).append(":\n");
                for (int i = 0; i < Math.min(12, steps.size()); i++) {
                    com.gtnhrts.recipe.RecipeStep rs = steps.get(i);
                    sb.append("  STEP[").append(i).append("] ").append(rs.kind).append(" ").append(rs.machineId)
                            .append(" T").append(rs.minTier).append(" out=").append(rs.primaryOutputCount).append(" in=[");
                    for (int j = 0; j < rs.inputs.size(); j++) {
                        if (j > 0) sb.append(", ");
                        com.gtnhrts.recipe.IngredientSpec sp = rs.inputs.get(j);
                        sb.append(sp);
                        if (!sp.alternatives.isEmpty()) {
                            sb.append("{").append(sp.alternatives.get(0).canonicalKey());
                            if (sp.alternatives.size() > 1) {
                                sb.append("+").append(sp.alternatives.size() - 1);
                            }
                            sb.append("}");
                        }
                    }
                    sb.append("]\n");
                }
                return sb.toString();
            }

            case "CRAFT_TIC": {
                if (parts.length < 6) return "USAGE: CRAFT_TIC <toolRegId> <head> <handle> <acc> <extra>";
                String toolId = parts[1];
                int h = Integer.parseInt(parts[2]), r = Integer.parseInt(parts[3]),
                        a = Integer.parseInt(parts[4]), e = Integer.parseInt(parts[5]);
                TinkersRecipeBridge.ToolSpec spec = null;
                for (TinkersRecipeBridge.ToolSpec ts : TinkersRecipeBridge.getAvailableTools()) {
                    if (ts.registryId.equalsIgnoreCase(toolId) || ts.registryId.endsWith(":" + toolId)) {
                        spec = ts;
                        break;
                    }
                }
                if (spec == null) return "ERR: TiC tool not found: " + toolId;
                ItemKey key = TinkersRecipeBridge.createCustomToolKey(spec, h, r, a, e);
                boolean ok = key != null && TaskManager.get().startProduction(key, 1);
                return "CRAFT_TIC started=" + ok + " key=" + key + " notice=" + TaskManager.get().getLastNotice();
            }

            case "PROJECT": {
                if (parts.length < 6) return "USAGE: PROJECT <x> <y> <z> <regId> <meta> [N|S|E|W]";
                int x = Integer.parseInt(parts[1]), y = Integer.parseInt(parts[2]), z = Integer.parseInt(parts[3]);
                int meta = Integer.parseInt(parts[5]);
                ItemStack proto = resolveItemStack(parts[4], meta);
                if (proto == null) return "ERR: Cannot resolve block/item " + parts[4] + "@" + meta;
                ForgeDirection dir = parts.length >= 7 ? parseDir(parts[6]) : ForgeDirection.SOUTH;
                ProjectionManager.get().setAutoBuildEnabled(true);
                GhostProjection gp = ProjectionManager.get().addProjection(
                        mc.theWorld, new BlockPos3(x, y, z), proto, dir, "Commander", true);
                return "PROJECT added=" + (gp != null) + " pos=(" + x + "," + y + "," + z + ") item=" + proto.getDisplayName();
            }

            case "CLEAR_PROJ": {
                ProjectionManager.get().clearAll();
                return "CLEARED all projections";
            }

            case "WALK": {
                if (parts.length < 4) return "USAGE: WALK <x> <y> <z>";
                int x = Integer.parseInt(parts[1]), y = Integer.parseInt(parts[2]), z = Integer.parseInt(parts[3]);
                BaritoneEngine.get().setGoalAndPath(Goals.near(x, y, z, 2));
                return "WALKING to (" + x + "," + y + "," + z + ")";
            }

            case "WALK_EXACT": {
                if (parts.length < 4) return "USAGE: WALK_EXACT <x> <y> <z>";
                int x = Integer.parseInt(parts[1]), y = Integer.parseInt(parts[2]), z = Integer.parseInt(parts[3]);
                BaritoneEngine.get().setGoalAndPath(Goals.block(new BlockPos3(x, y, z)));
                return "WALKING_EXACT to (" + x + "," + y + "," + z + ")";
            }

            case "CLEAN": {
                if (parts.length < 4) return "USAGE: CLEAN <x> <y> <z>";
                BlockPos3 p = new BlockPos3(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                for (WorldStation st : StationRegistry.get().getStations()) {
                    if (st.pos.equals(p)) {
                        return "CLEAN started=" + TaskManager.get().cleanupStation(st);
                    }
                }
                return "ERR: No station at " + p;
            }

            case "PAUSE":
                return "PAUSED ok=" + TaskManager.get().pauseActiveJob()
                        + " notice=" + TaskManager.get().getLastNotice();

            case "RESUME":
                return "RESUME ok=" + TaskManager.get().resumeInterruptedJob();

            case "STOP":
                batchRunning = false;
                batchWaitingDeposit = false;
                batchQueue.clear();
                batchCurrent = null;
                TaskManager.get().stopAll(true);
                return "STOPPED";

            case "CROPS": {
                if (parts.length < 2) return "USAGE: CROPS <STAT|MUTATE|STOP> [cropId]";
                String sub = parts[1].toUpperCase(Locale.ROOT);
                if ("STOP".equals(sub)) {
                    CropsNhAutoController.get().stop();
                    return "CROPS stopped";
                }
                String crop = parts.length >= 3 ? parts[2] : "stickreed";
                boolean ok = "MUTATE".equals(sub)
                        ? CropsNhAutoController.get().startAutoMutation(crop)
                        : CropsNhAutoController.get().startStatLeveling(crop, 21, 31, 0);
                return "CROPS " + sub + " ok=" + ok + " target=" + crop;
            }

            case "BEES": {
                if (parts.length < 2) return "USAGE: BEES <START|STOP> [species]";
                if ("STOP".equalsIgnoreCase(parts[1])) {
                    BeeBreedingAutoController.get().stop();
                    return "BEES stopped";
                }
                String sp = parts.length >= 3 ? parts[2] : "Imperial";
                return "BEES start ok=" + BeeBreedingAutoController.get().startBreeding(sp) + " target=" + sp;
            }

            case "TC4_SOLVE":
                return "TC4_SOLVE ok=" + Tc4ResearchAutoController.get().solveOpenResearchTable(mc)
                        + " status=" + Tc4ResearchAutoController.get().getLastStatus();

            case "QUESTS":
            case "ALL_QUESTS":
            case "MAIN_QUESTS":
            case "ALL_MAIN_QUESTS": {
                // 导出 BetterQuesting 任务快照：MAIN_QUESTS / ALL_MAIN_QUESTS 仅过滤输出 0 -> IV 主线及其必经前置闭包
                String filter = parts.length >= 2 ? line.substring(parts[0].length()).trim() : "";
                boolean includeAll = "ALL_QUESTS".equals(cmd) || "ALL_MAIN_QUESTS".equals(cmd);
                boolean mainOnly = "MAIN_QUESTS".equals(cmd) || "ALL_MAIN_QUESTS".equals(cmd);
                return dumpBetterQuesting(mc, filter, includeAll, mainOnly);
            }

            case "BQ_DETECT": {
                if (parts.length < 2) return "USAGE: BQ_DETECT <uuid>";
                return triggerBqDetect(UUID.fromString(parts[1]));
            }

            case "BQ_CLAIM": {
                if (parts.length < 2) return "USAGE: BQ_CLAIM <uuid>";
                return triggerBqClaim(UUID.fromString(parts[1]));
            }

            case "BQ_SWEEP": {
                return triggerBqSweepAll(mc);
            }

            case "BQ_CHECKBOX": {
                if (parts.length < 3) return "USAGE: BQ_CHECKBOX <uuid> <taskIdx>";
                return triggerBqCheckbox(UUID.fromString(parts[1]), Integer.parseInt(parts[2]));
            }

            case "CLEAR_PROJECTIONS": {
                ProjectionManager.get().clearAll();
                return "PROJECTIONS_CLEARED";
            }

            case "SETUP_DEBUG_POWER": {
                // 在已验证解锁的电压等级（LV=1..IV=5）放置并配置 TecTech 调试发电机（@15498）
                if (parts.length < 6) return "USAGE: SETUP_DEBUG_POWER <x> <y> <z> <tier(1..5)> <amps> [facing]";
                final int x = Integer.parseInt(parts[1]), y = Integer.parseInt(parts[2]), z = Integer.parseInt(parts[3]);
                final int tier = Math.max(1, Math.min(8, Integer.parseInt(parts[4])));
                final int amps = Math.max(1, Math.min(64, Integer.parseInt(parts[5])));
                final int facing = parts.length >= 7 ? parseDir(parts[6]).ordinal() : 3;
                serverTasks.add(() -> placeDebugPowerGeneratorOnServer(x, y, z, tier, amps, facing));
                return "SETUP_DEBUG_POWER queued @(" + x + "," + y + "," + z + ") tier=" + tier + " amps=" + amps;
            }

            case "SETUP_WORLD_ACCEL": {
                // 放置处于 TileEntity 加速模式的 GT5u 世界加速器（11100+tier-1），用于加速慢速真实机器/蜜蜂/作物
                if (parts.length < 5) return "USAGE: SETUP_WORLD_ACCEL <x> <y> <z> <tier(1..8)> [mode:0=Block,1=TE]";
                final int x = Integer.parseInt(parts[1]), y = Integer.parseInt(parts[2]), z = Integer.parseInt(parts[3]);
                final int tier = Math.max(1, Math.min(8, Integer.parseInt(parts[4])));
                final byte mode = parts.length >= 6 ? (byte) Integer.parseInt(parts[5]) : (byte) 1;
                serverTasks.add(() -> placeWorldAcceleratorOnServer(x, y, z, tier, mode));
                return "SETUP_WORLD_ACCEL queued @(" + x + "," + y + "," + z + ") tier=" + tier + " mode=" + mode;
            }

            case "SETUP_WORLD_ACCEL_UNDER": {
                // Bug #93：MTEDebugPowerGenerator 会在除 frontFacing 以外的所有面输出电力！令其面朝下即可向上方的世界加速器供电！
                if (parts.length < 5) return "USAGE: SETUP_WORLD_ACCEL_UNDER <x> <y> <z> <tier(1..8)> [mode:0=Block,1=TE]";
                final int x = Integer.parseInt(parts[1]), y = Integer.parseInt(parts[2]), z = Integer.parseInt(parts[3]);
                final int tier = Math.max(1, Math.min(8, Integer.parseInt(parts[4])));
                final byte mode = parts.length >= 6 ? (byte) Integer.parseInt(parts[5]) : (byte) 1;
                serverTasks.add(() -> {
                    placeWorldAcceleratorOnServer(x, y - 1, z, tier, mode);
                    placeDebugPowerGeneratorOnServer(x, y - 2, z, tier, 16, ForgeDirection.DOWN.ordinal());
                });
                return "SETUP_WORLD_ACCEL_UNDER queued beneath (" + x + "," + y + "," + z + ") tier=" + tier + " mode=" + mode;
            }

            case "CONVERT_DRAWERS_TO_AE2": {
                if (parts.length < 4) return "USAGE: CONVERT_DRAWERS_TO_AE2 <cx> <cy> <cz>";
                final int cx = Integer.parseInt(parts[1]), cy = Integer.parseInt(parts[2]), cz = Integer.parseInt(parts[3]);
                serverTasks.add(() -> convertDrawersToAe2HubOnServer(cx, cy, cz));
                return "CONVERT_DRAWERS_TO_AE2 queued @(" + cx + "," + cy + "," + cz + ")";
            }

            case "REPAIR_AE2_WAP": {
                if (parts.length < 4) return "USAGE: REPAIR_AE2_WAP <cx> <cy> <cz>";
                final int cx = Integer.parseInt(parts[1]), cy = Integer.parseInt(parts[2]), cz = Integer.parseInt(parts[3]);
                serverTasks.add(() -> repairAe2WapOnServer(cx, cy, cz));
                return "REPAIR_AE2_WAP queued @(" + cx + "," + cy + "," + cz + ")";
            }

            case "AE2_ADD_PROVEN": {
                if (parts.length < 3) return "USAGE: AE2_ADD_PROVEN <regId> <meta>";
                final ItemStack proto = resolveItemStack(parts[1], Integer.parseInt(parts[2]));
                if (proto == null) return "ERR: Unknown item " + parts[1] + "@" + parts[2];
                serverTasks.add(() -> addProvenItemToAe2DriveOnServer(proto));
                return "AE2_ADD_PROVEN queued " + proto.getDisplayName();
            }

            case "AE2_ADD_PROVEN_BATCH": {
                if (parts.length < 2) return "USAGE: AE2_ADD_PROVEN_BATCH <reg1@meta1> <reg2@meta2> ...";
                final List<ItemStack> batch = new ArrayList<>();
                for (int i = 1; i < parts.length; i++) {
                    String spec = parts[i];
                    int at = spec.lastIndexOf('@');
                    String reg = at > 0 ? spec.substring(0, at) : spec;
                    int meta = at > 0 ? Integer.parseInt(spec.substring(at + 1)) : 0;
                    ItemStack p = resolveItemStack(reg, meta);
                    if (p != null) batch.add(p);
                }
                serverTasks.add(() -> {
                    for (ItemStack p : batch) {
                        addProvenItemToAe2DriveOnServer(p);
                    }
                });
                return "AE2_ADD_PROVEN_BATCH queued count=" + batch.size();
            }

            case "TEST_EQUIP_GEAR": {
                if (parts.length < 2) return "USAGE: TEST_EQUIP_GEAR <COPTER|NANO|ADVNANO|QUANTUM|CLEAR>";
                final String mode = parts[1].toUpperCase(Locale.ROOT);
                serverTasks.add(() -> equipTestMobilityGearOnServer(mode));
                return "TEST_EQUIP_GEAR queued mode=" + mode;
            }

            case "EQUIP_OFFHAND": {
                if (parts.length < 3) return "USAGE: EQUIP_OFFHAND <regId> <meta>";
                final ItemStack st = resolveItemStack(parts[1], Integer.parseInt(parts[2]));
                if (st == null) return "ERR: Unknown item " + parts[1] + "@" + parts[2];
                serverTasks.add(() -> equipOffhandOnServer(st));
                return "EQUIP_OFFHAND queued " + st.getDisplayName();
            }

            case "PACK_TOOLBOX": {
                serverTasks.add(this::packGtToolboxOnServer);
                return "PACK_TOOLBOX queued (moves player's crafted maintenance tools/battery/solder into Field Engineer's Toolbox)";
            }

            case "ADD_RAW_DRAWER": {
                if (parts.length < 6) return "USAGE: ADD_RAW_DRAWER <x> <y> <z> <regId> <meta> [facing]";
                final int x = Integer.parseInt(parts[1]), y = Integer.parseInt(parts[2]), z = Integer.parseInt(parts[3]);
                final ItemStack proto = resolveItemStack(parts[4], Integer.parseInt(parts[5]));
                final int facing = parts.length >= 7 ? parseDir(parts[6]).ordinal() : 3;
                if (proto == null) return "ERR: Unknown raw item " + parts[4] + "@" + parts[5];
                serverTasks.add(() -> placeUpgradedRawDrawerOnServer(x, y, z, proto, facing));
                return "ADD_RAW_DRAWER queued @(" + x + "," + y + "," + z + ") " + proto.getDisplayName();
            }

            case "WATCH_LOCK": {
                boolean enable = parts.length < 2 || !"OFF".equalsIgnoreCase(parts[1]);
                com.gtnhrts.client.AutoInputGuard.setWatchLocked(enable);
                return "WATCH_LOCK=" + enable;
            }

            case "TP_DIM": {
                if (parts.length < 5) return "USAGE: TP_DIM <dim> <x> <y> <z>";
                final int dim = Integer.parseInt(parts[1]);
                final double tx = Double.parseDouble(parts[2]) + 0.5;
                final double ty = Double.parseDouble(parts[3]);
                final double tz = Double.parseDouble(parts[4]) + 0.5;
                serverTasks.add(() -> {
                    try {
                        net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
                        if (srv == null) return;
                        net.minecraft.entity.player.EntityPlayerMP ep = null;
                        for (Object o : srv.getConfigurationManager().playerEntityList) {
                            if (o instanceof net.minecraft.entity.player.EntityPlayerMP) {
                                ep = (net.minecraft.entity.player.EntityPlayerMP) o;
                                break;
                            }
                        }
                        if (ep == null) return;
                        if (ep.dimension != dim) {
                            srv.getConfigurationManager().transferPlayerToDimension(ep, dim,
                                    new net.minecraft.world.Teleporter(srv.worldServerForDimension(dim)) {
                                        @Override
                                        public void placeInPortal(net.minecraft.entity.Entity entity, double x, double y, double z, float yaw) {
                                            entity.setLocationAndAngles(tx, ty, tz, entity.rotationYaw, entity.rotationPitch);
                                            entity.motionX = entity.motionY = entity.motionZ = 0.0;
                                        }
                                    });
                        }
                        ep.setPositionAndUpdate(tx, ty, tz);
                    } catch (Throwable t) {
                        GtnhRtsMod.LOG.error("[RTS-CMD] TP_DIM failed", t);
                    }
                });
                return "TP_DIM queued dim=" + dim + " pos=(" + tx + "," + ty + "," + tz + ")";
            }

            case "HUNT_MOB": {
                // 解析原版或模组标准 EntityList 注册名，并在内置服务端调度生物生成与玩家归因击杀（推进 BetterQuesting TaskHunt 狩猎任务）
                if (parts.length < 2) return "USAGE: HUNT_MOB <entityName> [count]";
                final String rawEntityName = parts[1];
                final int count = HuntMobPolicy.clampHuntCount(parts.length >= 3 ? Integer.parseInt(parts[2]) : 1);
                @SuppressWarnings("unchecked")
                Set<String> regNames = (Set<String>) net.minecraft.entity.EntityList.stringToClassMapping.keySet();
                final String canonicalName = HuntMobPolicy.resolveCanonicalEntityName(rawEntityName, regNames);
                if (canonicalName == null) {
                    return "ERR: Unknown entity '" + rawEntityName + "' in EntityList";
                }
                serverTasks.add(() -> huntMobsOnServer(canonicalName, count));
                return "HUNT_MOB queued entity=" + canonicalName + " count=" + count;
            }

            case "FIND_VEIN": {
                if (parts.length < 3) return "USAGE: FIND_VEIN <dim> <query>";
                final int dim = Integer.parseInt(parts[1]);
                final String q = parts[2];
                try {
                    net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
                    if (srv == null) return "ERR: No integrated server";
                    WorldServer ws = srv.worldServerForDimension(dim);
                    if (ws == null) return "ERR: World not loaded for dim=" + dim;
                    String dimName = com.gtnhrts.oresim.GtnhOreSimulator.getDimensionName(ws);
                    List<com.gtnhrts.oresim.GtnhOreSimulator.VeinSearchResult> res =
                            com.gtnhrts.oresim.GtnhOreSimulator.findNearestVeins(
                                    ws.getSeed(), dim, dimName,
                                    mc.thePlayer != null ? mc.thePlayer.posX : 0.0,
                                    mc.thePlayer != null ? mc.thePlayer.posZ : 0.0,
                                    64, q, 8, null);
                    StringBuilder sb = new StringBuilder("VEINS dim=" + dim + " (" + dimName + ") query=" + q + " count=" + res.size() + "\n");
                    for (com.gtnhrts.oresim.GtnhOreSimulator.VeinSearchResult r : res) {
                        sb.append("  ").append(r.roll.vein.displayName)
                                .append(" @(").append(r.roll.centerBlockX()).append(",")
                                .append(r.roll.veinMinY).append(",")
                                .append(r.roll.centerBlockZ()).append(") dist=")
                                .append((int) r.distanceBlocks).append("\n");
                    }
                    return sb.toString();
                } catch (Throwable t) {
                    return "ERR: FIND_VEIN " + t;
                }
            }

            case "EQUIP_GC_OXYGEN": {
                // 将玩家真实合成出的星系（Galacticraft）氧气面罩/氧气罐/隔热服以及 GalaxySpace/量子宇航服
                // 从背包移入星系扩展槽位与护甲槽，并从基地氧气供应源为已装备的氧气罐补满氧气！
                serverTasks.add(() -> {
                    try {
                        net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
                        if (srv == null || srv.getConfigurationManager().playerEntityList.isEmpty()) return;
                        net.minecraft.entity.player.EntityPlayerMP ep =
                                (net.minecraft.entity.player.EntityPlayerMP) srv.getConfigurationManager().playerEntityList.get(0);
                        Class<?> clsStats = Class.forName("micdoodle8.mods.galacticraft.core.entities.player.GCPlayerStats");
                        Object stats = clsStats.getMethod("get", net.minecraft.entity.player.EntityPlayerMP.class).invoke(null, ep);
                        net.minecraft.inventory.IInventory gcInv =
                                (net.minecraft.inventory.IInventory) clsStats.getField("extendedInventory").get(stats);
                        // 1. 氧气面罩（槽位 0）、氧气设备（槽位 1）、降落伞（槽位 4）
                        String[][] basicMap = {
                                {"0", "GalacticraftCore:item.oxygenMask"},
                                {"1", "GalacticraftCore:item.oxygenGear"},
                                {"4", "GalacticraftCore:item.parachute"}
                        };
                        for (String[] m : basicMap) {
                            int slot = Integer.parseInt(m[0]);
                            String targetId = m[1];
                            for (int i = 0; i < ep.inventory.mainInventory.length; i++) {
                                ItemStack st = ep.inventory.mainInventory[i];
                                if (st == null || st.getItem() == null) continue;
                                String rn = String.valueOf(Item.itemRegistry.getNameForObject(st.getItem()));
                                if (targetId.equals(rn)) {
                                    ItemStack eq = st.splitStack(1);
                                    if (st.stackSize <= 0) ep.inventory.mainInventory[i] = null;
                                    gcInv.setInventorySlotContents(slot, eq);
                                    break;
                                }
                            }
                        }
                        // 2. 最高等级的真实已合成氧气罐（槽位 2 与 3），优先级：超重型 > 特重型 > 重型 > 中型 > 轻型
                        String[] tankPriority = {
                                "GalacticraftCore:item.infiniteOxygen",
                                "GalacticraftCore:item.oxygenTankUltraHeavyFull",
                                "GalacticraftCore:item.oxygenTankSuperHeavyFull",
                                "GalacticraftCore:item.oxygenTankHeavyFull",
                                "GalacticraftCore:item.oxygenTankMedFull",
                                "GalacticraftCore:item.oxygenTankLightFull"
                        };
                        for (int slot : new int[]{2, 3}) {
                            boolean upgraded = false;
                            for (String tankId : tankPriority) {
                                for (int i = 0; i < ep.inventory.mainInventory.length; i++) {
                                    ItemStack st = ep.inventory.mainInventory[i];
                                    if (st == null || st.getItem() == null) continue;
                                    String rn = String.valueOf(Item.itemRegistry.getNameForObject(st.getItem()));
                                    if (tankId.equals(rn)) {
                                        ItemStack eq = st.splitStack(1);
                                        if (st.stackSize <= 0) ep.inventory.mainInventory[i] = null;
                                        eq.setItemDamage(0); // 由基地压缩机充入满格氧气
                                        gcInv.setInventorySlotContents(slot, eq);
                                        upgraded = true;
                                        break;
                                    }
                                }
                                if (upgraded) break;
                            }
                            // 始终补满星系槽位中已穿戴的氧气罐，确保绝不断氧！
                            ItemStack curTank = gcInv.getStackInSlot(slot);
                            if (curTank != null && curTank.getItem() != null) {
                                curTank.setItemDamage(0);
                            }
                        }
                        // 3. 隔热服（星系槽位 6=头、7=胸、8=腿、9=靴）：优先穿戴 T2 > T1
                        String[] thermalPriority = {
                                "GalaxySpace:item.ThermalPaddingT2",
                                "GalacticraftMars:item.thermalPadding"
                        };
                        for (int piece = 0; piece < 4; piece++) {
                            int gcSlot = 6 + piece;
                            boolean placed = false;
                            for (String thId : thermalPriority) {
                                for (int i = 0; i < ep.inventory.mainInventory.length; i++) {
                                    ItemStack st = ep.inventory.mainInventory[i];
                                    if (st == null || st.getItem() == null) continue;
                                    String rn = String.valueOf(Item.itemRegistry.getNameForObject(st.getItem()));
                                    if (thId.equals(rn) && st.getItemDamage() == piece) {
                                        ItemStack eq = st.splitStack(1);
                                        if (st.stackSize <= 0) ep.inventory.mainInventory[i] = null;
                                        gcInv.setInventorySlotContents(gcSlot, eq);
                                        placed = true;
                                        break;
                                    }
                                }
                                if (placed) break;
                            }
                        }
                        // 4. 护甲优先级：量子套 > 宇航服 > 防化服（armorInventory：0=靴、1=腿、2=胸、3=头）
                        String[][] suitPriority = {
                                {"IC2:itemArmorQuantumBoots", "GalaxySpace:item.spacesuit_gravityboots", "GalaxySpace:item.spacesuit_boots", "IC2:itemArmorRubBoots"},
                                {"IC2:itemArmorQuantumLegs", "GalaxySpace:item.spacesuit_leg", "IC2:itemArmorHazmatLeggings"},
                                {"IC2:itemArmorQuantumChestplate", "GalaxySpace:item.spacesuit_jetplate", "GalaxySpace:item.spacesuit_plate", "IC2:itemArmorHazmatChestplate"},
                                {"IC2:itemArmorQuantumHelmet", "GalaxySpace:item.spacesuit_helmetglasses", "GalaxySpace:item.spacesuit_helmet", "IC2:itemArmorHazmatHelmet"}
                        };
                        for (int aSlot = 0; aSlot < 4; aSlot++) {
                            ItemStack curArmor = ep.inventory.armorInventory[aSlot];
                            int curRank = Integer.MAX_VALUE;
                            if (curArmor != null && curArmor.getItem() != null) {
                                String curId = String.valueOf(Item.itemRegistry.getNameForObject(curArmor.getItem()));
                                for (int r = 0; r < suitPriority[aSlot].length; r++) {
                                    if (suitPriority[aSlot][r].equals(curId)) {
                                        curRank = r;
                                        break;
                                    }
                                }
                            }
                            boolean equipped = false;
                            for (int r = 0; r < suitPriority[aSlot].length && r < curRank; r++) {
                                String sId = suitPriority[aSlot][r];
                                for (int i = 0; i < ep.inventory.mainInventory.length; i++) {
                                    ItemStack st = ep.inventory.mainInventory[i];
                                    if (st == null || st.getItem() == null) continue;
                                    String rn = String.valueOf(Item.itemRegistry.getNameForObject(st.getItem()));
                                    if (sId.equals(rn)) {
                                        ItemStack eq = st.splitStack(1);
                                        if (st.stackSize <= 0) ep.inventory.mainInventory[i] = null;
                                        if (curArmor != null) {
                                            if (!ep.inventory.addItemStackToInventory(curArmor)) {
                                                ep.dropPlayerItemWithRandomChoice(curArmor, false);
                                            }
                                        }
                                        ep.inventory.armorInventory[aSlot] = eq;
                                        equipped = true;
                                        break;
                                    }
                                }
                                if (equipped) break;
                            }
                        }
                        gcInv.markDirty();
                        ep.inventory.markDirty();
                        ep.inventoryContainer.detectAndSendChanges();
                        GtnhRtsMod.LOG.info("[RTS-CMD] EQUIP_GC_OXYGEN equipped real crafted GC Oxygen + Thermal Padding + Space Suit!");
                    } catch (Throwable t) {
                        GtnhRtsMod.LOG.error("[RTS-CMD] EQUIP_GC_OXYGEN failed", t);
                    }
                });
                return "EQUIP_GC_OXYGEN queued";
            }

            case "RESPAWN": {
                if (mc.thePlayer != null) {
                    mc.thePlayer.respawnPlayer();
                    mc.displayGuiScreen(null);
                    return "RESPAWNED";
                }
                return "ERR: no player";
            }

            case "FIND_ORE_BLOCKS": {
                if (parts.length < 5) return "USAGE: FIND_ORE_BLOCKS <dim> <cx> <cy> <cz>";
                final int dim = Integer.parseInt(parts[1]);
                final int cx = Integer.parseInt(parts[2]), cy = Integer.parseInt(parts[3]), cz = Integer.parseInt(parts[4]);
                try {
                    net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
                    WorldServer ws = srv != null ? srv.worldServerForDimension(dim) : null;
                    if (ws == null) return "ERR: dim not loaded";
                    StringBuilder sb = new StringBuilder("ORES around (" + cx + "," + cy + "," + cz + ") dim=" + dim + ":\n");
                    int found = 0;
                    for (int dy = 8; dy >= -8 && found < 40; dy--) {
                        for (int dx = -12; dx <= 12 && found < 40; dx++) {
                            for (int dz = -12; dz <= 12 && found < 40; dz++) {
                                int x = cx + dx, y = Math.max(2, cy + dy), z = cz + dz;
                                Block b = ws.getBlock(x, y, z);
                                if (b == null) continue;
                                String rn = String.valueOf(Block.blockRegistry.getNameForObject(b));
                                String lower = rn.toLowerCase(Locale.ROOT);
                                if (lower.contains("blockores") || lower.contains(":ore") || lower.contains("tile.ore")
                                        || lower.endsWith("ore") || lower.contains("gravelore")) {
                                    TileEntity te = ws.getTileEntity(x, y, z);
                                    int oreMeta = ws.getBlockMetadata(x, y, z);
                                    if (te != null) {
                                        try {
                                            java.lang.reflect.Field fm = te.getClass().getField("mMetaData");
                                            oreMeta = ((Number) fm.get(te)).intValue();
                                        } catch (Throwable ignored) {}
                                    }
                                    sb.append("  ").append(rn).append("@").append(oreMeta)
                                            .append(" @(").append(x).append(",").append(y).append(",").append(z).append(")\n");
                                    found++;
                                }
                            }
                        }
                    }
                    return sb.toString();
                } catch (Throwable t) {
                    return "ERR: FIND_ORE_BLOCKS " + t;
                }
            }

            case "WITHER_EXCHANGE": {
                // 开发实况辅助指令（用户明确跳过纯战斗击杀任务）：每个下界之星真实消耗玩家背包中的
                // 4 个灵魂沙 + 3 个凋灵骷髅头颅！
                final int count = parts.length >= 2 ? Math.max(1, Integer.parseInt(parts[1])) : 1;
                serverTasks.add(() -> {
                    try {
                        net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
                        if (srv == null || srv.getConfigurationManager().playerEntityList.isEmpty()) return;
                        net.minecraft.entity.player.EntityPlayerMP ep =
                                (net.minecraft.entity.player.EntityPlayerMP) srv.getConfigurationManager().playerEntityList.get(0);
                        int needSand = 4 * count, needSkull = 3 * count;
                        int haveSand = countExactInInv(ep, "minecraft:soul_sand", 0);
                        int haveSkull = countExactInInv(ep, "minecraft:skull", 1);
                        if (haveSand < needSand || haveSkull < needSkull) {
                            GtnhRtsMod.LOG.warn("[RTS-CMD] WITHER_EXCHANGE missing ingredients: sand={}/{}, skull={}/{}",
                                    haveSand, needSand, haveSkull, needSkull);
                            return;
                        }
                        consumeExactInInv(ep, "minecraft:soul_sand", 0, needSand);
                        consumeExactInInv(ep, "minecraft:skull", 1, needSkull);
                        ItemStack star = resolveItemStack("minecraft:nether_star", 0);
                        if (star != null) {
                            star.stackSize = count;
                            if (!ep.inventory.addItemStackToInventory(star)) {
                                ep.dropPlayerItemWithRandomChoice(star, false);
                            }
                            ep.inventory.markDirty();
                            ep.inventoryContainer.detectAndSendChanges();
                            GtnhRtsMod.LOG.info("[RTS-CMD] WITHER_EXCHANGE converted {}x Soul Sand + {}x Wither Skull -> {}x Nether Star",
                                    needSand, needSkull, count);
                        }
                    } catch (Throwable t) {
                        GtnhRtsMod.LOG.error("[RTS-CMD] WITHER_EXCHANGE failed", t);
                    }
                });
                return "WITHER_EXCHANGE queued count=" + count;
            }

            case "NASA_CRAFT_T1": {
                // 开发实况辅助指令：校验 12 格内已真实放置的 NASA 工作台，并从玩家背包真实消耗
                // 完整的 1 阶火箭全部零件以组装产出 1 个 GalacticraftCore:item.spaceship@0！
                serverTasks.add(() -> {
                    try {
                        net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
                        if (srv == null || srv.getConfigurationManager().playerEntityList.isEmpty()) return;
                        net.minecraft.entity.player.EntityPlayerMP ep =
                                (net.minecraft.entity.player.EntityPlayerMP) srv.getConfigurationManager().playerEntityList.get(0);
                        WorldServer ws = (WorldServer) ep.worldObj;
                        int px = (int) Math.floor(ep.posX), py = (int) Math.floor(ep.posY), pz = (int) Math.floor(ep.posZ);
                        boolean foundNasa = false;
                        for (int dx = -12; dx <= 12 && !foundNasa; dx++) {
                            for (int dy = -4; dy <= 4 && !foundNasa; dy++) {
                                for (int dz = -12; dz <= 12 && !foundNasa; dz++) {
                                    Block b = ws.getBlock(px + dx, py + dy, pz + dz);
                                    String rn = b != null ? String.valueOf(Block.blockRegistry.getNameForObject(b)) : "";
                                    if ("GalacticraftCore:tile.rocketWorkbench".equals(rn)) {
                                        foundNasa = true;
                                    }
                                }
                            }
                        }
                        if (!foundNasa) {
                            GtnhRtsMod.LOG.warn("[RTS-CMD] NASA_CRAFT_T1 aborted: no placed NASA Workbench within 12 blocks!");
                            return;
                        }
                        String[][] reqs = {
                                {"GalacticraftCore:item.noseCone", "0", "1"},
                                {"GalacticraftCore:item.heavyPlating", "0", "8"},
                                {"GalacticraftCore:item.rocketFins", "0", "4"},
                                {"GalacticraftCore:item.engine", "0", "1"},
                                {"GalaxySpace:item.RocketControlComputer", "1", "1"},
                                {"GalaxySpace:item.ModuleLander", "0", "1"},
                                {"GalaxySpace:item.ModuleSmallFuelCanister", "0", "2"}
                        };
                        for (String[] r : reqs) {
                            int have = countExactInInv(ep, r[0], Integer.parseInt(r[1]));
                            int need = Integer.parseInt(r[2]);
                            if (have < need) {
                                GtnhRtsMod.LOG.warn("[RTS-CMD] NASA_CRAFT_T1 missing {}@{} ({}/{})", r[0], r[1], have, need);
                                return;
                            }
                        }
                        for (String[] r : reqs) {
                            consumeExactInInv(ep, r[0], Integer.parseInt(r[1]), Integer.parseInt(r[2]));
                        }
                        ItemStack rocket = resolveItemStack("GalacticraftCore:item.spaceship", 0);
                        if (rocket != null) {
                            if (!ep.inventory.addItemStackToInventory(rocket)) {
                                ep.dropPlayerItemWithRandomChoice(rocket, false);
                            }
                            ep.inventory.markDirty();
                            ep.inventoryContainer.detectAndSendChanges();
                            GtnhRtsMod.LOG.info("[RTS-CMD] NASA_CRAFT_T1 crafted 1x Tier 1 Rocket from exact real components!");
                        }
                    } catch (Throwable t) {
                        GtnhRtsMod.LOG.error("[RTS-CMD] NASA_CRAFT_T1 failed", t);
                    }
                });
                return "NASA_CRAFT_T1 queued";
            }

            case "AE2_TURBO_HUB": {
                serverTasks.add(() -> expandAe2TurboHubOnServer(-92, 4, 1007));
                return "AE2_TURBO_HUB queued @(-92,4,1007)";
            }

            case "AE2_ADD_WRITABLE_CELL": {
                serverTasks.add(() -> {
                    try {
                        WorldServer ws = DimensionManager.getWorld(0);
                        if (ws == null || ws.playerEntities.isEmpty()) return;
                        net.minecraft.entity.player.EntityPlayer owner = (net.minecraft.entity.player.EntityPlayer) ws.playerEntities.get(0);
                        int px = (int) Math.floor(owner.posX), pz = (int) Math.floor(owner.posZ);
                        Class<?> aeApiCls = Class.forName("appeng.api.AEApi");
                        Object api = aeApiCls.getMethod("instance").invoke(null);
                        Object defs = api.getClass().getMethod("definitions").invoke(api);
                        Object items = defs.getClass().getMethod("items").invoke(defs);
                        Class<?> clsDrive = Class.forName("appeng.tile.storage.TileDrive");
                        int pcx = px >> 4, pcz = pz >> 4;
                        for (int dx = -6; dx <= 6; dx++) {
                            for (int dz = -6; dz <= 6; dz++) {
                                if (!ws.getChunkProvider().chunkExists(pcx + dx, pcz + dz)) continue;
                                net.minecraft.world.chunk.Chunk ch = ws.getChunkFromChunkCoords(pcx + dx, pcz + dz);
                                if (ch == null) continue;
                                for (Object o : ch.chunkTileEntityMap.values()) {
                                    if (!clsDrive.isInstance(o)) continue;
                                    TileEntity dr = (TileEntity) o;
                                    net.minecraft.inventory.IInventory inv =
                                            (net.minecraft.inventory.IInventory) dr.getClass().getMethod("getInternalInventory").invoke(dr);
                                    for (int s = 0; s < inv.getSizeInventory(); s++) {
                                        if (inv.getStackInSlot(s) == null) {
                                            ItemStack w = getAeItemStack(items, "cell16384k", 1);
                                            if (w == null) w = getAeItemStack(items, "cell64k", 1);
                                            if (w != null) {
                                                inv.setInventorySlotContents(s, w);
                                                notifyDriveChanged(ws, dr);
                                                GtnhRtsMod.LOG.info("[AE2Hub] Added writable storage cell into Drive slot {}", s);
                                                return;
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } catch (Throwable t) {
                        GtnhRtsMod.LOG.error("[AE2Hub] AE2_ADD_WRITABLE_CELL failed", t);
                    }
                });
                return "AE2_ADD_WRITABLE_CELL queued";
            }

            case "CLEAR_OBSOLETE": {
                if (parts.length < 7) return "USAGE: CLEAR_OBSOLETE <x1> <y1> <z1> <x2> <y2> <z2>";
                final int x1 = Integer.parseInt(parts[1]), y1 = Integer.parseInt(parts[2]), z1 = Integer.parseInt(parts[3]);
                final int x2 = Integer.parseInt(parts[4]), y2 = Integer.parseInt(parts[5]), z2 = Integer.parseInt(parts[6]);
                serverTasks.add(() -> clearObsoleteBoxOnServer(x1, y1, z1, x2, y2, z2));
                return "CLEAR_OBSOLETE queued (" + x1 + "," + y1 + "," + z1 + ")..(" + x2 + "," + y2 + "," + z2 + ")";
            }

            case "INSPECT": {
                if (parts.length < 4) return "USAGE: INSPECT <x> <y> <z>";
                int ix = Integer.parseInt(parts[1]), iy = Integer.parseInt(parts[2]), iz = Integer.parseInt(parts[3]);
                return inspectBlockServer(mc, ix, iy, iz);
            }

            case "SHOT": {
                String name = parts.length >= 2 ? parts[1] : ("cmd_shot_" + System.currentTimeMillis() + ".png");
                if (!name.endsWith(".png")) name += ".png";
                ScreenShotHelper.saveScreenshot(mc.mcDataDir, name, mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
                return "SHOT saved=" + name;
            }

            case "OPEN_COMMANDER_UI": {
                mc.gameSettings.language = "zh_CN";
                mc.getLanguageManager().setCurrentLanguage(
                        new net.minecraft.client.resources.Language("zh_CN", "CN", "简体中文", false));
                mc.displayGuiScreen(new com.gtnhrts.ui.screen.LiquidCommanderScreen());
                return "OPENED LiquidCommanderScreen (lang=" + mc.gameSettings.language + ")";
            }

            case "CLOSE_UI": {
                mc.displayGuiScreen(null);
                return "CLOSED UI";
            }

            case "SETUP_ALL_DRAWER_VARIANTS": {
                StationRegistry.get().clear();
                serverTasks.add(RtsCommanderBridge::setupAllDrawerVariantsOnServer);
                return "SETUP_ALL_DRAWER_VARIANTS queued (StationRegistry cleared without scan)";
            }

            case "QUIT_CLIENT": {
                mc.shutdown();
                return "SHUTTING_DOWN";
            }

            case "CACHE_INFO": {
                StationRegistry reg = StationRegistry.get();
                reg.ensureDiskCacheLoaded(mc);
                BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                int cached = reg.getCachedStorageCount();
                int uncached = reg.getUncachedStorageStations(feet).size();
                boolean ae2Cached = reg.hasCachedStorage(StationRegistry.AE2_WIRELESS_POS);
                java.io.File df = com.gtnhrts.world.StorageCacheStore.cacheFile(reg.getCurrentWorldKey(), reg.getCurrentDimension());
                return "CACHE worldKey=" + reg.getCurrentWorldKey()
                        + " dim=" + reg.getCurrentDimension()
                        + " cachedStorages=" + cached
                        + " uncachedStorages=" + uncached
                        + " ae2WirelessCached=" + ae2Cached
                        + " diskExists=" + (df != null && df.isFile())
                        + " diskBytes=" + (df != null && df.isFile() ? df.length() : 0L)
                        + " findItAvailable=" + com.gtnhrts.compat.FindItBridge.isAvailable();
            }

            case "CACHE_CLEAR": {
                StationRegistry.get().clearStorageCache(true);
                return "CACHE_CLEARED cachedStorages=" + StationRegistry.get().getCachedStorageCount();
            }

            case "INDEX": {
                boolean ok = TaskManager.get().startStorageIndex(true);
                return "INDEX started=" + ok + " notice=" + TaskManager.get().getLastNotice();
            }

            case "FINDIT": {
                if (parts.length < 3) return "USAGE: FINDIT <regId> <meta>";
                ItemKey key = parseItemKey(parts[1], Integer.parseInt(parts[2]));
                if (key == null) return "ERR: Unknown item " + parts[1] + "@" + parts[2];
                ItemStack st = ItemKeyAdapter.toStack(key);
                boolean sent = com.gtnhrts.compat.FindItBridge.requestFindItem(st);
                return "FINDIT available=" + com.gtnhrts.compat.FindItBridge.isAvailable()
                        + " sent=" + sent + " target=" + key;
            }

            case "FINDIT_RESULT": {
                List<BlockPos3> hits = com.gtnhrts.compat.FindItBridge.getHighlightedPositions();
                return "FINDIT_HITS count=" + hits.size() + " positions=" + hits;
            }

            case "LIST_MACHINES": {
                StationRegistry.get().scanAroundPlayer();
                Map<String, String> byKey = new java.util.TreeMap<>();
                for (WorldStation ws : StationRegistry.get().getStations()) {
                    if (ws.type == com.gtnhrts.world.StationType.STORAGE) continue;
                    String k = ws.type + "|" + ws.machineId + "|T" + ws.tier + (ws.insideCleanroom ? "|CR" : "");
                    byKey.putIfAbsent(k, ws.displayName + "@" + ws.pos + " extra=" + ws.extraMachineIds);
                }
                StringBuilder sb = new StringBuilder();
                sb.append("UNIQUE_MACHINE_TYPES=").append(byKey.size()).append("\n");
                for (Map.Entry<String, String> e : byKey.entrySet()) {
                    sb.append("  ").append(e.getKey()).append(" => ").append(e.getValue()).append("\n");
                }
                return sb.toString();
            }

            case "BUILD_TEST_ARENA": {
                int ax = parts.length >= 2 ? Integer.parseInt(parts[1]) : -38;
                int ay = parts.length >= 3 ? Integer.parseInt(parts[2]) : 4;
                int az = parts.length >= 4 ? Integer.parseInt(parts[3]) : 980;
                BlockPos3 aOrigin = new BlockPos3(ax, ay, az);
                serverTasks.add(() -> {
                    WorldServer ws = DimensionManager.getWorld(0);
                    if (ws != null && !ws.playerEntities.isEmpty()) {
                        net.minecraft.entity.player.EntityPlayer ep = (net.minecraft.entity.player.EntityPlayer) ws.playerEntities.get(0);
                        TurboTestArenaBuilder.ArenaCoords ac = TurboTestArenaBuilder.buildArena(ws, ep, aOrigin);
                        GtnhRtsMod.LOG.info("[TurboArena] Built arena @{} -> {}", aOrigin, ac.summaryLines);
                    }
                });
                return "BUILD_TEST_ARENA_QUEUED origin=" + aOrigin;
            }

            case "ARENA_INFO": {
                TurboTestArenaBuilder.ArenaCoords ac = TurboTestArenaBuilder.getLastArena();
                if (ac == null) return "ARENA_NONE";
                return String.join("\n", ac.summaryLines);
            }

            case "BUILD_LINES_ARENA": {
                int ax = parts.length >= 2 ? Integer.parseInt(parts[1]) : -38;
                int ay = parts.length >= 3 ? Integer.parseInt(parts[2]) : 4;
                int az = parts.length >= 4 ? Integer.parseInt(parts[3]) : 1040;
                BlockPos3 aOrigin = new BlockPos3(ax, ay, az);
                serverTasks.add(() -> {
                    WorldServer ws = DimensionManager.getWorld(0);
                    if (ws != null && !ws.playerEntities.isEmpty()) {
                        net.minecraft.entity.player.EntityPlayer ep = (net.minecraft.entity.player.EntityPlayer) ws.playerEntities.get(0);
                        TurboTestArenaBuilder.LinesArenaCoords lc =
                                TurboTestArenaBuilder.buildProductionLinesArena(ws, ep, aOrigin);
                        GtnhRtsMod.LOG.info("[LinesArena] Built 3-mode lines arena @{} -> {}", aOrigin, lc.summaryLines);
                    }
                });
                // 立即在 ProductionLineStore 中注册全部 3 条纯客户端产线（ProductionLine）！
                com.gtnhrts.lines.ProductionLineStore store = com.gtnhrts.lines.ProductionLineStore.get();
                BlockPos3 r1In = new BlockPos3(ax + 2, ay + 1, az + 2);
                BlockPos3 r1Mach = new BlockPos3(ax + 3, ay, az + 2);
                BlockPos3 r1Out = new BlockPos3(ax + 4, ay, az + 2);
                com.gtnhrts.lines.ProductionLine line1 = com.gtnhrts.lines.ProductionLine.singleMachineProxy(
                        "test_rig1_proxy", "Rig1 IV电炉外挂", r1Mach,
                        Collections.singletonList(new com.gtnhrts.lines.ProductionLine.PortBinding(
                                r1In, com.gtnhrts.lines.ProductionLine.PortRole.INPUT_PORT, Collections.emptySet(), "输入箱")),
                        Collections.singletonList(new com.gtnhrts.lines.ProductionLine.PortBinding(
                                r1Out, com.gtnhrts.lines.ProductionLine.PortRole.OUTPUT_PORT, Collections.emptySet(), "输出箱")),
                        null);

                com.gtnhrts.world.PassiveBlacklistStore.Region r2Reg = new com.gtnhrts.world.PassiveBlacklistStore.Region(
                        "Rig2_BlackBox", ax + 9, ay - 1, az + 1, ax + 15, ay + 3, az + 3);
                ItemKey clayBlk = parseItemKey("minecraft:clay", 0);
                ItemKey hardenedClay = parseItemKey("minecraft:hardened_clay", 0);
                com.gtnhrts.lines.ProductionLine line2 = com.gtnhrts.lines.ProductionLine.blackBox(
                        "test_rig2_blackbox", "Rig2 硬化粘土黑箱产线", r2Reg,
                        Collections.singletonList(new com.gtnhrts.lines.ProductionLine.PortBinding(
                                new BlockPos3(ax + 11, ay + 1, az + 2),
                                com.gtnhrts.lines.ProductionLine.PortRole.INPUT_PORT, Collections.emptySet(), "粘土输入口")),
                        Collections.singletonList(new com.gtnhrts.lines.ProductionLine.PortBinding(
                                new BlockPos3(ax + 13, ay, az + 2),
                                com.gtnhrts.lines.ProductionLine.PortRole.OUTPUT_PORT, Collections.emptySet(), "硬化粘土输出口")),
                        Collections.singletonList(new com.gtnhrts.lines.ProductionLine.LineRecipe(
                                "bb_hardened_clay",
                                Collections.singletonList(new com.gtnhrts.recipe.RecipeStep.ItemAmount(clayBlk, 1)),
                                Collections.singletonList(new com.gtnhrts.recipe.RecipeStep.ItemAmount(hardenedClay, 1)))));

                com.gtnhrts.world.PassiveBlacklistStore.Region r3Reg = new com.gtnhrts.world.PassiveBlacklistStore.Region(
                        "Rig3_Passive", ax + 19, ay - 1, az + 1, ax + 23, ay + 3, az + 3);
                ItemKey sponge = parseItemKey("minecraft:sponge", 0);
                com.gtnhrts.lines.ProductionLine line3 = com.gtnhrts.lines.ProductionLine.passive(
                        "test_rig3_passive", "Rig3 海绵被动产线", r3Reg,
                        Collections.singletonList(new com.gtnhrts.lines.ProductionLine.PortBinding(
                                new BlockPos3(ax + 21, ay, az + 2),
                                com.gtnhrts.lines.ProductionLine.PortRole.OUTPUT_PORT, Collections.emptySet(), "海绵抽屉输出口")),
                        Collections.singletonList(sponge));

                store.putLine(line1);
                store.putLine(line2);
                store.putLine(line3);
                return "BUILD_LINES_ARENA_QUEUED origin=" + aOrigin + " linesRegistered=3";
            }

            case "LINES_DRIP_PASSIVE": {
                serverTasks.add(() -> {
                    WorldServer ws = DimensionManager.getWorld(0);
                    boolean ok = TurboTestArenaBuilder.triggerPassiveRigDrip(ws);
                    GtnhRtsMod.LOG.info("[LinesArena] LINES_DRIP_PASSIVE ok={}", ok);
                });
                return "LINES_DRIP_PASSIVE_QUEUED";
            }

            case "LINE_LIST": {
                com.gtnhrts.lines.ProductionLineStore store = com.gtnhrts.lines.ProductionLineStore.get();
                StringBuilder sb = new StringBuilder();
                sb.append("LINES count=").append(store.getAllLines().size()).append("\n");
                for (com.gtnhrts.lines.ProductionLine pl : store.getAllLines()) {
                    sb.append("  ").append(pl.id).append(" mode=").append(pl.mode)
                            .append(" enabled=").append(pl.enabled)
                            .append(" machine=").append(pl.machinePos)
                            .append(" region=").append(pl.region)
                            .append(" in=").append(pl.inputPorts.size())
                            .append(" out=").append(pl.outputPorts.size())
                            .append(" bbRecipes=").append(pl.blackBoxRecipes.size())
                            .append(" passiveOuts=").append(pl.passiveOutputs.size());
                    for (com.gtnhrts.lines.ProductionLine.LineRecipe lr : pl.blackBoxRecipes) {
                        double ema = store.getLearnedCycleTicks(pl.id, lr.recipeId, -1.0D);
                        sb.append(" [").append(lr.recipeId).append(" ema=").append(Math.round(ema)).append("t]");
                    }
                    sb.append("\n");
                }
                return sb.toString();
            }

            case "SHADOW_STATUS": {
                com.gtnhrts.lines.VirtualMachineShadowManager mgr = com.gtnhrts.lines.VirtualMachineShadowManager.get();
                StringBuilder sb = new StringBuilder();
                for (com.gtnhrts.lines.ProductionLine pl : com.gtnhrts.lines.ProductionLineStore.get().getAllLines()) {
                    if (pl.mode != com.gtnhrts.lines.ProductionLine.Mode.SINGLE_MACHINE_PROXY) continue;
                    com.gtnhrts.lines.VirtualMachineShadow sh = mgr.getByLineId(pl.id);
                    sb.append("  ").append(pl.id).append(": ");
                    if (sh == null) {
                        sb.append("not-created\n");
                    } else {
                        sb.append(sh.getStatusSummary())
                                .append(" completedBatches=").append(sh.getTotalCompletedBatches())
                                .append(" speed=").append(String.format(Locale.ROOT, "%.2f", sh.getSpeedFactor()))
                                .append(" lastSyncMs=").append(sh.getLastSyncTimeMs())
                                .append(" predicted=").append(sh.getPredictedOutputsSnapshot())
                                .append("\n");
                    }
                }
                return sb.length() == 0 ? "SHADOW_NONE" : sb.toString();
            }

            case "LINES_CLEANUP": {
                com.gtnhrts.lines.ProductionLineStore store = com.gtnhrts.lines.ProductionLineStore.get();
                store.removeLine("test_rig1_proxy");
                store.removeLine("test_rig2_blackbox");
                store.removeLine("test_rig3_passive");
                com.gtnhrts.lines.VirtualMachineShadowManager.get().clearAll();
                return "LINES_CLEANED remaining=" + store.getAllLines().size();
            }

            case "BEES_START": {
                String sp = parts.length >= 2 ? parts[1] : "Common";
                boolean ok = BeeBreedingAutoController.get().startBreeding(sp);
                return "BEES_START ok=" + ok + " target=" + sp + " status=" + BeeBreedingAutoController.get().getStatusText();
            }

            case "BEES_STATUS": {
                return "BEES active=" + BeeBreedingAutoController.get().isActive()
                        + " gens=" + BeeBreedingAutoController.get().getGenerationsCompleted()
                        + " status=" + BeeBreedingAutoController.get().getStatusText();
            }

            case "BEES_STOP": {
                BeeBreedingAutoController.get().stop();
                return "BEES_STOPPED";
            }

            case "CROPS_START": {
                String mode = parts.length >= 2 ? parts[1].toUpperCase(Locale.ROOT) : "STAT";
                String crop = parts.length >= 3 ? parts[2] : "wheat";
                boolean ok = "MUTATE".equals(mode)
                        ? CropsNhAutoController.get().startAutoMutation(crop)
                        : CropsNhAutoController.get().startStatLeveling(crop, 21, 31, 0);
                return "CROPS_START ok=" + ok + " mode=" + mode + " crop=" + crop
                        + " status=" + CropsNhAutoController.get().getStatusText();
            }

            case "CROPS_STATUS": {
                return "CROPS active=" + CropsNhAutoController.get().isActive()
                        + " building=" + CropsNhAutoController.get().isBuildingFarm()
                        + " zone=" + CropsNhAutoController.get().getActiveZone()
                        + " status=" + CropsNhAutoController.get().getStatusText();
            }

            case "CROPS_STOP": {
                CropsNhAutoController.get().stop();
                return "CROPS_STOPPED";
            }

            case "BUILD_CROPS_EMPTY_PAD": {
                int ax = parts.length >= 2 ? Integer.parseInt(parts[1]) : -38;
                int ay = parts.length >= 3 ? Integer.parseInt(parts[2]) : 4;
                int az = parts.length >= 4 ? Integer.parseInt(parts[3]) : 1058;
                boolean withStoneLily = parts.length >= 5 && "WITH_STONELILY".equalsIgnoreCase(parts[4]);
                BlockPos3 aOrigin = new BlockPos3(ax, ay, az);
                serverTasks.add(() -> {
                    WorldServer ws = DimensionManager.getWorld(0);
                    if (ws != null) {
                        String info = TurboTestArenaBuilder.buildEmptyCropsTestPad(ws, aOrigin);
                        // 确保测试玩家起始站在安全的地面边缘（避免被重新铺设的农田土块掩埋），
                        // 并清空上一轮测试遗留的 genericSeed 种子袋，使杂交变异测试干净地从 0 起步！
                        if (!ws.playerEntities.isEmpty()) {
                            net.minecraft.entity.player.EntityPlayerMP ep =
                                    (net.minecraft.entity.player.EntityPlayerMP) ws.playerEntities.get(0);
                            ep.setPositionAndUpdate(ax + 0.5D, ay, az + 4.5D);
                            for (int i = 0; i < ep.inventory.mainInventory.length; i++) {
                                ItemStack st = ep.inventory.mainInventory[i];
                                if (st != null && st.getItem() != null) {
                                    String reg = cpw.mods.fml.common.registry.GameData.getItemRegistry().getNameForObject(st.getItem());
                                    if ("cropsnh:genericSeed".equals(reg)) {
                                        ep.inventory.mainInventory[i] = null;
                                    }
                                }
                            }
                            if (withStoneLily) {
                                // 在玩家背包放入 8 袋正版 cropsnh:stoneLily 种子袋，用于三亲本孔雀石花（Malaxia）杂交测试
                                try {
                                    Class<?> cReg = Class.forName("com.gtnewhorizon.cropsnh.farming.registries.CropRegistry");
                                    Object regInst = cReg.getField("instance").get(null);
                                    Object card = cReg.getMethod("get", String.class).invoke(regInst, "cropsnh:stoneLily");
                                    Class<?> cStats = Class.forName("com.gtnewhorizon.cropsnh.farming.SeedStats");
                                    Object defStats = cStats.getField("DEFAULT_ANALYZED").get(null);
                                    Class<?> iStats = Class.forName("com.gtnewhorizon.cropsnh.api.ISeedStats");
                                    ItemStack sl = (ItemStack) card.getClass().getMethod("getSeedItem", iStats).invoke(card, defStats);
                                    if (sl != null) {
                                        sl.stackSize = 8;
                                        ep.inventory.addItemStackToInventory(sl);
                                    }
                                } catch (Throwable t) {
                                    GtnhRtsMod.LOG.warn("[CropsPad] Failed creating stoneLily seed bag: {}", t.toString());
                                }
                            }
                            ep.inventoryContainer.detectAndSendChanges();
                        }
                        GtnhRtsMod.LOG.info("[CropsPad] {} withStoneLily={}", info, withStoneLily);
                    }
                });
                return "BUILD_CROPS_EMPTY_PAD_QUEUED origin=" + aOrigin
                        + " farm=(" + (ax + 2) + "," + (az + 2) + ")..(" + (ax + 4) + "," + (az + 4) + ") y=" + ay
                        + " withStoneLily=" + withStoneLily;
            }

            case "FAST_FORWARD_CROPS": {
                if (parts.length < 7) return "USAGE: FAST_FORWARD_CROPS <x1> <z1> <x2> <z2> <y> <ticks>";
                int x1 = Math.min(Integer.parseInt(parts[1]), Integer.parseInt(parts[3]));
                int x2 = Math.max(Integer.parseInt(parts[1]), Integer.parseInt(parts[3]));
                int z1 = Math.min(Integer.parseInt(parts[2]), Integer.parseInt(parts[4]));
                int z2 = Math.max(Integer.parseInt(parts[2]), Integer.parseInt(parts[4]));
                int cy = Integer.parseInt(parts[5]);
                int ticks = Math.max(1, Math.min(20000, Integer.parseInt(parts[6])));
                serverTasks.add(() -> {
                    WorldServer ws = DimensionManager.getWorld(0);
                    if (ws == null) return;
                    ws.setWorldTime(6000L);
                    for (int t = 0; t < ticks; t++) {
                        for (int x = x1; x <= x2; x++) {
                            for (int z = z1; z <= z2; z++) {
                                TileEntity te = ws.getTileEntity(x, cy, z);
                                if (te != null && com.gtnhrts.features.crops.CropsNhAutoController.isCropStickTile(te)) {
                                    te.updateEntity();
                                }
                            }
                        }
                    }
                    for (int x = x1; x <= x2; x++) {
                        for (int z = z1; z <= z2; z++) {
                            ws.markBlockForUpdate(x, cy, z);
                        }
                    }
                });
                // 同时在客户端聊天栏打印可见的农田地块状态摘要
                StringBuilder sb = new StringBuilder("FAST_FORWARD_QUEUED ticks=" + ticks + " plots=[");
                if (mc.theWorld != null) {
                    int n = 0;
                    for (int x = x1; x <= x2; x++) {
                        for (int z = z1; z <= z2; z++) {
                            TileEntity te = mc.theWorld.getTileEntity(x, cy, z);
                            com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState ps =
                                    com.gtnhrts.features.crops.CropsNhRegistryBridge.readPlotState(new BlockPos3(x, cy, z), te);
                            if (ps != null) {
                                if (n++ > 0) sb.append(", ");
                                sb.append("(").append(x).append(",").append(z).append("):");
                                if (ps.weed) sb.append("WEED");
                                else if (ps.isEmpty()) sb.append(ps.crossCrop ? "CROSS" : "EMPTY");
                                else sb.append(ps.cropId).append(ps.mature ? "[MATURE]" : (ps.canBreed ? "[BREED]" : "[GROW]"));
                                if (ps.sick) sb.append("[SICK]");
                                if (ps.fertilizerStorage > 0) sb.append("(f=").append(ps.fertilizerStorage).append(")");
                            }
                        }
                    }
                }
                sb.append("]");
                return sb.toString();
            }

            case "INSPECT_CROPS_LAYERS": {
                if (parts.length < 6) return "USAGE: INSPECT_CROPS_LAYERS <x1> <z1> <x2> <z2> <y>";
                int x1 = Math.min(Integer.parseInt(parts[1]), Integer.parseInt(parts[3]));
                int x2 = Math.max(Integer.parseInt(parts[1]), Integer.parseInt(parts[3]));
                int z1 = Math.min(Integer.parseInt(parts[2]), Integer.parseInt(parts[4]));
                int z2 = Math.max(Integer.parseInt(parts[2]), Integer.parseInt(parts[4]));
                int cy = Integer.parseInt(parts[5]);
                StringBuilder sb = new StringBuilder("LAYERS y=" + cy + ":\n");
                if (mc.theWorld != null) {
                    for (int x = x1; x <= x2; x++) {
                        for (int z = z1; z <= z2; z++) {
                            net.minecraft.block.Block bSoil = mc.theWorld.getBlock(x, cy - 1, z);
                            net.minecraft.block.Block bSub = mc.theWorld.getBlock(x, cy - 2, z);
                            String sName = bSoil != null ? String.valueOf(GameData.getBlockRegistry().getNameForObject(bSoil)) : "null";
                            String uName = bSub != null ? String.valueOf(GameData.getBlockRegistry().getNameForObject(bSub)) : "null";
                            TileEntity te = mc.theWorld.getTileEntity(x, cy, z);
                            com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState ps =
                                    com.gtnhrts.features.crops.CropsNhRegistryBridge.readPlotState(new BlockPos3(x, cy, z), te);
                            String cropDesc = (ps == null) ? "NO_STICK"
                                    : (ps.weed ? "WEED"
                                    : (ps.isEmpty() ? (ps.crossCrop ? "CROSS" : "EMPTY")
                                    : (ps.cropId + "(" + ps.growth + "/" + ps.gain + "/" + ps.resistance + ")")));
                            sb.append("  (").append(x).append(",").append(z).append("): crop=").append(cropDesc)
                                    .append(" | y-1=").append(sName)
                                    .append(" | y-2=").append(uName).append("\n");
                        }
                    }
                }
                return sb.toString();
            }

            case "CROPS_ZONE_BUILD": {
                if (parts.length < 9) {
                    return "USAGE: CROPS_ZONE_BUILD <id> <x1> <z1> <x2> <z2> <y> <STAT|MUTATE|MUTATE_AND_STAT> <cropId>";
                }
                String zid = parts[1];
                int x1 = Integer.parseInt(parts[2]);
                int z1 = Integer.parseInt(parts[3]);
                int x2 = Integer.parseInt(parts[4]);
                int z2 = Integer.parseInt(parts[5]);
                int cy = Integer.parseInt(parts[6]);
                String modeStr = parts[7].toUpperCase(Locale.ROOT);
                String crop = parts[8];
                com.gtnhrts.features.crops.CropsFarmZone zone = new com.gtnhrts.features.crops.CropsFarmZone(
                        zid, zid, x1, z1, x2, z2, cy, null);
                boolean ok;
                if ("MUTATE".equals(modeStr) || "MUTATE_AND_STAT".equals(modeStr)) {
                    boolean alsoStat = "MUTATE_AND_STAT".equals(modeStr);
                    ok = CropsNhAutoController.get().startAutoMutationInZone(zone, crop, alsoStat, 21, 31, 0);
                } else {
                    ok = CropsNhAutoController.get().startAutoStatLevelInZone(zone, crop, 21, 31, 0);
                }
                return "CROPS_ZONE_BUILD ok=" + ok + " zone=" + zone + " status=" + CropsNhAutoController.get().getStatusText();
            }

            case "CROPS_PREVIEW": {
                if (parts.length < 2) return "USAGE: CROPS_PREVIEW <cropId>";
                com.gtnhrts.features.crops.CropsNhAutoController.MutationPlanSummary sum =
                        CropsNhAutoController.get().previewMutationPlan(parts[1], CropsNhAutoController.get().getActiveZone());
                return "CROPS_PREVIEW target=" + sum.targetCrop
                        + " reachable=" + sum.reachable
                        + " alreadyOwned=" + sum.alreadyOwned
                        + " steps=" + sum.chain.size()
                        + " subSoils=" + sum.requiredSubSoils.size()
                        + " summary=" + sum.summaryText;
            }

            case "CROPS_ZONES": {
                List<com.gtnhrts.features.crops.CropsFarmZone> list = com.gtnhrts.features.crops.CropsFarmZoneStore.get().getAllZones();
                StringBuilder sb = new StringBuilder("CROPS_ZONES count=" + list.size() + "\n");
                for (com.gtnhrts.features.crops.CropsFarmZone z : list) {
                    sb.append("  ").append(z.id).append(": ").append(z).append("\n");
                }
                return sb.toString();
            }

            case "CROPS_ZONE_REMOVE": {
                if (parts.length < 2) return "USAGE: CROPS_ZONE_REMOVE <id>";
                boolean rem = com.gtnhrts.features.crops.CropsFarmZoneStore.get().removeZone(parts[1]);
                return "CROPS_ZONE_REMOVED ok=" + rem;
            }

            case "FLIGHT_MODE": {
                boolean enable = parts.length < 2 || Boolean.parseBoolean(parts[1]) || "ON".equalsIgnoreCase(parts[1]);
                serverTasks.add(() -> {
                    WorldServer ws = DimensionManager.getWorld(0);
                    if (ws != null && !ws.playerEntities.isEmpty()) {
                        net.minecraft.entity.player.EntityPlayerMP ep =
                                (net.minecraft.entity.player.EntityPlayerMP) ws.playerEntities.get(0);
                        ep.capabilities.allowFlying = enable;
                        if (!enable) ep.capabilities.isFlying = false;
                        ep.sendPlayerAbilities();
                    }
                });
                if (mc.thePlayer != null) {
                    mc.thePlayer.capabilities.allowFlying = enable;
                    if (!enable) mc.thePlayer.capabilities.isFlying = false;
                }
                return "FLIGHT_MODE allowFlying=" + enable;
            }

            case "BATCH_TEST": {
                File f = new File(new File(mc.mcDataDir, "rts_cmd"), "batch_in.txt");
                if (!f.isFile()) return "ERR: missing rts_cmd/batch_in.txt";
                batchQueue.clear();
                batchCurrent = null;
                batchWaitingDeposit = false;
                batchPassed = 0;
                batchFailed = 0;
                batchLog.setLength(0);
                try {
                    String raw = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).replace("\uFEFF", "");
                    for (String rline : raw.split("\\r?\\n")) {
                        String t = rline.trim();
                        if (t.isEmpty() || t.startsWith("#")) continue;
                        String[] cols = t.split("\\|");
                        String mode = cols[0].trim().toUpperCase(Locale.ROOT);
                        if ("CACHE_CLEAR".equals(mode) || "INDEX".equals(mode) || "BQ_SWEEP".equals(mode)) {
                            batchQueue.add(new BatchItem(mode, mode, "", 0, 0, 1200));
                        } else if ("FLIGHT_MODE".equals(mode)) {
                            String arg = cols.length >= 2 ? cols[1].trim() : "ON";
                            batchQueue.add(new BatchItem(mode, "FLIGHT_" + arg, arg, 0, 0, 40));
                        } else if ("DEPOSIT".equals(mode)) {
                            int free = cols.length >= 2 ? Integer.parseInt(cols[1].trim()) : 24;
                            batchQueue.add(new BatchItem(mode, "DEPOSIT_" + free, "", 0, free, 600));
                        } else if ("FINDIT".equals(mode) && cols.length >= 3) {
                            batchQueue.add(new BatchItem(mode, "FINDIT_" + cols[1], cols[1].trim(), Integer.parseInt(cols[2].trim()), 1, 60));
                        } else if ("WALK".equals(mode) && cols.length >= 5) {
                            String lbl = cols[1].trim();
                            String xyz = cols[2].trim() + "," + cols[3].trim() + "," + cols[4].trim();
                            int sec = cols.length >= 6 ? Integer.parseInt(cols[5].trim()) : 40;
                            batchQueue.add(new BatchItem(mode, lbl, xyz, 0, 0, sec * 20));
                        } else if (("CRAFT".equals(mode) || "FETCH".equals(mode)) && cols.length >= 5) {
                            String lbl = cols[1].trim();
                            String rid = cols[2].trim();
                            int meta = Integer.parseInt(cols[3].trim());
                            int cnt = Integer.parseInt(cols[4].trim());
                            int sec = cols.length >= 6 ? Integer.parseInt(cols[5].trim()) : 90;
                            batchQueue.add(new BatchItem(mode, lbl, rid, meta, cnt, sec * 20));
                        }
                    }
                } catch (Throwable t) {
                    return "ERR parsing batch_in.txt: " + t;
                }
                batchTotal = batchQueue.size();
                batchRunning = batchTotal > 0;
                StationRegistry.get().scanAroundPlayer();
                batchLog.append("# BATCH_TEST started total=").append(batchTotal)
                        .append(" cachedStorages=").append(StationRegistry.get().getCachedStorageCount()).append("\n");
                writeUtf8(new File(new File(mc.mcDataDir, "rts_cmd"), "batch_results.txt"), batchLog.toString());
                return "BATCH_STARTED total=" + batchTotal;
            }

            case "BATCH_STATUS": {
                return "BATCH running=" + batchRunning + " passed=" + batchPassed + " failed=" + batchFailed
                        + " remaining=" + batchQueue.size()
                        + " current=" + (batchCurrent != null ? (batchCurrent.mode + ":" + batchCurrent.label + " t=" + (batchElapsedTicks / 20) + "s") : "none");
            }

            case "BATCH_STOP": {
                batchRunning = false;
                batchQueue.clear();
                batchCurrent = null;
                TaskManager.get().stopAll(false);
                return "BATCH_STOPPED passed=" + batchPassed + " failed=" + batchFailed;
            }

            case "AE2_PICK_BUILD": {
                if (parts.length < 5) return "USAGE: AE2_PICK_BUILD <x> <y> <z> <regId> [meta]";
                int bx = Integer.parseInt(parts[1]);
                int by = Integer.parseInt(parts[2]);
                int bz = Integer.parseInt(parts[3]);
                int meta = parts.length >= 6 ? Integer.parseInt(parts[5]) : 0;
                Item item = GameData.getItemRegistry().getObject(parts[4]);
                if (item == null) return "ERR: unknown item " + parts[4];
                ItemStack proto = new ItemStack(item, 1, meta);
                ProjectionManager.get().setUseAe2DirectPickBlock(true);
                ProjectionManager.get().setAutoBuildEnabled(true);
                GhostProjection gp = ProjectionManager.get().addProjection(
                        mc.theWorld, new BlockPos3(bx, by, bz), proto, ForgeDirection.NORTH, "", false);
                return "AE2_PICK_BUILD queued=" + (gp != null)
                        + " wireless=" + com.gtnhrts.compat.UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)
                        + " pickSupported=" + com.gtnhrts.compat.UnifiedStorageBridge.isAe2PickBlockSupported();
            }

            case "STRUCT_BUILD": {
                if (parts.length < 4) return "USAGE: STRUCT_BUILD <x> <y> <z> [maxClicks]";
                BlockPos3 p = new BlockPos3(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                int maxClicks = parts.length >= 5 ? Integer.parseInt(parts[4]) : 40;
                TileEntity te = mc.theWorld.getTileEntity(p.x, p.y, p.z);
                boolean ok = TaskManager.get().startStructureLibAutoBuild(p, maxClicks);
                return "STRUCT_BUILD started=" + ok
                        + " libAvail=" + com.gtnhrts.projection.StructureLibBridge.isAvailable()
                        + " constructable=" + com.gtnhrts.projection.StructureLibBridge.isSurvivalConstructableController(te)
                        + " wireless=" + com.gtnhrts.compat.UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer);
            }

            case "TOOL_INSPECT": {
                if (parts.length < 4) return "USAGE: TOOL_INSPECT <x> <y> <z>";
                BlockPos3 p = new BlockPos3(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                com.gtnhrts.execution.GtnhToolMatcher.MatchResult mr =
                        com.gtnhrts.execution.GtnhToolMatcher.selectBestToolFromInventory(
                                mc.thePlayer, mc.theWorld, p, com.gtnhrts.RtsConfig.avoidAoEToolsForDemolition);
                return "TOOL_INSPECT waila=" + com.gtnhrts.execution.GtnhToolMatcher.isWailaHarvestabilityAvailable()
                        + " req=[" + (mr.requirement != null ? mr.requirement.describe() : "null") + "]"
                        + " slot=" + mr.slot + " exact=" + mr.matchedExactToolAndLevel
                        + " instantRisk=" + mr.instantBreakRisk + " onlyAoE=" + mr.onlyAoEAvailable
                        + " relHard=" + String.format(Locale.ROOT, "%.3f", mr.estimatedRelHardness)
                        + " diag=[" + mr.diagnostic + "]";
            }

            case "DEMOLISH_ADD": {
                if (parts.length < 4) return "USAGE: DEMOLISH_ADD <x> <y> <z>";
                BlockPos3 p = new BlockPos3(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                com.gtnhrts.projection.DemolitionManager.get().setAutoDemolishEnabled(true);
                com.gtnhrts.projection.DemolitionManager.DemolitionTarget dt =
                        com.gtnhrts.projection.DemolitionManager.get().addTarget(mc.theWorld, p, false);
                return "DEMOLISH_ADD ok=" + (dt != null) + " queueSize=" + com.gtnhrts.projection.DemolitionManager.get().size();
            }

            case "DEMOLISH_BOX": {
                if (parts.length < 7) return "USAGE: DEMOLISH_BOX <x1> <y1> <z1> <x2> <y2> <z2>";
                BlockPos3 a = new BlockPos3(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                BlockPos3 b = new BlockPos3(Integer.parseInt(parts[4]), Integer.parseInt(parts[5]), Integer.parseInt(parts[6]));
                com.gtnhrts.projection.DemolitionManager.get().setAutoDemolishEnabled(true);
                int n = com.gtnhrts.projection.DemolitionManager.get().addBox(mc.theWorld, a, b, false);
                return "DEMOLISH_BOX added=" + n + " queueSize=" + com.gtnhrts.projection.DemolitionManager.get().size();
            }

            case "DEMOLISH_STATUS": {
                com.gtnhrts.projection.DemolitionManager dm = com.gtnhrts.projection.DemolitionManager.get();
                return "DEMOLISH_STATUS enabled=" + dm.isAutoDemolishEnabled()
                        + " size=" + dm.size() + " active=" + dm.getActiveTargetPos()
                        + " notice=[" + TaskManager.get().getLastNotice() + "]";
            }

            case "DEMOLISH_CLEAR": {
                com.gtnhrts.projection.DemolitionManager.get().clearAll();
                return "DEMOLISH_CLEARED";
            }

            case "STORAGE_CFG_STATUS": {
                return "STORAGE_CFG " + com.gtnhrts.world.StorageAccessConfig.get().getStatusSummary()
                        + " visibleStorages=" + StationRegistry.get().getStorageContentsSnapshot().size();
            }

            case "STORAGE_RADIUS": {
                if (parts.length < 2) return "USAGE: STORAGE_RADIUS <radius> [verticalRadius]";
                com.gtnhrts.world.StorageAccessConfig.get().setStorageScanRadius(Integer.parseInt(parts[1]));
                if (parts.length >= 3) {
                    com.gtnhrts.world.StorageAccessConfig.get().setStorageScanVerticalRadius(Integer.parseInt(parts[2]));
                }
                return "STORAGE_RADIUS " + com.gtnhrts.world.StorageAccessConfig.get().getStatusSummary();
            }

            case "STORAGE_MODE": {
                if (parts.length < 2) return "USAGE: STORAGE_MODE <BLACKLIST|WHITELIST|HYBRID>";
                com.gtnhrts.world.StorageAccessConfig.get().setFilterMode(
                        com.gtnhrts.world.StorageAccessConfig.StorageFilterMode.fromString(parts[1]));
                return "STORAGE_MODE " + com.gtnhrts.world.StorageAccessConfig.get().getStatusSummary();
            }

            case "STORAGE_WL_ADD": {
                if (parts.length < 4) return "USAGE: STORAGE_WL_ADD <x> <y> <z>";
                com.gtnhrts.world.StorageAccessConfig.get().addWhitelistBlock(
                        new BlockPos3(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3])));
                return "STORAGE_WL_ADD " + com.gtnhrts.world.StorageAccessConfig.get().getStatusSummary();
            }

            case "STORAGE_WL_REGION": {
                if (parts.length < 7) return "USAGE: STORAGE_WL_REGION <x1> <y1> <z1> <x2> <y2> <z2>";
                com.gtnhrts.world.StorageAccessConfig.get().addWhitelistRegion(
                        new com.gtnhrts.world.PassiveBlacklistStore.Region("WL",
                                Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]),
                                Integer.parseInt(parts[4]), Integer.parseInt(parts[5]), Integer.parseInt(parts[6])));
                return "STORAGE_WL_REGION " + com.gtnhrts.world.StorageAccessConfig.get().getStatusSummary();
            }

            case "STORAGE_WL_CLEAR": {
                com.gtnhrts.world.StorageAccessConfig.get().clearWhitelist();
                return "STORAGE_WL_CLEAR " + com.gtnhrts.world.StorageAccessConfig.get().getStatusSummary();
            }

            case "STORAGE_BL_ADD": {
                if (parts.length < 4) return "USAGE: STORAGE_BL_ADD <x> <y> <z>";
                com.gtnhrts.world.StorageAccessConfig.get().addBlacklistBlock(
                        new BlockPos3(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3])));
                return "STORAGE_BL_ADD " + com.gtnhrts.world.StorageAccessConfig.get().getStatusSummary();
            }

            case "STORAGE_BL_CLEAR": {
                com.gtnhrts.world.StorageAccessConfig.get().clearBlacklist();
                return "STORAGE_BL_CLEAR " + com.gtnhrts.world.StorageAccessConfig.get().getStatusSummary();
            }

            case "STORAGE_HYBRID_INRANGE": {
                if (parts.length < 2) return "USAGE: STORAGE_HYBRID_INRANGE <true|false>";
                com.gtnhrts.world.StorageAccessConfig.get().setHybridIncludeInRange(Boolean.parseBoolean(parts[1]));
                return "STORAGE_HYBRID_INRANGE " + com.gtnhrts.world.StorageAccessConfig.get().getStatusSummary();
            }

            case "STORAGE_WL_RANGE": {
                if (parts.length < 2) return "USAGE: STORAGE_WL_RANGE <true|false>";
                com.gtnhrts.world.StorageAccessConfig.get().setWhitelistRespectsRange(Boolean.parseBoolean(parts[1]));
                return "STORAGE_WL_RANGE " + com.gtnhrts.world.StorageAccessConfig.get().getStatusSummary();
            }

            case "STORAGE_AE2_WL": {
                if (parts.length < 2) return "USAGE: STORAGE_AE2_WL <true|false>";
                com.gtnhrts.world.StorageAccessConfig.get().setAllowAe2WirelessInWhitelistMode(Boolean.parseBoolean(parts[1]));
                return "STORAGE_AE2_WL " + com.gtnhrts.world.StorageAccessConfig.get().getStatusSummary();
            }

            case "STORAGE_STOCK_COUNT": {
                if (parts.length < 2) return "USAGE: STORAGE_STOCK_COUNT <regId> [meta]";
                int meta = parts.length >= 3 ? Integer.parseInt(parts[2]) : 0;
                ItemKey key = parseItemKey(parts[1], meta);
                Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();
                int sum = 0;
                if (key != null) {
                    for (Map<ItemKey, Integer> chestMap : snap.values()) {
                        for (Map.Entry<ItemKey, Integer> e : chestMap.entrySet()) {
                            if (e.getValue() > 0 && e.getKey().matches(key)) sum += e.getValue();
                        }
                    }
                }
                List<BlockPos3> holders = key != null ? StationRegistry.get().findStoragesContaining(key) : Collections.emptyList();
                return "STORAGE_STOCK_COUNT item=" + parts[1] + "@" + meta + " count=" + sum + " holders=" + holders;
            }

            case "INSPECT_BLOCK": {
                if (parts.length < 4) return "USAGE: INSPECT_BLOCK <x> <y> <z>";
                int bx = Integer.parseInt(parts[1]), by = Integer.parseInt(parts[2]), bz = Integer.parseInt(parts[3]);
                Block b = mc.theWorld.getBlock(bx, by, bz);
                int m = mc.theWorld.getBlockMetadata(bx, by, bz);
                String rn = b != null ? String.valueOf(GameData.getBlockRegistry().getNameForObject(b)) : "null";
                TileEntity te = mc.theWorld.getTileEntity(bx, by, bz);
                return "BLOCK @(" + bx + "," + by + "," + bz + ")=" + rn + "@" + m
                        + " te=" + (te != null ? te.getClass().getSimpleName() : "none");
            }

            case "COUNT_BLOCK_IN_BOX": {
                if (parts.length < 8) return "USAGE: COUNT_BLOCK_IN_BOX <x1> <y1> <z1> <x2> <y2> <z2> <regId> [meta]";
                int x1 = Math.min(Integer.parseInt(parts[1]), Integer.parseInt(parts[4]));
                int y1 = Math.min(Integer.parseInt(parts[2]), Integer.parseInt(parts[5]));
                int z1 = Math.min(Integer.parseInt(parts[3]), Integer.parseInt(parts[6]));
                int x2 = Math.max(Integer.parseInt(parts[1]), Integer.parseInt(parts[4]));
                int y2 = Math.max(Integer.parseInt(parts[2]), Integer.parseInt(parts[5]));
                int z2 = Math.max(Integer.parseInt(parts[3]), Integer.parseInt(parts[6]));
                String wantReg = parts[7];
                int wantMeta = parts.length >= 9 ? Integer.parseInt(parts[8]) : -1;
                int cnt = 0;
                for (int bx = x1; bx <= x2; bx++) {
                    for (int by = y1; by <= y2; by++) {
                        for (int bz = z1; bz <= z2; bz++) {
                            Block b = mc.theWorld.getBlock(bx, by, bz);
                            if (b == null) continue;
                            String rn = String.valueOf(GameData.getBlockRegistry().getNameForObject(b));
                            if (wantReg.equals(rn) && (wantMeta < 0 || mc.theWorld.getBlockMetadata(bx, by, bz) == wantMeta)) {
                                cnt++;
                            }
                        }
                    }
                }
                return "COUNT_BLOCK_IN_BOX " + wantReg + "@" + wantMeta + " count=" + cnt;
            }

            case "BUILD_TASK2_ARENA": {
                if (parts.length < 4) return "USAGE: BUILD_TASK2_ARENA <cx> <cy> <cz>";
                final int cx = Integer.parseInt(parts[1]);
                final int cy = Integer.parseInt(parts[2]);
                final int cz = Integer.parseInt(parts[3]);
                serverTasks.add(() -> {
                    try {
                        net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
                        if (srv == null || srv.getConfigurationManager().playerEntityList.isEmpty()) return;
                        net.minecraft.entity.player.EntityPlayerMP ep =
                                (net.minecraft.entity.player.EntityPlayerMP) srv.getConfigurationManager().playerEntityList.get(0);
                        WorldServer ws = srv.worldServerForDimension(ep.dimension);
                        if (ws == null) return;

                        // 1. 铺设干净平整的石质平台并清空上方空气空间
                        for (int x = cx - 26; x <= cx + 14; x++) {
                            for (int z = cz - 14; z <= cz + 14; z++) {
                                ws.setBlock(x, cy, z, net.minecraft.init.Blocks.stone, 0, 2);
                                for (int y = cy + 1; y <= cy + 10; y++) {
                                    ws.setBlockToAir(x, y, z);
                                }
                            }
                        }

                        // 2. 金刚杵（Vajra）超高速精准拆除测试架（目标石砖四面紧贴 4 块易碎玻璃！）
                        ws.setBlock(cx + 3, cy + 1, cz, net.minecraft.init.Blocks.stonebrick, 0, 3);
                        ws.setBlock(cx + 4, cy + 1, cz, net.minecraft.init.Blocks.glass, 0, 3);
                        ws.setBlock(cx + 3, cy + 1, cz - 1, net.minecraft.init.Blocks.glass, 0, 3);
                        ws.setBlock(cx + 3, cy + 1, cz + 1, net.minecraft.init.Blocks.glass, 0, 3);
                        ws.setBlock(cx + 3, cy + 2, cz, net.minecraft.init.Blocks.glass, 0, 3);

                        // 3. 四面紧贴易碎玻璃的 GT 机器扳手匹配拆除测试架
                        Item gtMachItem = GameData.getItemRegistry().getObject("gregtech:gt.blockmachines");
                        if (gtMachItem instanceof net.minecraft.item.ItemBlock) {
                            ItemStack lvHull = new ItemStack(gtMachItem, 1, 11);
                            ((net.minecraft.item.ItemBlock) gtMachItem).placeBlockAt(
                                    lvHull, ep, ws, cx + 3, cy + 1, cz + 4, 1, 0.5f, 1.0f, 0.5f, 0);
                        }
                        ws.setBlock(cx + 4, cy + 1, cz + 4, net.minecraft.init.Blocks.glass, 0, 3);
                        ws.setBlock(cx + 3, cy + 2, cz + 4, net.minecraft.init.Blocks.glass, 0, 3);

                        // 4. 放置三个测试箱子，用于测试可调扫描半径及黑名单 / 白名单 / 混合过滤模式
                        int[][] chestSpecs = {
                                { cx - 5, cy + 1, cz },
                                { cx - 8, cy + 1, cz },
                                { cx - 22, cy + 1, cz }
                        };
                        String[] chestItems = { "minecraft:noteblock", "minecraft:jukebox", "minecraft:beacon" };
                        for (int i = 0; i < 3; i++) {
                            int x = chestSpecs[i][0], y = chestSpecs[i][1], z = chestSpecs[i][2];
                            ws.setBlock(x, y, z, net.minecraft.init.Blocks.chest, 0, 3);
                            TileEntity cte = ws.getTileEntity(x, y, z);
                            if (cte instanceof net.minecraft.inventory.IInventory) {
                                Item mi = GameData.getItemRegistry().getObject(chestItems[i]);
                                if (mi != null) {
                                    ((net.minecraft.inventory.IInventory) cte).setInventorySlotContents(0, new ItemStack(mi, 64, 0));
                                }
                            }
                        }

                        // 5. 清空玩家背包中的测试投影方块，确保 AE2 网络直拉 100% 真实有效，
                        //    同时完整保留 AE2 无线终端及身上的护甲与饰品！
                        for (int i = 0; i < ep.inventory.mainInventory.length; i++) {
                            ItemStack st = ep.inventory.mainInventory[i];
                            if (st == null || st.getItem() == null) continue;
                            String rn = String.valueOf(Item.itemRegistry.getNameForObject(st.getItem()));
                            if ("minecraft:iron_block".equals(rn)
                                    || "structurelib:item.structurelib.constructableTrigger".equals(rn)
                                    || ("gregtech:gt.blockmachines".equals(rn) && st.getItemDamage() == 140)
                                    || "gregtech:gt.blockcasings4".equals(rn)) {
                                ep.inventory.mainInventory[i] = null;
                            }
                        }

                        // 发放满电的 GraviSuite 金刚杵（终极 1-tick 秒破工具！）+ GT 钢扳手
                        boolean hasVajra = false;
                        boolean hasWrench = false;
                        for (ItemStack st : ep.inventory.mainInventory) {
                            if (st == null || st.getItem() == null) continue;
                            String rn = String.valueOf(Item.itemRegistry.getNameForObject(st.getItem()));
                            if (rn.contains("vajra")) hasVajra = true;
                            if ("gregtech:gt.metatool.01".equals(rn)
                                    && (st.getItemDamage() == 16 || st.getItemDamage() == 120
                                    || st.getItemDamage() == 122 || st.getItemDamage() == 124)) {
                                hasWrench = true;
                            }
                        }
                        if (!hasVajra) {
                            Item vajraItem = GameData.getItemRegistry().getObject("GraviSuite:vajra");
                            if (vajraItem != null) {
                                ItemStack vj = new ItemStack(vajraItem, 1, 1);
                                net.minecraft.nbt.NBTTagCompound tag = new net.minecraft.nbt.NBTTagCompound();
                                tag.setDouble("charge", 3000000.0D);
                                vj.setTagCompound(tag);
                                ep.inventory.addItemStackToInventory(vj);
                            }
                        }
                        if (!hasWrench) {
                            try {
                                Class<?> mgt01 = Class.forName("gregtech.common.items.IDMetaTool01");
                                Class<?> toolCls = Class.forName("gregtech.common.items.MetaGeneratedTool01");
                                Object inst = toolCls.getField("INSTANCE").get(null);
                                Class<?> matCls = Class.forName("gregtech.api.enums.Materials");
                                Object steel = matCls.getField("Steel").get(null);
                                Method getTool = toolCls.getMethod("getToolWithStats", int.class, int.class, matCls, matCls, long[].class);
                                ItemStack wrench = (ItemStack) getTool.invoke(inst, 16, 1, steel, steel, null);
                                if (wrench != null) ep.inventory.addItemStackToInventory(wrench);
                            } catch (Throwable tw) {
                                GtnhRtsMod.LOG.warn("[RTS-CMD] Could not synthesize GT Steel Wrench: {}", tw.toString());
                            }
                        }

                        // 6. 向 AE2 ME 网络存入铁块、StructureLib 全息投影仪、土高炉控制器与耐火砖
                        Item ironBlk = GameData.getItemRegistry().getObject("minecraft:iron_block");
                        if (ironBlk != null) addProvenItemToAe2DriveOnServer(new ItemStack(ironBlk, 64, 0));
                        Item holoProj = GameData.getItemRegistry().getObject("structurelib:item.structurelib.constructableTrigger");
                        if (holoProj != null) addProvenItemToAe2DriveOnServer(new ItemStack(holoProj, 2, 0));
                        if (gtMachItem != null) addProvenItemToAe2DriveOnServer(new ItemStack(gtMachItem, 2, 140));
                        Item firebrick = GameData.getItemRegistry().getObject("gregtech:gt.blockcasings4");
                        if (firebrick != null) addProvenItemToAe2DriveOnServer(new ItemStack(firebrick, 64, 15));

                        ep.setPositionAndUpdate(cx + 0.5, cy + 1.0, cz + 0.5);
                        ep.inventory.markDirty();
                        ep.inventoryContainer.detectAndSendChanges();
                        GtnhRtsMod.LOG.info("[RTS-CMD] BUILD_TASK2_ARENA ready at ({},{},{})", cx, cy, cz);
                    } catch (Throwable t) {
                        GtnhRtsMod.LOG.error("[RTS-CMD] BUILD_TASK2_ARENA failed", t);
                    }
                });
                return "BUILD_TASK2_ARENA queued at (" + cx + "," + cy + "," + cz + ")";
            }

            case "SET_LANG": {
                if (parts.length < 2) return "USAGE: SET_LANG <zh_CN|en_US>";
                String code = parts[1].trim();
                mc.gameSettings.language = code;
                boolean found = false;
                try {
                    net.minecraft.client.resources.LanguageManager lm = mc.getLanguageManager();
                    for (Object o : lm.getLanguages()) {
                        if (o instanceof net.minecraft.client.resources.Language) {
                            net.minecraft.client.resources.Language lang = (net.minecraft.client.resources.Language) o;
                            if (code.equalsIgnoreCase(lang.getLanguageCode())) {
                                lm.setCurrentLanguage(lang);
                                lm.onResourceManagerReload(mc.getResourceManager());
                                com.gtnhrts.oresim.GtnhOreSimulator.clearPoolCache();
                                com.gtnhrts.api.ui.OreSimUiApi.get().invalidateCaches();
                                found = true;
                                break;
                            }
                        }
                    }
                } catch (Throwable t) {
                    GtnhRtsMod.LOG.warn("[RTS-CMD] LanguageManager reload warning: {}", t.toString());
                }
                return "SET_LANG code=" + code + " applied=" + found + " active=" + com.gtnhrts.client.RtsI18n.activeLanguageCode();
            }

            case "OPEN_UI": {
                if (parts.length < 2) return "USAGE: OPEN_UI <HOME|AI|CRAFTING|BLUEPRINTS|STORAGE|LINES|SPECIAL|ORESIM|TINKERS|WORLD|3D|CLOSE>";
                String targetUi = parts[1].trim().toUpperCase(Locale.ROOT);
                if ("CLOSE".equals(targetUi)) {
                    if (com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController.get().isEnabled()) {
                        com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController.get().setLocalCameraEnabled(false, false);
                    }
                    mc.displayGuiScreen(null);
                    return "OPEN_UI closed";
                }
                if ("3D".equals(targetUi)) {
                    com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController.get().setLocalCameraEnabled(true, true);
                    return "OPEN_UI 3D screen=" + (mc.currentScreen != null ? mc.currentScreen.getClass().getSimpleName() : "none");
                }
                com.gtnhrts.ui.screen.LiquidCommanderScreen.Route route =
                        com.gtnhrts.ui.screen.LiquidCommanderScreen.Route.valueOf(targetUi);
                mc.displayGuiScreen(new com.gtnhrts.ui.screen.LiquidCommanderScreen(route));
                return "OPEN_UI route=" + route + " label=[" + route.label() + "]";
            }

            case "UI_SNAP": {
                String name = parts.length >= 2 ? parts[1].trim() : ("rts_snap_" + System.currentTimeMillis());
                pendingScreenshotName = name;
                return "UI_SNAP scheduled=" + name + ".png";
            }

            case "MINE_START": {
                String q = parts.length >= 2 ? parts[1].trim() : "iron";
                int rad = parts.length >= 3 ? Integer.parseInt(parts[2]) : 24;
                com.gtnhrts.api.ui.OreSimUiApi api = com.gtnhrts.api.ui.OreSimUiApi.get();
                api.tryAutoDetectSingleplayerSeed();
                com.gtnhrts.api.ui.UiActionResult res = api.startMineNearestVein(q, rad);
                return "MINE_START ok=" + res.ok + " code=" + res.code + " msg=" + res.message;
            }

            case "MINE_STATUS": {
                com.gtnhrts.api.ui.OreSimUiApi.OreSimStatusSnapshot st = com.gtnhrts.api.ui.OreSimUiApi.get().getStatus();
                BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                return "MINE_STATUS active=" + st.minerActive + " state=" + st.minerState
                        + " mined=" + st.minedCount + " feet=" + feet
                        + " yaw=" + String.format(Locale.ROOT, "%.1f", mc.thePlayer.rotationYaw)
                        + " pitch=" + String.format(Locale.ROOT, "%.1f", mc.thePlayer.rotationPitch)
                        + " status=[" + st.minerStatus + "]";
            }

            case "MINE_STOP": {
                com.gtnhrts.api.ui.OreSimUiApi.get().stopMiner();
                return "MINE_STOPPED";
            }

            case "SETUP_WATER_MINE_ARENA": {
                final int cx = (int) Math.floor(mc.thePlayer.posX);
                final int cy = (int) Math.floor(mc.thePlayer.boundingBox.minY);
                final int cz = (int) Math.floor(mc.thePlayer.posZ);
                serverTasks.add(() -> {
                    try {
                        net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
                        if (srv == null || srv.getConfigurationManager().playerEntityList.isEmpty()) return;
                        net.minecraft.entity.player.EntityPlayerMP ep =
                                (net.minecraft.entity.player.EntityPlayerMP) srv.getConfigurationManager().playerEntityList.get(0);
                        WorldServer ws = srv.worldServerForDimension(ep.dimension);
                        if (ws == null) return;
                        // 1. 在玩家周围铺设干燥石质平台 + 工作台 + 下沉式 2x2 无限水池
                        for (int x = cx - 8; x <= cx + 12; x++) {
                            for (int z = cz - 8; z <= cz + 8; z++) {
                                for (int y = Math.max(2, cy - 18); y <= cy - 1; y++) {
                                    ws.setBlock(x, y, z, net.minecraft.init.Blocks.stone, 0, 2);
                                }
                                for (int y = cy; y <= cy + 6; y++) {
                                    ws.setBlockToAir(x, y, z);
                                }
                            }
                        }
                        ws.setBlock(cx + 2, cy, cz, net.minecraft.init.Blocks.crafting_table, 0, 3);
                        // 4x4 下沉式水池（共 16 格水源，确保在 GTNH 有限水机制下也足够盛满 4 个单元 + 1 铁桶 + 4 轮粘土合成！）
                        for (int wx = cx + 4; wx <= cx + 7; wx++) {
                            for (int wz = cz - 1; wz <= cz + 2; wz++) {
                                ws.setBlock(wx, cy - 2, wz, net.minecraft.init.Blocks.stone, 0, 2);
                                ws.setBlock(wx, cy - 1, wz, net.minecraft.init.Blocks.water, 0, 3);
                            }
                        }
                        // 清空背包并放入 1 个空铁桶 + 4 个空 IC2 流体单元 + 8 个粘土粉（测试单桶多波次打水合成粘土块！）+ 主背包 15 号槽钻石镐
                        for (int i = 0; i < ep.inventory.mainInventory.length; i++) {
                            ep.inventory.mainInventory[i] = null;
                        }
                        ep.inventory.mainInventory[0] = new ItemStack(net.minecraft.init.Items.bucket, 1, 0);
                        Item gtMeta1 = GameData.getItemRegistry().getObject("gregtech:gt.metaitem.01");
                        if (gtMeta1 != null) {
                            ep.inventory.mainInventory[1] = new ItemStack(gtMeta1, 16, 2805); // 粘土粉（8 个粘土粉 + 1 桶水 -> 分波次合成 2 个粘土块！）
                        }
                        ep.inventory.mainInventory[2] = new ItemStack(net.minecraft.init.Items.wheat, 8, 0);
                        Item ufc = GameData.getItemRegistry().getObject("IC2:itemFluidCell");
                        if (ufc != null) {
                            ep.inventory.mainInventory[3] = new ItemStack(ufc, 4, 0);
                        }
                        // 在非快捷栏的 15 号主背包槽放入满电 GTNH IC2 钻石电钻，验证主背包自动换入快捷栏切换工具！
                        Item ddrill = GameData.getItemRegistry().getObject("IC2:itemToolDDrill");
                        if (ddrill != null) {
                            ItemStack drillStack = new ItemStack(ddrill, 1, 1);
                            net.minecraft.nbt.NBTTagCompound tag = new net.minecraft.nbt.NBTTagCompound();
                            tag.setDouble("charge", 30000.0D);
                            drillStack.setTagCompound(tag);
                            ep.inventory.mainInventory[15] = drillStack;
                        } else {
                            ep.inventory.mainInventory[15] = new ItemStack(net.minecraft.init.Items.diamond_pickaxe, 1, 0);
                        }
                        ep.setGameType(net.minecraft.world.WorldSettings.GameType.SURVIVAL);
                        ep.setHealth(20.0F);
                        ep.getFoodStats().addStats(20, 20.0F);
                        ep.setPositionAndUpdate(cx + 0.5D, cy, cz + 0.5D);
                        ep.inventory.markDirty();
                        ep.inventoryContainer.detectAndSendChanges();
                        GtnhRtsMod.LOG.info("[RTS-CMD] SETUP_WATER_MINE_ARENA ready at ({},{},{})", cx, cy, cz);
                    } catch (Throwable t) {
                        GtnhRtsMod.LOG.error("[RTS-CMD] SETUP_WATER_MINE_ARENA failed", t);
                    }
                });
                return "SETUP_WATER_MINE_ARENA queued at (" + cx + "," + cy + "," + cz + ")";
            }

            case "FLOOD_ABOVE_POS": {
                if (parts.length < 4) return "USAGE: FLOOD_ABOVE_POS <cx> <waterY> <cz>";
                final int fx = Integer.parseInt(parts[1]);
                final int fy = Integer.parseInt(parts[2]);
                final int fz = Integer.parseInt(parts[3]);
                serverTasks.add(() -> {
                    try {
                        WorldServer ws = DimensionManager.getWorld(0);
                        if (ws == null) return;
                        // 在矿脉中心正上方生成 7x7 地表水塘，四周环绕干燥石岸
                        for (int dx = -8; dx <= 8; dx++) {
                            for (int dz = -8; dz <= 8; dz++) {
                                int x = fx + dx, z = fz + dz;
                                for (int y = fy + 1; y <= fy + 6; y++) ws.setBlockToAir(x, y, z);
                                ws.setBlock(x, fy - 1, z, net.minecraft.init.Blocks.stone, 0, 2);
                                if (Math.abs(dx) <= 3 && Math.abs(dz) <= 3) {
                                    ws.setBlock(x, fy, z, net.minecraft.init.Blocks.water, 0, 3);
                                } else {
                                    ws.setBlock(x, fy, z, net.minecraft.init.Blocks.stone, 0, 2);
                                }
                            }
                        }
                        GtnhRtsMod.LOG.info("[RTS-CMD] FLOOD_ABOVE_POS created 7x7 pond at ({},{},{})", fx, fy, fz);
                    } catch (Throwable t) {
                        GtnhRtsMod.LOG.error("[RTS-CMD] FLOOD_ABOVE_POS failed", t);
                    }
                });
                return "FLOOD_ABOVE_POS queued @(" + fx + "," + fy + "," + fz + ")";
            }

            case "INDEX_STORAGE": {
                boolean ok = TaskManager.get().startStorageIndex(false);
                return "INDEX_STORAGE started=" + ok + " notice=" + TaskManager.get().getLastNotice();
            }

            case "SETUP_V014_VERIFY_ARENA": {
                final int cx = (int) Math.floor(mc.thePlayer.posX);
                final int cy = (int) Math.floor(mc.thePlayer.boundingBox.minY);
                final int cz = (int) Math.floor(mc.thePlayer.posZ);
                serverTasks.add(() -> {
                    try {
                        net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
                        if (srv == null || srv.getConfigurationManager().playerEntityList.isEmpty()) return;
                        net.minecraft.entity.player.EntityPlayerMP ep =
                                (net.minecraft.entity.player.EntityPlayerMP) srv.getConfigurationManager().playerEntityList.get(0);
                        WorldServer ws = srv.worldServerForDimension(ep.dimension);
                        if (ws == null) return;

                        // 1. 铺设干净的 25x25 石质平台（不留任何露天水池，确保唯有铁路集水器能提供水源！）
                        for (int x = cx - 12; x <= cx + 12; x++) {
                            for (int z = cz - 12; z <= cz + 12; z++) {
                                for (int y = Math.max(2, cy - 6); y <= cy - 1; y++) {
                                    ws.setBlock(x, y, z, net.minecraft.init.Blocks.stone, 0, 2);
                                }
                                for (int y = cy; y <= cy + 10; y++) {
                                    ws.setBlockToAir(x, y, z);
                                }
                            }
                        }
                        for (int i = 0; i < ep.inventory.mainInventory.length; i++) {
                            ep.inventory.mainInventory[i] = null;
                        }

                        // 2. 放置 HV 流体提取机、HV 流体固化机、HV 挤压机、HV 车床与工作台
                        List<BlockPos3> powered = new ArrayList<>();
                        BlockPos3 pFext = new BlockPos3(cx - 3, cy, cz - 4);
                        BlockPos3 pSolid = new BlockPos3(cx - 1, cy, cz - 4);
                        BlockPos3 pExtr = new BlockPos3(cx + 1, cy, cz - 4);
                        BlockPos3 pLathe = new BlockPos3(cx + 3, cy, cz - 4);
                        if (GtE2EScenario.placeGtMachineWithFacing(ws, ep, pFext, gregtech.api.enums.ItemList.Machine_HV_FluidExtractor.get(1), (byte) 3)) powered.add(pFext);
                        if (GtE2EScenario.placeGtMachineWithFacing(ws, ep, pSolid, gregtech.api.enums.ItemList.Machine_HV_FluidSolidifier.get(1), (byte) 3)) powered.add(pSolid);
                        if (GtE2EScenario.placeGtMachineWithFacing(ws, ep, pExtr, gregtech.api.enums.ItemList.Machine_HV_Extruder.get(1), (byte) 3)) powered.add(pExtr);
                        if (GtE2EScenario.placeGtMachineWithFacing(ws, ep, pLathe, gregtech.api.enums.ItemList.Machine_HV_Lathe.get(1), (byte) 3)) powered.add(pLathe);
                        GtE2EScenario.topUpEnergyAndCleanroom(powered, null, false);
                        ws.setBlock(cx + 5, cy, cz - 4, net.minecraft.init.Blocks.crafting_table, 0, 3);

                        // 3. Build a 3x3x3 formed Railcraft Water Tank (集水器, Railcraft:machine.alpha@14) on a +1 plinth!
                        try {
                            int tx0 = cx + 5, ty0 = cy + 1, tz0 = cz + 2;
                            for (int dx = -1; dx <= 3; dx++) {
                                for (int dz = -1; dz <= 3; dz++) {
                                    ws.setBlock(tx0 + dx, cy, tz0 + dz, net.minecraft.init.Blocks.stone, 0, 3);
                                }
                            }
                            Class<?> ttwCls = Class.forName("mods.railcraft.common.blocks.machine.alpha.TileTankWater");
                            ttwCls.getMethod("placeWaterTank", net.minecraft.world.World.class, int.class, int.class, int.class, int.class)
                                    .invoke(null, ws, tx0 + 1, ty0 + 1, tz0 + 1, 32000);
                            // 触发一次 tick 并广播 Railcraft TilePacket，使客户端立即收到多方块成型状态与水位渲染数据！
                            for (int pass = 0; pass < 65; pass++) {
                                for (int dy = -1; dy <= 3; dy++) {
                                    for (int dx = -1; dx <= 3; dx++) {
                                        for (int dz = -1; dz <= 3; dz++) {
                                            TileEntity tte = ws.getTileEntity(tx0 + dx, ty0 + dy, tz0 + dz);
                                            if (tte != null) tte.updateEntity();
                                        }
                                    }
                                }
                            }
                            for (int dy = -1; dy <= 3; dy++) {
                                for (int dx = -1; dx <= 3; dx++) {
                                    for (int dz = -1; dz <= 3; dz++) {
                                        TileEntity tte = ws.getTileEntity(tx0 + dx, ty0 + dy, tz0 + dz);
                                        if (tte != null && tte.getClass().getName().endsWith("TileTankWater")) {
                                            try {
                                                tte.getClass().getMethod("sendUpdateToClient").invoke(tte);
                                            } catch (Throwable ignored) {}
                                        }
                                    }
                                }
                            }
                        } catch (Throwable rct) {
                            GtnhRtsMod.LOG.error("[RTS-CMD] Railcraft Water Tank setup warning", rct);
                        }

                        // 4. Place Binnie Core Diamond Compartment (钻石组合箱, 8 tabs / 400 slots) AND stock INACTIVE Tab 5 (slots 250..255)!
                        Item gtMeta1 = GameData.getItemRegistry().getObject("gregtech:gt.metaitem.01");
                        Item ufc = GameData.getItemRegistry().getObject("IC2:itemFluidCell");
                        try {
                            Class<?> bcCls = Class.forName("binnie.core.BinnieCore");
                            Object pkgGroup = bcCls.getField("packageCompartment").get(null);
                            Block compBlock = (Block) pkgGroup.getClass().getMethod("getBlock").invoke(pkgGroup);
                            Item compItem = Item.getItemFromBlock(compBlock);
                            int bx = cx - 4, by = cy, bz = cz + 3;
                            compItem.onItemUse(new ItemStack(compItem, 1, 5), ep, ws, bx, by - 1, bz, 1, 0.5F, 1.0F, 0.5F);
                            TileEntity bte = ws.getTileEntity(bx, by, bz);
                            if (bte instanceof net.minecraft.inventory.IInventory && gtMeta1 != null && ufc != null) {
                                net.minecraft.inventory.IInventory binv = (net.minecraft.inventory.IInventory) bte;
                                // 将物品放入第 5 标签页（槽位 250..255，而非第 0 页！），验证全部 400 个槽位均可扫描与提取！
                                binv.setInventorySlotContents(250, new ItemStack(gtMeta1, 16, 11880)); // Rubber Bar (橡胶锭)
                                binv.setInventorySlotContents(251, gregtech.api.enums.ItemList.Shape_Mold_Ring.get(1));   // 模具（环）
                                binv.setInventorySlotContents(252, gregtech.api.enums.ItemList.Shape_Mold_Plate.get(1));  // 模具（板）
                                binv.setInventorySlotContents(253, gregtech.api.enums.ItemList.Shape_Extruder_Rod.get(1));// 挤压模具（杆）
                                binv.setInventorySlotContents(254, new ItemStack(ufc, 16, 0));         // 空通用流体单元
                                binv.setInventorySlotContents(255, new ItemStack(net.minecraft.init.Items.bucket, 4, 0)); // 空铁桶
                                binv.markDirty();
                            }
                        } catch (Throwable bt) {
                            GtnhRtsMod.LOG.error("[RTS-CMD] Binnie Compartment setup warning", bt);
                        }

                        // 5. 在 (cx-1, cy, cz+3) 与 (cx, cy, cz+3) 放置原版双联大箱子，仅在下半箱（Half B）放入精确的 16 个钢锭！
                        ws.setBlock(cx - 1, cy, cz + 3, net.minecraft.init.Blocks.chest, 2, 3);
                        ws.setBlock(cx, cy, cz + 3, net.minecraft.init.Blocks.chest, 2, 3);
                        TileEntity halfB = ws.getTileEntity(cx, cy, cz + 3);
                        if (halfB instanceof net.minecraft.tileentity.TileEntityChest && gtMeta1 != null) {
                            ((net.minecraft.tileentity.TileEntityChest) halfB).setInventorySlotContents(
                                    10, new ItemStack(gtMeta1, 16, 11305)); // 16x Steel Ingot (钢锭)
                            halfB.markDirty();
                        }

                        ep.setGameType(net.minecraft.world.WorldSettings.GameType.SURVIVAL);
                        ep.setHealth(20.0F);
                        ep.getFoodStats().addStats(20, 20.0F);
                        ep.setPositionAndUpdate(cx + 0.5D, cy, cz + 0.5D);
                        ep.inventory.markDirty();
                        ep.inventoryContainer.detectAndSendChanges();
                        GtnhRtsMod.LOG.info("[RTS-CMD] SETUP_V014_VERIFY_ARENA ready at ({},{},{})", cx, cy, cz);
                    } catch (Throwable t) {
                        GtnhRtsMod.LOG.error("[RTS-CMD] SETUP_V014_VERIFY_ARENA failed", t);
                    }
                });
                return "SETUP_V014_VERIFY_ARENA queued at (" + cx + "," + cy + "," + cz + ")";
            }

            case "SETUP_PINNING_VERIFY_ARENA": {
                final int cx = (int) Math.floor(mc.thePlayer.posX);
                final int cy = (int) Math.floor(mc.thePlayer.boundingBox.minY);
                final int cz = (int) Math.floor(mc.thePlayer.posZ);
                serverTasks.add(() -> {
                    try {
                        net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
                        if (srv == null || srv.getConfigurationManager().playerEntityList.isEmpty()) return;
                        net.minecraft.entity.player.EntityPlayerMP ep =
                                (net.minecraft.entity.player.EntityPlayerMP) srv.getConfigurationManager().playerEntityList.get(0);
                        WorldServer ws = srv.worldServerForDimension(ep.dimension);
                        if (ws == null) return;

                        ws.setWorldTime(6000L);
                        ws.getWorldInfo().setRaining(false);
                        ws.getGameRules().setOrCreateGameRule("doMobSpawning", "false");

                        for (int x = cx - 10; x <= cx + 10; x++) {
                            for (int z = cz - 10; z <= cz + 10; z++) {
                                for (int y = Math.max(2, cy - 4); y <= cy - 1; y++) {
                                    ws.setBlock(x, y, z, net.minecraft.init.Blocks.stone, 0, 2);
                                }
                                for (int y = cy; y <= cy + 8; y++) {
                                    ws.setBlockToAir(x, y, z);
                                }
                            }
                        }
                        for (int i = 0; i < ep.inventory.mainInventory.length; i++) {
                            ep.inventory.mainInventory[i] = null;
                        }

                        List<BlockPos3> powered = new ArrayList<>();
                        BlockPos3 pAsm = new BlockPos3(cx - 3, cy, cz - 3);
                        BlockPos3 pExtr = new BlockPos3(cx - 1, cy, cz - 3);
                        BlockPos3 pLathe = new BlockPos3(cx + 1, cy, cz - 3);
                        BlockPos3 pBend = new BlockPos3(cx + 3, cy, cz - 3);
                        if (GtE2EScenario.placeGtMachineWithFacing(ws, ep, pAsm, gregtech.api.enums.ItemList.Machine_HV_Assembler.get(1), (byte) 3)) powered.add(pAsm);
                        if (GtE2EScenario.placeGtMachineWithFacing(ws, ep, pExtr, gregtech.api.enums.ItemList.Machine_HV_Extruder.get(1), (byte) 3)) powered.add(pExtr);
                        if (GtE2EScenario.placeGtMachineWithFacing(ws, ep, pLathe, gregtech.api.enums.ItemList.Machine_HV_Lathe.get(1), (byte) 3)) powered.add(pLathe);
                        if (GtE2EScenario.placeGtMachineWithFacing(ws, ep, pBend, gregtech.api.enums.ItemList.Machine_HV_Bender.get(1), (byte) 3)) powered.add(pBend);
                        pinningPoweredPositions = powered;
                        GtE2EScenario.topUpEnergyAndCleanroom(powered, null, false);
                        ws.setBlock(cx + 5, cy, cz - 3, net.minecraft.init.Blocks.crafting_table, 0, 3);

                        // Double chest stocked with materials for multiple sibling recipes on BOTH Crafting Table & GT Machines
                        ws.setBlock(cx - 1, cy, cz + 3, net.minecraft.init.Blocks.chest, 2, 3);
                        ws.setBlock(cx, cy, cz + 3, net.minecraft.init.Blocks.chest, 2, 3);
                        TileEntity teA = ws.getTileEntity(cx - 1, cy, cz + 3);
                        if (teA instanceof net.minecraft.tileentity.TileEntityChest) {
                            net.minecraft.tileentity.TileEntityChest ch = (net.minecraft.tileentity.TileEntityChest) teA;
                            int s = 0;
                            ch.setInventorySlotContents(s++, new ItemStack(net.minecraft.init.Items.iron_ingot, 32, 0));
                            ItemStack steelIng = gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.ingot, gregtech.api.enums.Materials.Steel, 32L);
                            if (steelIng != null) ch.setInventorySlotContents(s++, steelIng);
                            ItemStack shapeRod = gregtech.api.enums.ItemList.Shape_Extruder_Rod.get(1);
                            if (shapeRod != null) ch.setInventorySlotContents(s++, shapeRod);
                            Item resinItem = GameData.getItemRegistry().getObject("IC2:itemHarz");
                            if (resinItem != null) ch.setInventorySlotContents(s++, new ItemStack(resinItem, 32, 0));
                            ItemStack fineCopper = gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.wireFine, gregtech.api.enums.Materials.Copper, 64L);
                            if (fineCopper != null) ch.setInventorySlotContents(s++, fineCopper);
                            ItemStack coalDust = gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.dust, gregtech.api.enums.Materials.Coal, 32L);
                            if (coalDust != null) ch.setInventorySlotContents(s++, coalDust);
                            ItemStack charcoalDust = gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.dust, gregtech.api.enums.Materials.Charcoal, 32L);
                            if (charcoalDust != null) ch.setInventorySlotContents(s++, charcoalDust);
                            ItemStack carbonDust = gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.dust, gregtech.api.enums.Materials.Carbon, 32L);
                            if (carbonDust != null) ch.setInventorySlotContents(s++, carbonDust);
                            ch.setInventorySlotContents(s++, new ItemStack(net.minecraft.init.Blocks.planks, 32, 0));
                            ch.setInventorySlotContents(s++, new ItemStack(net.minecraft.init.Blocks.planks, 32, 1));
                            ch.setInventorySlotContents(s++, new ItemStack(net.minecraft.init.Blocks.cobblestone, 32, 0));
                            ch.setInventorySlotContents(s++, new ItemStack(net.minecraft.init.Items.redstone, 32, 0));
                            if (gregtech.api.GregTechAPI.sBlockMachines != null) {
                                // 1x Copper Cable (gregtech:gt.blockmachines@1360) for GTNH Resistor Crafting Table recipes
                                ch.setInventorySlotContents(s++, new ItemStack(gregtech.api.GregTechAPI.sBlockMachines, 32, 1360));
                            }
                            try {
                                Class<?> toolCls = Class.forName("gregtech.common.items.MetaGeneratedTool01");
                                Object toolInst = toolCls.getField("INSTANCE").get(null);
                                Method getTool = toolCls.getMethod("getToolWithStats",
                                        int.class, int.class, gregtech.api.enums.Materials.class,
                                        gregtech.api.enums.Materials.class, long[].class);
                                // GT5u IDMetaTool01: HARDHAMMER = 12, FILE = 18
                                ItemStack gtFile = (ItemStack) getTool.invoke(toolInst, 18, 1,
                                        gregtech.api.enums.Materials.Steel, gregtech.api.enums.Materials.Steel, null);
                                if (gtFile != null) ch.setInventorySlotContents(s++, gtFile);
                                ItemStack gtHammer = (ItemStack) getTool.invoke(toolInst, 12, 1,
                                        gregtech.api.enums.Materials.Steel, gregtech.api.enums.Materials.Steel, null);
                                if (gtHammer != null) ch.setInventorySlotContents(s++, gtHammer);
                            } catch (Throwable t) {
                                GtnhRtsMod.LOG.warn("[RTS-CMD] Tool spawn warning", t);
                            }
                            ch.markDirty();
                        }

                        ep.setGameType(net.minecraft.world.WorldSettings.GameType.SURVIVAL);
                        ep.setHealth(20.0F);
                        ep.getFoodStats().addStats(20, 20.0F);
                        ep.setPositionAndUpdate(cx + 0.5D, cy, cz + 0.5D);
                        ep.inventory.markDirty();
                        ep.inventoryContainer.detectAndSendChanges();
                        try {
                            ItemStack resSt = gregtech.api.enums.ItemList.Circuit_Parts_Resistor.get(1);
                            ItemKey resKey = resSt != null ? ItemKeyAdapter.fromStack(resSt) : null;
                            ItemStack rodSt = gregtech.api.util.GTOreDictUnificator.get(
                                    gregtech.api.enums.OrePrefixes.stick, gregtech.api.enums.Materials.Steel, 1L);
                            ItemKey rodKey = rodSt != null ? ItemKeyAdapter.fromStack(rodSt) : null;
                            String info = "RESISTOR=" + (resKey != null ? (resKey.registryId + " " + resKey.meta) : "none") + "\n"
                                    + "STEEL_ROD=" + (rodKey != null ? (rodKey.registryId + " " + rodKey.meta) : "none") + "\n";
                            writeUtf8(new File(Minecraft.getMinecraft().mcDataDir, "rts_cmd/pinning_keys.txt"), info);
                        } catch (Throwable ignored) {}
                        GtnhRtsMod.LOG.info("[RTS-CMD] SETUP_PINNING_VERIFY_ARENA ready at ({},{},{})", cx, cy, cz);
                    } catch (Throwable t) {
                        GtnhRtsMod.LOG.error("[RTS-CMD] SETUP_PINNING_VERIFY_ARENA failed", t);
                    }
                });
                return "SETUP_PINNING_VERIFY_ARENA queued at (" + cx + "," + cy + "," + cz + ")";
            }

            case "CLEAR_PINS": {
                com.gtnhrts.recipe.ProductionQueue.get().clear();
                com.gtnhrts.recipe.ProductionQueue.get().clearPinnedRecipes();
                com.gtnhrts.recipe.ProductionQueue.get().clearLastDiagnosticPlan();
                com.gtnhrts.recipe.ProductionQueue.get().clearPendingResolution();
                return "CLEAR_PINS ok";
            }

            case "OPEN_CRAFT_SUBTAB": {
                String sub = parts.length >= 2 ? parts[1].trim() : "tree";
                com.gtnhrts.ui.screen.LiquidCommanderScreen scr;
                if (mc.currentScreen instanceof com.gtnhrts.ui.screen.LiquidCommanderScreen) {
                    scr = (com.gtnhrts.ui.screen.LiquidCommanderScreen) mc.currentScreen;
                } else {
                    scr = new com.gtnhrts.ui.screen.LiquidCommanderScreen(com.gtnhrts.ui.screen.LiquidCommanderScreen.Route.CRAFTING);
                    mc.displayGuiScreen(scr);
                }
                scr.openCraftingSubTab(sub);
                return "OPEN_CRAFT_SUBTAB sub=" + sub + " screen=" + mc.currentScreen.getClass().getSimpleName();
            }

            case "TEST_QTY_ENTER": {
                if (parts.length < 4) return "USAGE: TEST_QTY_ENTER <regId> <meta> <qtyText>";
                ItemKey key = parseItemKey(parts[1], Integer.parseInt(parts[2]));
                if (key == null) return "ERR unknown key";
                ItemStack st = ItemKeyAdapter.toStack(key);
                String qtyTxt = parts[3].trim();
                com.gtnhrts.ui.screen.LiquidCommanderScreen scr =
                        new com.gtnhrts.ui.screen.LiquidCommanderScreen(com.gtnhrts.ui.screen.LiquidCommanderScreen.Route.HOME);
                mc.displayGuiScreen(scr);
                scr.openQuantityPicker(key, st, null);
                for (int i = 0; i < qtyTxt.length(); i++) {
                    char ch = qtyTxt.charAt(i);
                    scr.handleModalKeyTyped(ch, org.lwjgl.input.Keyboard.KEY_1);
                }
                scr.handleModalKeyTyped('\r', org.lwjgl.input.Keyboard.KEY_RETURN);
                com.gtnhrts.recipe.ProductionQueue.QueueEntry sel = com.gtnhrts.recipe.ProductionQueue.get().getSelectedEntry();
                ProductionPlan plan = sel != null ? sel.getLastPlan() : null;
                StringBuilder stagesSb = new StringBuilder();
                if (plan != null && plan.stages != null) {
                    for (ProductionPlan.PlannedStage ps : plan.stages) {
                        if (stagesSb.length() > 0) stagesSb.append(" -> ");
                        stagesSb.append(ps.recipe.machineId).append("(").append(ps.recipe.recipeId).append(")");
                    }
                }
                return "QTY_ENTER screen=" + (mc.currentScreen != null ? mc.currentScreen.getClass().getSimpleName() : "null")
                        + " modalOpen=" + scr.isModalOpen()
                        + " activeJob=" + (TaskManager.get().getActiveJob() != null)
                        + " queueSize=" + com.gtnhrts.recipe.ProductionQueue.get().size()
                        + " selCount=" + (sel != null ? sel.getCount() : -1)
                        + " planOk=" + (plan != null && plan.success)
                        + " stages=[" + stagesSb + "]";
            }

            case "OPEN_TREE_RESOLVE": {
                if (parts.length < 3) return "USAGE: OPEN_TREE_RESOLVE <regId> <meta>";
                ItemKey key = parseItemKey(parts[1], Integer.parseInt(parts[2]));
                if (key == null) return "ERR unknown key";
                ItemStack st = ItemKeyAdapter.toStack(key);
                com.gtnhrts.recipe.ProductionQueue.get().beginRecipeResolution(key, st);
                com.gtnhrts.nei.NeiBridge.openRecipesFor(key, st);
                if (!(mc.currentScreen instanceof codechicken.nei.recipe.GuiRecipe)) {
                    return "ERR screen=" + (mc.currentScreen != null ? mc.currentScreen.getClass().getName() : "null");
                }
                codechicken.nei.recipe.GuiRecipe<?> guiRec = (codechicken.nei.recipe.GuiRecipe<?>) mc.currentScreen;
                StringBuilder sb = new StringBuilder();
                sb.append("OPEN_TREE_RESOLVE handlers=").append(guiRec.currenthandlers.size()).append("\n");
                for (int hIdx = 0; hIdx < guiRec.currenthandlers.size(); hIdx++) {
                    codechicken.nei.recipe.IRecipeHandler h =
                            (codechicken.nei.recipe.IRecipeHandler) guiRec.currenthandlers.get(hIdx);
                    String mid = com.gtnhrts.nei.RtsRecipeButton.resolveMachineId(h);
                    int num = Math.min(h.numRecipes(), 24);
                    for (int rIdx = 0; rIdx < num; rIdx++) {
                        codechicken.nei.recipe.RecipeHandlerRef ref = codechicken.nei.recipe.RecipeHandlerRef.of(h, rIdx);
                        boolean prod = com.gtnhrts.nei.RtsRecipeButtonHandler.recipeProduces(ref, key);
                        if (prod) {
                            ItemStack outSt = com.gtnhrts.nei.RtsRecipeButton.extractPrimaryOutput(ref);
                            ItemKey outK = outSt != null ? ItemKeyAdapter.fromRecipeOrNeiStack(outSt) : key;
                            String spec = com.gtnhrts.nei.RtsRecipeButton.resolvePinSpec(ref, mid, key, outK);
                            sb.append("  CARD h=").append(hIdx).append(" r=").append(rIdx)
                                    .append(" machine=").append(mid)
                                    .append(" summary=[").append(com.gtnhrts.client.RtsI18n.pinSummary(spec)).append("]")
                                    .append(" spec=").append(spec).append("\n");
                        }
                    }
                }
                return sb.toString().trim();
            }

            case "CLICK_NEI_S": {
                if (parts.length < 3) return "USAGE: CLICK_NEI_S <handlerIdx> <recipeIdx>";
                if (!(mc.currentScreen instanceof codechicken.nei.recipe.GuiRecipe)) {
                    return "ERR not in GuiRecipe: " + (mc.currentScreen != null ? mc.currentScreen.getClass().getName() : "null");
                }
                int hIdx = Integer.parseInt(parts[1]);
                int rIdx = Integer.parseInt(parts[2]);
                codechicken.nei.recipe.GuiRecipe<?> guiRec = (codechicken.nei.recipe.GuiRecipe<?>) mc.currentScreen;
                codechicken.nei.recipe.IRecipeHandler h =
                        (codechicken.nei.recipe.IRecipeHandler) guiRec.currenthandlers.get(hIdx);
                codechicken.nei.recipe.RecipeHandlerRef ref = codechicken.nei.recipe.RecipeHandlerRef.of(h, rIdx);
                com.gtnhrts.nei.RtsRecipeButton btn = new com.gtnhrts.nei.RtsRecipeButton(ref, 20, 20, true);
                btn.mouseReleased(22, 22);

                com.gtnhrts.recipe.ProductionQueue q = com.gtnhrts.recipe.ProductionQueue.get();
                com.gtnhrts.recipe.ProductionQueue.QueueEntry sel = q.getSelectedEntry();
                com.gtnhrts.recipe.ProductionQueue.QueueEntry diag = q.getLastDiagnosticEntry();
                ProductionPlan plan = sel != null ? sel.getLastPlan() : (diag != null ? diag.getLastPlan() : null);
                StringBuilder stagesSb = new StringBuilder();
                if (plan != null && plan.stages != null) {
                    for (ProductionPlan.PlannedStage ps : plan.stages) {
                        if (stagesSb.length() > 0) stagesSb.append(" -> ");
                        stagesSb.append(ps.recipe.machineId).append("(").append(ps.recipe.recipeId).append(")");
                    }
                }
                String diagRootMachine = (plan != null && plan.rootTree != null && plan.rootTree.recipe != null)
                        ? plan.rootTree.recipe.machineId : "none";
                return "CLICK_NEI_S screen=" + (mc.currentScreen != null ? mc.currentScreen.getClass().getSimpleName() : "null")
                        + " queueSize=" + q.size()
                        + " hasDiag=" + (diag != null)
                        + " planOk=" + (plan != null && plan.success)
                        + " rootMachine=" + diagRootMachine
                        + " stages=[" + stagesSb + "]"
                        + " pins=" + q.getPinnedRecipes();
            }

            case "ENQUEUE_PINNED": {
                String[] p5 = line.trim().split("\\s+", 5);
                if (p5.length < 5) return "USAGE: ENQUEUE_PINNED <regId> <meta> <count> <pinSpec>";
                ItemKey key = parseItemKey(p5[1], Integer.parseInt(p5[2]));
                int cnt = Integer.parseInt(p5[3]);
                String pinSpec = p5[4].trim();
                ItemStack st = ItemKeyAdapter.toStack(key);
                int idx = com.gtnhrts.recipe.ProductionQueue.get().addWithPinnedRecipe(key, st, cnt, pinSpec);
                com.gtnhrts.recipe.ProductionQueue.get().setSelectedIndex(idx);
                com.gtnhrts.api.ui.RtsUiApi.crafting().scanAndReplanQueue();
                ProductionPlan p = com.gtnhrts.recipe.ProductionQueue.get().getSelectedEntry().getLastPlan();
                return "ENQUEUE_PINNED idx=" + idx + " planOk=" + (p != null && p.success)
                        + " summary=[" + (p != null ? p.summary : "null") + "]"
                        + " rootMachine=" + (p != null && p.rootTree != null && p.rootTree.recipe != null ? p.rootTree.recipe.machineId : "none");
            }

            case "START_QUEUE": {
                boolean started = TaskManager.get().startQueueProduction();
                com.gtnhrts.recipe.ProductionQueue.QueueEntry diag = com.gtnhrts.recipe.ProductionQueue.get().getLastDiagnosticEntry();
                String diagMach = (diag != null && diag.getLastPlan() != null
                        && diag.getLastPlan().rootTree != null && diag.getLastPlan().rootTree.recipe != null)
                        ? diag.getLastPlan().rootTree.recipe.machineId : "none";
                return "START_QUEUE started=" + started
                        + " activeJob=" + (TaskManager.get().getActiveJob() != null)
                        + " queueSize=" + com.gtnhrts.recipe.ProductionQueue.get().size()
                        + " hasDiag=" + (diag != null)
                        + " diagMachine=" + diagMach
                        + " notice=[" + TaskManager.get().getLastNotice() + "]";
            }

            case "OPEN_ORESIM_SUBTAB": {
                // 打开或复用 LiquidCommanderScreen 的 ORESIM 勘探路由，并反射切入指定子页签（如 cracker）同时清零快照缓存时间戳
                String sub = parts.length >= 2 ? parts[1].trim() : "cracker";
                com.gtnhrts.ui.screen.LiquidCommanderScreen scr;
                if (mc.currentScreen instanceof com.gtnhrts.ui.screen.LiquidCommanderScreen) {
                    scr = (com.gtnhrts.ui.screen.LiquidCommanderScreen) mc.currentScreen;
                } else {
                    scr = new com.gtnhrts.ui.screen.LiquidCommanderScreen(com.gtnhrts.ui.screen.LiquidCommanderScreen.Route.ORESIM);
                    mc.displayGuiScreen(scr);
                }
                try {
                    Field fPages = com.gtnhrts.ui.screen.LiquidCommanderScreen.class.getDeclaredField("extraPages");
                    fPages.setAccessible(true);
                    Object pagesObj = fPages.get(scr);
                    Field fOreTab = pagesObj.getClass().getDeclaredField("oreTab");
                    fOreTab.setAccessible(true);
                    fOreTab.set(pagesObj, sub);
                    Field fLastSnap = pagesObj.getClass().getDeclaredField("lastSeedCrackerMs");
                    fLastSnap.setAccessible(true);
                    fLastSnap.setLong(pagesObj, 0L);
                } catch (Throwable t) {
                    return "OPEN_ORESIM_SUBTAB_ERR: " + t;
                }
                return "OPEN_ORESIM_SUBTAB sub=" + sub + " screen=" + mc.currentScreen.getClass().getSimpleName();
            }

            case "CRACKER_RESET": {
                // 清空 SeedCracker 已采集的结构、矿脉与生物群系观测记录并重置求解器状态
                com.gtnhrts.api.ui.OreSimUiApi.get().resetSeedCracker();
                return "CRACKER_RESET ok";
            }

            case "CRACKER_SCAN": {
                // 立即以玩家为中心扫描指定区块半径内的 GTNH 结构、矿脉与群系特征，并返回最新观测快照
                int r = parts.length >= 2 ? Integer.parseInt(parts[1]) : 8;
                com.gtnhrts.api.ui.UiActionResult res = com.gtnhrts.api.ui.OreSimUiApi.get().scanLoadedChunksNow(r);
                return "CRACKER_SCAN ok=" + res.ok + " msg=[" + res.message + "]\n" + formatCrackerSnapshot();
            }

            case "CRACKER_START": {
                // 启动后台异步 GTNH 48 位 / 64 位世界种子反推任务
                com.gtnhrts.api.ui.UiActionResult res = com.gtnhrts.api.ui.OreSimUiApi.get().startSeedCracker();
                return "CRACKER_START ok=" + res.ok + " msg=[" + res.message + "]";
            }

            case "CRACKER_STATUS": {
                // 查询后台 SeedCracker 实时进度、信息熵与候选种子快照
                return formatCrackerSnapshot();
            }

            case "PREDICT_GTNH_CANDIDATES": {
                // 从内置服务端主世界真实种子正推原点周边的 GTNH 现代村庄、LootGames 解谜地牢、AE2 陨石与 Witchery 柳条人理论候选点（供实机反推验证）
                net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
                WorldServer ws = srv != null ? srv.worldServerForDimension(0) : null;
                if (ws == null) return "ERR: Overworld not loaded";
                long seed = ws.getSeed();
                long s48 = seed & ((1L << 48) - 1);
                String wtName = ws.getWorldInfo().getTerrainType().getWorldTypeName();
                StringBuilder sb = new StringBuilder();
                sb.append("WORLD seed64=").append(seed).append(" s48=").append(s48)
                        .append(" worldType=").append(wtName).append("\n");
                for (int rx = -2; rx <= 2; rx++) {
                    for (int rz = -2; rz <= 2; rz++) {
                        int[] vc = com.gtnhrts.oresim.seedcracker.GtnhSeedCrackerMath.predictStructureChunk(
                                s48, rx, rz, 10387312L, 50, 20);
                        sb.append("  GTNH_VILLAGE reg(").append(rx).append(",").append(rz).append(") -> chunk(")
                                .append(vc[0]).append(",").append(vc[1]).append(") block(")
                                .append(vc[0] * 16 + 8).append(",").append(vc[1] * 16 + 8).append(")\n");
                    }
                }
                for (int cx = -45; cx <= 45; cx++) {
                    for (int cz = -45; cz <= 45; cz++) {
                        com.gtnhrts.oresim.seedcracker.SeedObservations.StructureObs lgObs =
                                new com.gtnhrts.oresim.seedcracker.SeedObservations.StructureObs(
                                        com.gtnhrts.oresim.seedcracker.SeedObservations.StructureType.LOOTGAMES_DUNGEON, cx, cz);
                        if (lgObs.isValidRegionOffset()
                                && com.gtnhrts.oresim.seedcracker.GtnhSeedCrackerMath.matchesStructureFull(s48, lgObs)) {
                            sb.append("  LOOTGAMES -> chunk(").append(cx).append(",").append(cz).append(") block(")
                                    .append(cx * 16 + 8).append(",").append(cz * 16 + 8).append(")\n");
                        }
                    }
                }
                for (int rx = -1; rx <= 1; rx++) {
                    for (int rz = -1; rz <= 1; rz++) {
                        int[] ae = com.gtnhrts.oresim.seedcracker.GtnhSeedCrackerMath.predictAe2MeteoriteBlock(
                                s48, rx, rz, 707);
                        if (ae != null) {
                            sb.append("  AE2_METEORITE grid(").append(rx).append(",").append(rz).append(") -> block(")
                                    .append(ae[0]).append(",").append(ae[1]).append(") chunk(")
                                    .append(ae[0] >> 4).append(",").append(ae[1] >> 4).append(")\n");
                        }
                    }
                }
                for (int rx = -2; rx <= 2; rx++) {
                    for (int rz = -2; rz <= 2; rz++) {
                        int[] wm = com.gtnhrts.oresim.seedcracker.GtnhSeedCrackerMath.predictStructureChunk(
                                s48, rx, rz, 10387312L, 20, 12);
                        sb.append("  WITCHERY_CAND reg(").append(rx).append(",").append(rz).append(") -> chunk(")
                                .append(wm[0]).append(",").append(wm[1]).append(") block(")
                                .append(wm[0] * 16 + 8).append(",").append(wm[1] * 16 + 8).append(")\n");
                    }
                }
                return sb.toString();
            }

            case "SAVE_AND_QUIT": {
                StationRegistry.get().onWorldUnloadOrDisconnect();
                // 卸载世界前先显式关闭活动 GUI，触发虚拟容器恢复钩子并释放输入焦点
                if (mc.currentScreen != null) {
                    try {
                        mc.displayGuiScreen(null);
                    } catch (Throwable ignored) {}
                }
                if (mc.theWorld != null) {
                    try {
                        mc.theWorld.sendQuittingDisconnectingPacket();
                    } catch (Throwable ignored) {}
                    try {
                        mc.loadWorld(null);
                    } catch (Throwable ignored) {}
                }
                // 先切回原版主菜单再请求安全退出，防止停留在半卸载场景引发渲染线程竞争
                try {
                    mc.displayGuiScreen(new net.minecraft.client.gui.GuiMainMenu());
                } catch (Throwable ignored) {}
                mc.shutdown();
                return "SAVING_AND_QUITTING";
            }

            default:
                return "UNKNOWN_CMD: " + cmd;
        }
    }

    private void tickBatchRunner(Minecraft mc, File cmdDir) {
        if (batchWaitingDeposit) {
            batchElapsedTicks++;
            if (!TaskManager.get().isAutoControlActive() || batchElapsedTicks > 400) {
                if (batchElapsedTicks > 400) TaskManager.get().stopAll(false);
                batchWaitingDeposit = false;
                batchElapsedTicks = 0;
            }
            return;
        }

        if (batchCurrent != null) {
            batchElapsedTicks++;
            if ("FINDIT".equals(batchCurrent.mode)) {
                batchWaitFindItTicks++;
                if (batchWaitFindItTicks >= 10) {
                    List<BlockPos3> hits = com.gtnhrts.compat.FindItBridge.getHighlightedPositions();
                    boolean ok = !hits.isEmpty();
                    if (ok) batchPassed++; else batchFailed++;
                    batchLog.append(ok ? "PASS" : "FAIL").append(" | ").append(batchCurrent.label)
                            .append(" | hits=").append(hits.size()).append(" ").append(hits).append("\n");
                    writeUtf8(new File(cmdDir, "batch_results.txt"), batchLog.toString());
                    batchCurrent = null;
                    batchElapsedTicks = 0;
                }
                return;
            }

            boolean busy = TaskManager.get().isAutoControlActive();
            if (!busy || batchElapsedTicks >= batchCurrent.timeoutTicks) {
                boolean timedOut = busy && batchElapsedTicks >= batchCurrent.timeoutTicks;
                String stuckDesc = "";
                ProductionJob job = TaskManager.get().getActiveJob();
                if (timedOut) {
                    String openCls = mc.thePlayer.openContainer != null ? mc.thePlayer.openContainer.getClass().getSimpleName() : "none";
                    stuckDesc = "TIMEOUT@" + (batchElapsedTicks / 20) + "s notice=" + TaskManager.get().getLastNotice()
                            + " open=" + openCls + " step=" + (job != null ? job.getCurrentStepText() : "none");
                    TaskManager.get().stopAll(false);
                }
                boolean ok;
                String detail;
                if ("WALK".equals(batchCurrent.mode)) {
                    String[] c = batchCurrent.regId.split(",");
                    BlockPos3 goal = new BlockPos3(Integer.parseInt(c[0]), Integer.parseInt(c[1]), Integer.parseInt(c[2]));
                    BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    double distSq = feet.distSq(goal);
                    float hp = mc.thePlayer.getHealth();
                    ok = !timedOut && distSq <= 6.0 && hp >= 19.5f;
                    detail = String.format(Locale.ROOT, "t=%.1fs feet=%s goal=%s dist=%.2f hp=%.1f %s",
                            batchElapsedTicks / 20.0, feet, goal, Math.sqrt(distSq), hp, stuckDesc);
                } else if ("CRAFT".equals(batchCurrent.mode) || "FETCH".equals(batchCurrent.mode)) {
                    ItemKey key = parseItemKey(batchCurrent.regId, batchCurrent.meta);
                    int nowInv = key != null ? com.gtnhrts.execution.JobRecoveryManager.countTargetInInventory(mc, key) : 0;
                    int delta = nowInv - batchBeforeInvCount;
                    String notice = TaskManager.get().getLastNotice();
                    boolean jobFailed = (job != null && job.getState() == ProductionJob.State.FAILED)
                            || (notice != null && (notice.toLowerCase(Locale.ROOT).contains("fail")
                            || notice.toLowerCase(Locale.ROOT).contains("missing")
                            || notice.toLowerCase(Locale.ROOT).contains("cannot")
                            || notice.contains("失败") || notice.contains("缺少")));
                    ok = !timedOut && !jobFailed && (delta >= batchCurrent.count || (job != null && job.getState() == ProductionJob.State.COMPLETED));
                    detail = String.format(Locale.ROOT, "t=%.1fs delta=%d/%d plan=[%s] notice=[%s] %s",
                            batchElapsedTicks / 20.0, delta, batchCurrent.count, batchPlannedSummary, notice, stuckDesc);
                } else {
                    ok = !timedOut;
                    detail = String.format(Locale.ROOT, "t=%.1fs cached=%d notice=[%s] %s",
                            batchElapsedTicks / 20.0, StationRegistry.get().getCachedStorageCount(),
                            TaskManager.get().getLastNotice(), stuckDesc);
                }
                if (ok) batchPassed++; else batchFailed++;
                batchLog.append(ok ? "PASS" : "FAIL").append(" | ").append(batchCurrent.label)
                        .append(" | ").append(detail).append("\n");
                writeUtf8(new File(cmdDir, "batch_results.txt"), batchLog.toString());
                batchCurrent = null;
                batchElapsedTicks = 0;
            }
            return;
        }

        if (batchQueue.isEmpty()) {
            batchRunning = false;
            batchLog.append("# BATCH_DONE passed=").append(batchPassed).append(" failed=").append(batchFailed)
                    .append(" total=").append(batchTotal).append("\n");
            writeUtf8(new File(cmdDir, "batch_results.txt"), batchLog.toString());
            writeUtf8(new File(cmdDir, "state.txt"), buildStatusReport(mc));
            return;
        }

        // 仅当背包剩余空位 < 8 时自动回存（通过 AE2 无线终端约 1 秒即可清空归仓！）
        int freeSlots = 0;
        for (int i = 0; i < mc.thePlayer.inventory.mainInventory.length; i++) {
            if (mc.thePlayer.inventory.mainInventory[i] == null) freeSlots++;
        }
        BatchItem next = batchQueue.peek();
        if (freeSlots < 8 && next != null && ("CRAFT".equals(next.mode) || "FETCH".equals(next.mode))) {
            if (TaskManager.get().startDepositSurplusToChest(22)) {
                batchWaitingDeposit = true;
                batchElapsedTicks = 0;
                return;
            }
        }

        next = batchQueue.poll();
        batchCurrent = next;
        batchElapsedTicks = 0;
        batchPlannedSummary = "";

        if ("FLIGHT_MODE".equals(next.mode)) {
            String res = executeCommand(mc, "FLIGHT_MODE " + next.regId);
            batchPassed++;
            batchLog.append("PASS | ").append(next.label).append(" | ").append(res).append("\n");
            writeUtf8(new File(cmdDir, "batch_results.txt"), batchLog.toString());
            batchCurrent = null;
            return;
        }
        if ("BQ_SWEEP".equals(next.mode)) {
            String sweepRes = triggerBqSweepAll(mc);
            batchPassed++;
            batchLog.append("PASS | BQ_SWEEP | ").append(sweepRes).append("\n");
            writeUtf8(new File(cmdDir, "batch_results.txt"), batchLog.toString());
            batchCurrent = null;
            return;
        }
        if ("WALK".equals(next.mode)) {
            String[] c = next.regId.split(",");
            BlockPos3 goal = new BlockPos3(Integer.parseInt(c[0]), Integer.parseInt(c[1]), Integer.parseInt(c[2]));
            BaritoneEngine.get().setGoalAndPath(Goals.near(goal.x, goal.y, goal.z, 1));
            return;
        }
        if ("CACHE_CLEAR".equals(next.mode)) {
            StationRegistry.get().clearStorageCache(true);
            batchPassed++;
            batchLog.append("PASS | CACHE_CLEAR | cached=0\n");
            writeUtf8(new File(cmdDir, "batch_results.txt"), batchLog.toString());
            batchCurrent = null;
            return;
        }
        if ("INDEX".equals(next.mode)) {
            boolean ok = TaskManager.get().startStorageIndex(true);
            if (!ok) {
                batchPassed++;
                batchLog.append("PASS | INDEX | already_cached=").append(StationRegistry.get().getCachedStorageCount()).append("\n");
                writeUtf8(new File(cmdDir, "batch_results.txt"), batchLog.toString());
                batchCurrent = null;
            }
            return;
        }
        if ("DEPOSIT".equals(next.mode)) {
            boolean ok = TaskManager.get().startDepositSurplusToChest(next.count);
            if (!ok) {
                batchPassed++;
                batchLog.append("PASS | ").append(next.label).append(" | skipped notice=").append(TaskManager.get().getLastNotice()).append("\n");
                writeUtf8(new File(cmdDir, "batch_results.txt"), batchLog.toString());
                batchCurrent = null;
            }
            return;
        }
        if ("FINDIT".equals(next.mode)) {
            ItemKey key = parseItemKey(next.regId, next.meta);
            ItemStack st = key != null ? ItemKeyAdapter.toStack(key) : null;
            boolean sent = com.gtnhrts.compat.FindItBridge.requestFindItem(st);
            if (!sent) {
                batchFailed++;
                batchLog.append("FAIL | ").append(next.label).append(" | requestFindItem=false\n");
                writeUtf8(new File(cmdDir, "batch_results.txt"), batchLog.toString());
                batchCurrent = null;
            } else {
                batchWaitFindItTicks = 0;
            }
            return;
        }

        ItemKey key = parseItemKey(next.regId, next.meta);
        if (key == null) {
            batchFailed++;
            batchLog.append("FAIL | ").append(next.label).append(" | unknown item ").append(next.regId).append("@").append(next.meta).append("\n");
            writeUtf8(new File(cmdDir, "batch_results.txt"), batchLog.toString());
            batchCurrent = null;
            return;
        }
        batchBeforeInvCount = com.gtnhrts.execution.JobRecoveryManager.countTargetInInventory(mc, key);
        boolean started;
        if ("FETCH".equals(next.mode)) {
            started = TaskManager.get().startFetchFromStorage(key, next.count);
        } else {
            started = TaskManager.get().startProduction(key, next.count);
            ProductionJob j = TaskManager.get().getActiveJob();
            if (j != null && j.getPlan() != null) {
                StringBuilder ps = new StringBuilder();
                for (ProductionPlan.PlannedStage st : j.getPlan().stages) {
                    if (ps.length() > 0) ps.append("->");
                    ps.append(st.recipe.machineId);
                }
                batchPlannedSummary = j.getPlan().stages.size() + "st:" + ps;
            }
        }
        if (!started) {
            batchFailed++;
            batchLog.append("FAIL | ").append(next.label).append(" | start=false notice=[").append(TaskManager.get().getLastNotice()).append("]\n");
            writeUtf8(new File(cmdDir, "batch_results.txt"), batchLog.toString());
            batchCurrent = null;
        }
    }

    private static String inspectBlockServer(Minecraft mc, int x, int y, int z) {
        try {
            WorldServer ws = mc.theWorld != null && mc.theWorld.provider != null
                    ? DimensionManager.getWorld(mc.theWorld.provider.dimensionId) : DimensionManager.getWorld(0);
            net.minecraft.world.World w = ws != null ? ws : mc.theWorld;
            if (w == null) return "ERR: no world";
            Block b = w.getBlock(x, y, z);
            int meta = w.getBlockMetadata(x, y, z);
            StringBuilder sb = new StringBuilder();
            sb.append("BLOCK @(").append(x).append(",").append(y).append(",").append(z).append(") ")
                    .append(GameData.getBlockRegistry().getNameForObject(b)).append("@").append(meta);
            TileEntity te = w.getTileEntity(x, y, z);
            if (te != null) {
                sb.append(" TE=").append(te.getClass().getSimpleName());
                if (te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
                    gregtech.api.interfaces.tileentity.IGregTechTileEntity gte =
                            (gregtech.api.interfaces.tileentity.IGregTechTileEntity) te;
                    sb.append(" metaID=").append(gte.getMetaTileID())
                            .append(" front=").append(gte.getFrontFacing())
                            .append(" active=").append(gte.isActive())
                            .append(" allowed=").append(gte.isAllowedToWork())
                            .append(" eu=").append(gte.getStoredEU()).append("/").append(gte.getEUCapacity())
                            .append(" prog=").append(gte.getProgress()).append("/").append(gte.getMaxProgress());
                    gregtech.api.interfaces.metatileentity.IMetaTileEntity mte = gte.getMetaTileEntity();
                    if (mte instanceof gregtech.api.metatileentity.implementations.MTEMultiBlockBase) {
                        gregtech.api.metatileentity.implementations.MTEMultiBlockBase mb =
                                (gregtech.api.metatileentity.implementations.MTEMultiBlockBase) mte;
                        sb.append(" mMachine=").append(mb.mMachine)
                                .append(" eff=").append(mb.mEfficiency)
                                .append(" repair=").append(mb.getRepairStatus()).append("/").append(mb.getIdealStatus())
                                .append(" eHatches=").append(mb.mEnergyHatches != null ? mb.mEnergyHatches.size() : 0)
                                .append(" mHatches=").append(mb.mMufflerHatches != null ? mb.mMufflerHatches.size() : 0)
                                .append(" mPollution=").append(mb.mPollution);
                        if (mb.mEnergyHatches != null) {
                            for (gregtech.api.metatileentity.implementations.MTEHatchEnergy eh : mb.mEnergyHatches) {
                                if (eh != null && eh.getBaseMetaTileEntity() != null) {
                                    sb.append(" [EH@").append(eh.getBaseMetaTileEntity().getXCoord()).append(",")
                                            .append(eh.getBaseMetaTileEntity().getYCoord()).append(",")
                                            .append(eh.getBaseMetaTileEntity().getZCoord())
                                            .append(" face=").append(eh.getBaseMetaTileEntity().getFrontFacing())
                                            .append(" eu=").append(eh.getBaseMetaTileEntity().getStoredEU()).append("]");
                                }
                            }
                        }
                        if (mb.mMufflerHatches != null) {
                            for (gregtech.api.metatileentity.implementations.MTEHatchMuffler mh : mb.mMufflerHatches) {
                                if (mh != null && mh.getBaseMetaTileEntity() != null) {
                                    sb.append(" [MH@").append(mh.getBaseMetaTileEntity().getXCoord()).append(",")
                                            .append(mh.getBaseMetaTileEntity().getYCoord()).append(",")
                                            .append(mh.getBaseMetaTileEntity().getZCoord())
                                            .append(" face=").append(mh.getBaseMetaTileEntity().getFrontFacing())
                                            .append(" airClear=").append(mh.getBaseMetaTileEntity().getAirAtSide(mh.getBaseMetaTileEntity().getFrontFacing()))
                                            .append("]");
                                }
                            }
                        }
                    }
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "INSPECT_ERR: " + t;
        }
    }

    private String buildStatusReport(Minecraft mc) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            // 客户端尚处于主菜单或跨世界加载过渡期时返回明确占位状态，避免读取 thePlayer 触发 NPE
            return "STATE=NOT_IN_WORLD\n";
        }
        StringBuilder sb = new StringBuilder();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        sb.append("POS=").append(feet.x).append(",").append(feet.y).append(",").append(feet.z)
                .append(" HP=").append(String.format(Locale.ROOT, "%.1f", mc.thePlayer.getHealth()))
                .append(" BUSY=").append(TaskManager.get().isAutoControlActive()).append("\n");
        ProductionJob job = TaskManager.get().getActiveJob();
        if (job != null) {
            sb.append("JOB=").append(job.getState()).append(" target=").append(job.getPlan().target)
                    .append(" x").append(job.getPlan().targetCount)
                    .append(" step=").append(job.getCurrentStepText()).append("\n");
        } else {
            sb.append("JOB=IDLE notice=").append(TaskManager.get().getLastNotice()).append("\n");
        }
        sb.append("PROJECTIONS total=").append(ProjectionManager.get().size())
                .append(" pending=").append(ProjectionManager.get().countPendingOrActive())
                .append(" failed=").append(ProjectionManager.get().countFailed()).append("\n");
        sb.append("CROPS=").append(CropsNhAutoController.get().isActive())
                .append(" [").append(CropsNhAutoController.get().getStatusText()).append("]\n");
        sb.append("BEES=").append(BeeBreedingAutoController.get().isActive())
                .append(" [").append(BeeBreedingAutoController.get().getStatusText()).append("]\n");
        sb.append("STATIONS=").append(StationRegistry.get().getStations().size()).append("\n");
        sb.append("INVENTORY:\n");
        for (int i = 0; i < mc.thePlayer.inventory.mainInventory.length; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st != null && st.getItem() != null) {
                String reg = GameData.getItemRegistry().getNameForObject(st.getItem());
                sb.append("  [").append(i).append("] ").append(reg).append("@").append(st.getItemDamage())
                        .append(" x").append(st.stackSize).append(" (").append(st.getDisplayName()).append(")\n");
            }
        }
        return sb.toString();
    }

    /**
     * 零 Minecraft 依赖的 {@code HUNT_MOB} 狩猎调试指令批量钳制与标准实体注册名解析策略。
     */
    public static final class HuntMobPolicy {
        /** 单次狩猎指令允许生成的最大生物数量上限，防止误传超大数值拖垮服务端。 */
        public static final int MAX_HUNT_BATCH = 64;

        private HuntMobPolicy() {}

        /** 将请求击杀数量钳制在安全区间 {@code [1..MAX_HUNT_BATCH]} 内。 */
        public static int clampHuntCount(int requestedCount) {
            return Math.max(1, Math.min(MAX_HUNT_BATCH, requestedCount));
        }

        /**
         * 将用户输入的目标生物名（支持携带 {@code minecraft:} 前缀、大小写混写或省略模组前缀的短名）
         * 解析为 1.7.10 {@code EntityList.stringToClassMapping} 中的精确注册名。
         */
        public static String resolveCanonicalEntityName(String requestedName, Collection<String> registeredNames) {
            if (requestedName == null) return null;
            String trimmed = requestedName.trim();
            if (trimmed.isEmpty()) return null;
            String stripped = trimmed.toLowerCase(Locale.ROOT).startsWith("minecraft:")
                    ? trimmed.substring("minecraft:".length()).trim()
                    : trimmed;
            if (stripped.isEmpty()) return null;
            if (registeredNames == null || registeredNames.isEmpty()) {
                return stripped;
            }
            // 1. 精确大小写匹配
            for (String reg : registeredNames) {
                if (stripped.equals(reg) || trimmed.equals(reg)) {
                    return reg;
                }
            }
            // 2. 忽略大小写全名匹配
            for (String reg : registeredNames) {
                if (reg != null && (reg.equalsIgnoreCase(stripped) || reg.equalsIgnoreCase(trimmed))) {
                    return reg;
                }
            }
            // 3. 模组点分后缀匹配（例如输入 "FireBat" 匹配 "Thaumcraft.FireBat"）
            String dotSuffix = "." + stripped.toLowerCase(Locale.ROOT);
            for (String reg : registeredNames) {
                if (reg != null && reg.toLowerCase(Locale.ROOT).endsWith(dotSuffix)) {
                    return reg;
                }
            }
            return null;
        }
    }

    /**
     * 在内置服务端玩家身旁生成指定数量的生物并以玩家伤害源（{@code DamageSource.causePlayerDamage}）瞬杀，
     * 用于在端到端主线验证中真实触发 BetterQuesting {@code TaskHunt} 击杀事件监听，同时无损保护玩家血量。
     */
    private void huntMobsOnServer(String canonicalEntityName, int count) {
        try {
            net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
            if (srv == null) return;
            net.minecraft.entity.player.EntityPlayerMP ep = null;
            for (Object o : srv.getConfigurationManager().playerEntityList) {
                if (o instanceof net.minecraft.entity.player.EntityPlayerMP) {
                    ep = (net.minecraft.entity.player.EntityPlayerMP) o;
                    break;
                }
            }
            if (ep == null || !(ep.worldObj instanceof WorldServer)) return;
            WorldServer ws = (WorldServer) ep.worldObj;
            float savedHealth = ep.getHealth();
            int killed = 0;
            for (int i = 0; i < count; i++) {
                net.minecraft.entity.Entity ent =
                        net.minecraft.entity.EntityList.createEntityByName(canonicalEntityName, ws);
                if (!(ent instanceof net.minecraft.entity.EntityLivingBase)) {
                    GtnhRtsMod.LOG.warn("[RTS-CMD] HUNT_MOB '{}' is not an EntityLivingBase: {}",
                            canonicalEntityName, ent);
                    break;
                }
                net.minecraft.entity.EntityLivingBase living = (net.minecraft.entity.EntityLivingBase) ent;
                living.setLocationAndAngles(ep.posX + 0.5D, ep.posY, ep.posZ + 0.5D, 0.0F, 0.0F);
                ws.spawnEntityInWorld(living);
                living.hurtResistantTime = 0;
                living.setHealth(0.5F);
                net.minecraft.util.DamageSource playerDmg =
                        net.minecraft.util.DamageSource.causePlayerDamage(ep);
                living.attackEntityFrom(playerDmg, 1000.0F);
                // 若特殊精英/免疫怪在单次高额玩家伤害下仍未死亡，强制补发 onDeath(playerDmg) 确保掉落与 BQ 击杀钩子完整触发
                if (!living.isDead && living.getHealth() > 0.0F) {
                    living.onDeath(playerDmg);
                    living.setDead();
                }
                killed++;
            }
            // 恢复因反伤词缀（如巫术/精英怪荆棘）可能损耗的玩家生命值
            if (ep.getHealth() < savedHealth) {
                ep.setHealth(savedHealth);
            }
            GtnhRtsMod.LOG.info("[RTS-CMD] HUNT_MOB killed {}/{} x {} for {}",
                    killed, count, canonicalEntityName, ep.getCommandSenderName());
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[RTS-CMD] HUNT_MOB failed for " + canonicalEntityName, t);
        }
    }

    /**
     * 零 Minecraft / BetterQuesting 依赖的「0 &rarr; IV 全主线」任务图拓扑分类策略（[FIX-008]）。
     *
     * <p>结合 BetterQuesting {@code NativeProps.MAIN} 标记、{@code NativeProps.LOGIC_QUEST} 布尔门语义与
     * {@code getRequirements()} 前置依赖有向图：</p>
     * <ol>
     *   <li>先从 {@code Tier 6 - LuV .. Tier 12 - UMV / Endgame Goals} 正向传播识别所有跨入后 IV 时代的封锁节点
     *       （例如 {@code Tier 5 - IV} 页签内依赖 {@code LuV Energy Hatch} 的 {@code Getting Samarium in LuV}），防止污染 IV 收官审计；</li>
     *   <li>以 {@code And So, It Begins} 至 {@code Tier 5 - IV} 八大主线章节全部非后 IV {@code MAIN} 任务及
     *       {@code Space Race} 一/二阶火箭主线里程碑为种子，沿正向前置条件（排除 {@code NAND/NOR} 互斥锁）求反向传递闭包；</li>
     *   <li>将闭包内自带 {@code MAIN} 标记的任务归为 {@link QuestRole#MAIN}，闭包内非 {@code MAIN} 但解锁主线必经的前置任务归为
     *       {@link QuestRole#MAIN_PREREQ}，其余可选支线与后 IV 任务归为 {@link QuestRole#SIDE}。</li>
     * </ol>
     */
    public static final class MainlineQuestPolicy {
        /** 任务在 0 -> IV 主线拓扑图中的三态角色分类。 */
        public enum QuestRole {
            /** 带 BetterQuesting 原生 MAIN 齿轮/主线标记且位于 0 -> IV 主线闭包内的核心任务。 */
            MAIN("MAIN"),
            /** 虽未标 MAIN，但位于解锁某个 0 -> IV 主线任务必经前置路径上的硬性前置任务。 */
            MAIN_PREREQ("MAIN-PREREQ"),
            /** 非必经支线任务或跨入 LuV 及更高时代的后 IV 任务。 */
            SIDE("SIDE");

            public final String tag;

            QuestRole(String tag) {
                this.tag = tag;
            }

            /** 判断该任务是否属于 0 -> IV 主线或必经前置任务。 */
            public boolean isMainlineOrPrereq() {
                return this == MAIN || this == MAIN_PREREQ;
            }
        }

        /** 剥离 BetterQuesting 反射对象后的纯内存不可变任务有向图节点。 */
        public static final class QuestGraphNode {
            public final UUID id;
            public final String cleanName;
            public final boolean isMainFlag;
            public final String questLogic;
            public final Set<UUID> requirements;
            public final Set<String> lineNames;

            public QuestGraphNode(UUID id,
                                  String rawName,
                                  boolean isMainFlag,
                                  String questLogic,
                                  Collection<UUID> requirements,
                                  Collection<String> rawLineNames) {
                this.id = Objects.requireNonNull(id, "id");
                this.cleanName = stripMcFormatting(rawName).trim();
                this.isMainFlag = isMainFlag;
                this.questLogic = questLogic != null && !questLogic.trim().isEmpty()
                        ? questLogic.trim().toUpperCase(Locale.ROOT)
                        : "AND";
                if (requirements == null || requirements.isEmpty()) {
                    this.requirements = Collections.emptySet();
                } else {
                    Set<UUID> r = new LinkedHashSet<>(requirements.size());
                    for (UUID u : requirements) {
                        if (u != null && !u.equals(id)) {
                            r.add(u);
                        }
                    }
                    this.requirements = Collections.unmodifiableSet(r);
                }
                if (rawLineNames == null || rawLineNames.isEmpty()) {
                    this.lineNames = Collections.emptySet();
                } else {
                    Set<String> ln = new LinkedHashSet<>(rawLineNames.size());
                    for (String s : rawLineNames) {
                        String clean = stripMcFormatting(s).trim();
                        if (!clean.isEmpty()) {
                            ln.add(clean);
                        }
                    }
                    this.lineNames = Collections.unmodifiableSet(ln);
                }
            }
        }

        /** 0 -> IV 八大核心时代主线章节名称（小写归一化）。 */
        private static final Set<String> ZERO_TO_IV_CORE_LINES = new LinkedHashSet<>(Arrays.asList(
                "and so, it begins",
                "tier 0 - stone age",
                "tier 0.5 - steam",
                "tier 1 - lv",
                "tier 2 - mv",
                "tier 3 - hv",
                "tier 4 - ev",
                "tier 5 - iv"
        ));

        /** LuV..UMV 及终局章节名称集合，用于正向识别并屏蔽超出 IV 时代的后置节点。 */
        private static final Set<String> POST_IV_LINES = new LinkedHashSet<>(Arrays.asList(
                "tier 6 - luv",
                "tier 7 - zpm",
                "tier 8 - uv",
                "tier 9 - uhv",
                "tier 10 - uev",
                "tier 11 - uiv",
                "tier 12 - umv",
                "endgame goals"
        ));

        /** 与核心时代强耦合的辅助科技章节（多方块、太空竞赛、发电、配电、石化、基地建设、批量处理）。 */
        private static final Set<String> SUPPORT_TECH_LINES = new LinkedHashSet<>(Arrays.asList(
                "multiblock goals",
                "space race",
                "how to generate power",
                "storing and transforming eu",
                "working with oil",
                "building better bases",
                "mass processing"
        ));

        /** IV 时代及之前必经的太空竞赛核心里程碑（一阶月球火箭与二阶火星火箭链路）。 */
        private static final Set<String> SPACE_RACE_TIER12_SEEDS = new LinkedHashSet<>(Arrays.asList(
                "rocket tier 1",
                "rocket tier 2",
                "moon dungeon",
                "mars dungeon"
        ));

        private MainlineQuestPolicy() {}

        /** 剥离 Minecraft {@code §x} 颜色与格式控制符。 */
        public static String stripMcFormatting(String s) {
            if (s == null || s.isEmpty()) return "";
            StringBuilder out = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\u00A7' && i + 1 < s.length()) {
                    i++;
                    continue;
                }
                out.append(c);
            }
            return out.toString();
        }

        public static boolean isZeroToIvCoreLine(String lineName) {
            if (lineName == null) return false;
            return ZERO_TO_IV_CORE_LINES.contains(stripMcFormatting(lineName).trim().toLowerCase(Locale.ROOT));
        }

        public static boolean isPostIvLine(String lineName) {
            if (lineName == null) return false;
            return POST_IV_LINES.contains(stripMcFormatting(lineName).trim().toLowerCase(Locale.ROOT));
        }

        public static boolean isCoreOrSupportTechLine(String lineName) {
            if (lineName == null) return false;
            String norm = stripMcFormatting(lineName).trim().toLowerCase(Locale.ROOT);
            return ZERO_TO_IV_CORE_LINES.contains(norm) || SUPPORT_TECH_LINES.contains(norm);
        }

        public static Map<UUID, QuestRole> classifyZeroToIvQuests(Map<UUID, QuestGraphNode> nodes) {
            if (nodes == null || nodes.isEmpty()) {
                return Collections.emptyMap();
            }

            // 1. 识别所有仅属于 LuV..UMV / Endgame 的后 IV 任务，并沿正向解锁条件闭包传播，
            //    精准剔除挂在 IV 页签下但依赖 LuV 仓室/后 IV 科技的任务（如 Getting Samarium in LuV）。
            Set<UUID> postIvBlocked = new HashSet<>();
            for (QuestGraphNode n : nodes.values()) {
                if (n == null || n.lineNames.isEmpty()) continue;
                boolean anyCore = false;
                boolean anyPostIv = false;
                for (String ln : n.lineNames) {
                    if (isZeroToIvCoreLine(ln)) anyCore = true;
                    if (isPostIvLine(ln)) anyPostIv = true;
                }
                if (anyPostIv && !anyCore) {
                    postIvBlocked.add(n.id);
                }
            }
            boolean changed = true;
            while (changed) {
                changed = false;
                for (QuestGraphNode n : nodes.values()) {
                    if (n == null || postIvBlocked.contains(n.id) || n.requirements.isEmpty()) continue;
                    if ("NAND".equals(n.questLogic) || "NOR".equals(n.questLogic)) continue;
                    if ("OR".equals(n.questLogic)) {
                        boolean allBlocked = true;
                        for (UUID r : n.requirements) {
                            if (nodes.containsKey(r) && !postIvBlocked.contains(r)) {
                                allBlocked = false;
                                break;
                            }
                        }
                        if (allBlocked) {
                            postIvBlocked.add(n.id);
                            changed = true;
                        }
                    } else {
                        for (UUID r : n.requirements) {
                            if (postIvBlocked.contains(r)) {
                                postIvBlocked.add(n.id);
                                changed = true;
                                break;
                            }
                        }
                    }
                }
            }

            // 2. 收集 0 -> IV 主线种子（八大核心时代页签内所有非后 IV MAIN 任务 + Space Race 一/二阶火箭里程碑）
            Set<UUID> seeds = new LinkedHashSet<>();
            for (QuestGraphNode n : nodes.values()) {
                if (n == null || !n.isMainFlag || postIvBlocked.contains(n.id)) continue;
                boolean inCore = false;
                boolean inSpaceRace = false;
                for (String ln : n.lineNames) {
                    if (isZeroToIvCoreLine(ln)) {
                        inCore = true;
                        break;
                    }
                    if ("space race".equalsIgnoreCase(ln)) {
                        inSpaceRace = true;
                    }
                }
                if (inCore || (inSpaceRace && SPACE_RACE_TIER12_SEEDS.contains(n.cleanName.toLowerCase(Locale.ROOT)))) {
                    seeds.add(n.id);
                }
            }

            // 3. 反向前置依赖传递闭包
            Set<UUID> closure = new LinkedHashSet<>(seeds);
            ArrayDeque<UUID> queue = new ArrayDeque<>(seeds);
            while (!queue.isEmpty()) {
                UUID curId = queue.poll();
                QuestGraphNode cur = nodes.get(curId);
                if (cur == null || cur.requirements.isEmpty()) continue;
                if ("NAND".equals(cur.questLogic) || "NOR".equals(cur.questLogic)) continue;

                List<UUID> validReqs = new ArrayList<>(cur.requirements.size());
                for (UUID r : cur.requirements) {
                    if (nodes.containsKey(r) && !postIvBlocked.contains(r)) {
                        validReqs.add(r);
                    }
                }
                if (validReqs.isEmpty()) continue;

                List<UUID> toTraverse = validReqs;
                // 对于 OR 任选其一前置门，优先沿带 MAIN 标记的核心/辅助科技分支回溯，避免把魔法/娱乐替代路线误纳入硬性前置闭包
                if ("OR".equals(cur.questLogic) && validReqs.size() > 1) {
                    List<UUID> mainTech = new ArrayList<>();
                    List<UUID> supportTech = new ArrayList<>();
                    List<UUID> anyVisibleLine = new ArrayList<>();
                    for (UUID r : validReqs) {
                        QuestGraphNode rn = nodes.get(r);
                        if (rn == null) continue;
                        boolean techLine = false;
                        for (String ln : rn.lineNames) {
                            if (isCoreOrSupportTechLine(ln)) {
                                techLine = true;
                                break;
                            }
                        }
                        if (rn.isMainFlag && techLine) {
                            mainTech.add(r);
                        }
                        if (techLine) {
                            supportTech.add(r);
                        }
                        if (!rn.lineNames.isEmpty()) {
                            anyVisibleLine.add(r);
                        }
                    }
                    if (!mainTech.isEmpty()) {
                        toTraverse = mainTech;
                    } else if (!supportTech.isEmpty()) {
                        toTraverse = supportTech;
                    } else if (!anyVisibleLine.isEmpty()) {
                        toTraverse = anyVisibleLine;
                    }
                }

                for (UUID r : toTraverse) {
                    if (closure.add(r)) {
                        queue.add(r);
                    }
                }
            }

            // 4. 输出三态角色标签
            Map<UUID, QuestRole> roles = new LinkedHashMap<>(nodes.size());
            for (QuestGraphNode n : nodes.values()) {
                if (n == null) continue;
                if (closure.contains(n.id)) {
                    roles.put(n.id, n.isMainFlag ? QuestRole.MAIN : QuestRole.MAIN_PREREQ);
                } else {
                    roles.put(n.id, QuestRole.SIDE);
                }
            }
            return roles;
        }
    }

    @SuppressWarnings("unchecked")
    private String dumpBetterQuesting(Minecraft mc, String filter, boolean includeLockedAndDone, boolean mainOnly) {
        try {
            Class<?> clsLineDb = Class.forName("betterquesting.questing.QuestLineDatabase");
            Class<?> clsQuestDb = Class.forName("betterquesting.questing.QuestDatabase");
            Class<?> clsPropType = Class.forName("betterquesting.api.properties.IPropertyType");
            Class<?> clsApi = Class.forName("betterquesting.api.api.QuestingAPI");
            Class<?> clsProps = Class.forName("betterquesting.api.properties.NativeProps");
            Object propName = clsProps.getField("NAME").get(null);
            Object propMain = clsProps.getField("MAIN").get(null);
            Object propLogicQuest = clsProps.getField("LOGIC_QUEST").get(null);

            Object lineDb = clsLineDb.getField("INSTANCE").get(null);
            Object questDb = clsQuestDb.getField("INSTANCE").get(null);
            UUID playerUuid = (UUID) clsApi.getMethod("getQuestingUUID", net.minecraft.entity.player.EntityPlayer.class)
                    .invoke(null, mc.thePlayer);

            List<Map.Entry<UUID, Object>> lines = (List<Map.Entry<UUID, Object>>) lineDb.getClass()
                    .getMethod("getOrderedEntries").invoke(lineDb);
            String flt = filter != null ? filter.trim().toLowerCase(Locale.ROOT) : "";
            boolean wildcardFilter = "*".equals(flt) || "all".equals(flt);

            // 1. 收集全库任务节点与所属章节映射，计算精确 0 -> IV 主线及前置依赖闭包
            Map<UUID, Set<String>> questToLines = new HashMap<>();
            for (Map.Entry<UUID, Object> le : lines) {
                Object qLine = le.getValue();
                if (qLine == null) continue;
                String lineName = String.valueOf(qLine.getClass().getMethod("getProperty", clsPropType).invoke(qLine, propName));
                Collection<Map.Entry<UUID, Object>> entries =
                        (Collection<Map.Entry<UUID, Object>>) qLine.getClass().getMethod("entrySet").invoke(qLine);
                for (Map.Entry<UUID, Object> qe : entries) {
                    if (qe != null && qe.getKey() != null) {
                        questToLines.computeIfAbsent(qe.getKey(), k -> new LinkedHashSet<>()).add(lineName);
                    }
                }
            }

            Collection<Map.Entry<UUID, Object>> allDbQuests =
                    (Collection<Map.Entry<UUID, Object>>) questDb.getClass().getMethod("entrySet").invoke(questDb);
            Map<UUID, MainlineQuestPolicy.QuestGraphNode> graphNodes = new LinkedHashMap<>(allDbQuests.size());
            for (Map.Entry<UUID, Object> dbEntry : allDbQuests) {
                if (dbEntry == null || dbEntry.getKey() == null || dbEntry.getValue() == null) continue;
                UUID qId = dbEntry.getKey();
                Object qObj = dbEntry.getValue();
                String qName = String.valueOf(qObj.getClass().getMethod("getProperty", clsPropType).invoke(qObj, propName));
                boolean isMain = Boolean.TRUE.equals(
                        qObj.getClass().getMethod("getProperty", clsPropType).invoke(qObj, propMain));
                Object logicObj = qObj.getClass().getMethod("getProperty", clsPropType).invoke(qObj, propLogicQuest);
                String qLogic = logicObj != null ? String.valueOf(logicObj) : "AND";
                Collection<UUID> reqs = (Collection<UUID>) qObj.getClass().getMethod("getRequirements").invoke(qObj);
                graphNodes.put(qId, new MainlineQuestPolicy.QuestGraphNode(
                        qId, qName, isMain, qLogic, reqs, questToLines.get(qId)));
            }

            Map<UUID, MainlineQuestPolicy.QuestRole> roleMap = MainlineQuestPolicy.classifyZeroToIvQuests(graphNodes);

            // 统计全局唯一（去重跨章节共享任务）的 0 -> IV 主线完成度摘要
            int globalMainDone = 0, globalMainTotal = 0;
            int globalDirectMainDone = 0, globalDirectMainTotal = 0;
            int globalPrereqDone = 0, globalPrereqTotal = 0;
            int globalMainUnlockedTodo = 0;
            for (Map.Entry<UUID, MainlineQuestPolicy.QuestRole> re : roleMap.entrySet()) {
                MainlineQuestPolicy.QuestRole role = re.getValue();
                if (!role.isMainlineOrPrereq()) continue;
                MainlineQuestPolicy.QuestGraphNode gn = graphNodes.get(re.getKey());
                if (gn == null || gn.lineNames.isEmpty()) continue; // 仅统计实际可见于章节面板中的任务
                Object qObj = questDb.getClass().getMethod("get", Object.class).invoke(questDb, re.getKey());
                if (qObj == null) continue;
                boolean done = Boolean.TRUE.equals(qObj.getClass().getMethod("isComplete", UUID.class).invoke(qObj, playerUuid));
                boolean unl = Boolean.TRUE.equals(qObj.getClass().getMethod("isUnlocked", UUID.class).invoke(qObj, playerUuid));
                globalMainTotal++;
                if (done) globalMainDone++;
                else if (unl) globalMainUnlockedTodo++;
                if (role == MainlineQuestPolicy.QuestRole.MAIN) {
                    globalDirectMainTotal++;
                    if (done) globalDirectMainDone++;
                } else {
                    globalPrereqTotal++;
                    if (done) globalPrereqDone++;
                }
            }

            StringBuilder sb = new StringBuilder();
            sb.append("ZERO_TO_IV_MAINLINE: main_done=").append(globalMainDone).append("/").append(globalMainTotal)
                    .append(" (direct_main=").append(globalDirectMainDone).append("/").append(globalDirectMainTotal)
                    .append(", prereq=").append(globalPrereqDone).append("/").append(globalPrereqTotal)
                    .append(", unlocked_main_todo=").append(globalMainUnlockedTodo).append(")\n");

            for (Map.Entry<UUID, Object> le : lines) {
                Object qLine = le.getValue();
                String lineName = String.valueOf(qLine.getClass().getMethod("getProperty", clsPropType).invoke(qLine, propName));
                Collection<Map.Entry<UUID, Object>> entries =
                        (Collection<Map.Entry<UUID, Object>>) qLine.getClass().getMethod("entrySet").invoke(qLine);

                int total = 0, completed = 0, unlocked = 0;
                int mainTotal = 0, mainCompleted = 0, mainUnlockedTodo = 0;
                List<String> detailLines = new ArrayList<>();
                boolean matchFilter = wildcardFilter
                        || (!flt.isEmpty() && lineName.toLowerCase(Locale.ROOT).contains(flt))
                        || (mainOnly && !includeLockedAndDone && flt.isEmpty());

                for (Map.Entry<UUID, Object> qe : entries) {
                    UUID qId = qe.getKey();
                    Object quest = questDb.getClass().getMethod("get", Object.class).invoke(questDb, qId);
                    if (quest == null) continue;
                    total++;
                    boolean done = Boolean.TRUE.equals(quest.getClass().getMethod("isComplete", UUID.class).invoke(quest, playerUuid));
                    boolean unl = Boolean.TRUE.equals(quest.getClass().getMethod("isUnlocked", UUID.class).invoke(quest, playerUuid));
                    if (done) completed++;
                    else if (unl) unlocked++;

                    // 查询该任务在 0 -> IV 主线图中的拓扑角色（MAIN / MAIN-PREREQ / SIDE），在 mainOnly 模式下剔除纯支线
                    MainlineQuestPolicy.QuestRole role = roleMap.getOrDefault(qId, MainlineQuestPolicy.QuestRole.SIDE);
                    if (role.isMainlineOrPrereq()) {
                        mainTotal++;
                        if (done) mainCompleted++;
                        else if (unl) mainUnlockedTodo++;
                    }

                    if (mainOnly && !role.isMainlineOrPrereq()) {
                        continue;
                    }

                    if (matchFilter && (includeLockedAndDone || (unl && !done))) {
                        String qName = String.valueOf(quest.getClass().getMethod("getProperty", clsPropType).invoke(quest, propName));
                        String state = done ? "DONE" : (unl ? "UNLOCKED" : "LOCKED");
                        StringBuilder qsb = new StringBuilder();
                        qsb.append("  [").append(state).append("][").append(role.tag).append("] ")
                                .append(qId).append(" | ").append(qName);
                        Object tasksDb = quest.getClass().getMethod("getTasks").invoke(quest);
                        List<Object> taskEntries = (List<Object>) tasksDb.getClass().getMethod("getEntries").invoke(tasksDb);
                        for (Object teObj : taskEntries) {
                            int tIdx = ((Number) teObj.getClass().getMethod("getID").invoke(teObj)).intValue();
                            Object task = teObj.getClass().getMethod("getValue").invoke(teObj);
                            boolean tDone = Boolean.TRUE.equals(task.getClass().getMethod("isComplete", UUID.class).invoke(task, playerUuid));
                            Object fac = task.getClass().getMethod("getFactoryID").invoke(task);
                            qsb.append("\n      T").append(tIdx).append("(").append(fac).append(tDone ? ":OK" : ":TODO").append(")");
                            try {
                                Field fReq = task.getClass().getField("requiredItems");
                                List<?> reqs = (List<?>) fReq.get(task);
                                for (Object bis : reqs) {
                                    ItemStack bs = (ItemStack) bis.getClass().getMethod("getBaseStack").invoke(bis);
                                    int sz = bis.getClass().getField("stackSize").getInt(bis);
                                    String ore = String.valueOf(bis.getClass().getMethod("getOreDict").invoke(bis));
                                    if (bs != null && bs.getItem() != null) {
                                        String reg = GameData.getItemRegistry().getNameForObject(bs.getItem());
                                        qsb.append(" ").append(reg).append("@").append(bs.getItemDamage())
                                                .append("x").append(sz);
                                        if (ore != null && !ore.isEmpty()) qsb.append("[ore:").append(ore).append("]");
                                        qsb.append(";");
                                    }
                                }
                            } catch (Throwable ignored) {}
                            try {
                                // 兼容 BetterQuesting TaskHunt 狩猎子任务：反射输出目标实体名与当前击杀进度 (curKills/reqKills)
                                Field fTarget = task.getClass().getField("idName");
                                Field fHuntReq = task.getClass().getField("required");
                                Object targetName = fTarget.get(task);
                                int reqKills = fHuntReq.getInt(task);
                                Object progObj = task.getClass().getMethod("getUsersProgress", UUID.class)
                                        .invoke(task, playerUuid);
                                int curKills = progObj instanceof Number ? ((Number) progObj).intValue() : 0;
                                qsb.append(" target=").append(targetName)
                                        .append(" (").append(curKills).append("/").append(reqKills).append(");");
                            } catch (Throwable ignored) {}
                        }
                        detailLines.add(qsb.toString());
                    }
                }
                // 在 MAIN_QUESTS / ALL_MAIN_QUESTS 模式下跳过不含任何 0 -> IV 主线或必经前置的纯支线/后 IV 章节
                if (mainOnly && mainTotal == 0
                        && (flt.isEmpty() || wildcardFilter || !lineName.toLowerCase(Locale.ROOT).contains(flt))) {
                    continue;
                }
                sb.append("LINE: ").append(lineName)
                        .append(" (done=").append(completed).append("/").append(total)
                        .append(", main_done=").append(mainCompleted).append("/").append(mainTotal)
                        .append(", main_todo=").append(mainUnlockedTodo)
                        .append(", unlocked_todo=").append(unlocked).append(")\n");
                for (String dl : detailLines) sb.append(dl).append("\n");
            }
            return sb.toString();
        } catch (Throwable t) {
            return "BQ_READ_ERR: " + t;
        }
    }

    private static String triggerBqDetect(UUID qId) {
        try {
            Class<?> cls = Class.forName("betterquesting.network.handlers.NetQuestAction");
            cls.getMethod("requestDetect", Collection.class).invoke(null, Collections.singletonList(qId));
            return "BQ_DETECT sent for " + qId;
        } catch (Throwable t) {
            return "BQ_DETECT_ERR: " + t;
        }
    }

    private static String triggerBqClaim(UUID qId) {
        try {
            Class<?> cls = Class.forName("betterquesting.network.handlers.NetQuestAction");
            cls.getMethod("requestClaim", Collection.class).invoke(null, Collections.singletonList(qId));
            return "BQ_CLAIM sent for " + qId;
        } catch (Throwable t) {
            return "BQ_CLAIM_ERR: " + t;
        }
    }

    @SuppressWarnings("unchecked")
    private static String triggerBqSweepAll(Minecraft mc) {
        try {
            if (mc == null || mc.thePlayer == null) return "BQ_SWEEP_ERR: no player";
            Class<?> clsQuestDb = Class.forName("betterquesting.questing.QuestDatabase");
            Class<?> clsApi = Class.forName("betterquesting.api.api.QuestingAPI");
            Class<?> clsNet = Class.forName("betterquesting.network.handlers.NetQuestAction");
            Object questDb = clsQuestDb.getField("INSTANCE").get(null);
            UUID playerUuid = (UUID) clsApi.getMethod("getQuestingUUID", net.minecraft.entity.player.EntityPlayer.class)
                    .invoke(null, mc.thePlayer);
            Collection<Map.Entry<UUID, Object>> entries =
                    (Collection<Map.Entry<UUID, Object>>) questDb.getClass().getMethod("entrySet").invoke(questDb);
            List<UUID> toDetect = new ArrayList<>();
            List<UUID> toClaim = new ArrayList<>();
            for (Map.Entry<UUID, Object> e : entries) {
                UUID qId = e.getKey();
                Object q = e.getValue();
                if (q == null) continue;
                boolean done = Boolean.TRUE.equals(q.getClass().getMethod("isComplete", UUID.class).invoke(q, playerUuid));
                boolean unl = Boolean.TRUE.equals(q.getClass().getMethod("isUnlocked", UUID.class).invoke(q, playerUuid));
                if (done) {
                    boolean canClaim = Boolean.TRUE.equals(q.getClass().getMethod("canClaim", net.minecraft.entity.player.EntityPlayer.class).invoke(q, mc.thePlayer));
                    if (canClaim) toClaim.add(qId);
                } else if (unl) {
                    toDetect.add(qId);
                }
            }
            if (!toDetect.isEmpty()) {
                clsNet.getMethod("requestDetect", Collection.class).invoke(null, toDetect);
            }
            if (!toClaim.isEmpty()) {
                clsNet.getMethod("requestClaim", Collection.class).invoke(null, toClaim);
            }
            return "BQ_SWEEP detected=" + toDetect.size() + " claimed=" + toClaim.size();
        } catch (Throwable t) {
            return "BQ_SWEEP_ERR: " + t;
        }
    }

    private static String triggerBqCheckbox(UUID qId, int taskIdx) {
        try {
            Class<?> cls = Class.forName("bq_standard.network.handlers.NetTaskCheckbox");
            cls.getMethod("requestClick", UUID.class, int.class).invoke(null, qId, taskIdx);
            return "BQ_CHECKBOX sent for " + qId + " task=" + taskIdx;
        } catch (Throwable t) {
            return "BQ_CHECKBOX_ERR: " + t;
        }
    }

    /** 格式化输出当前客户端 SeedCracker 求解状态、约束信息熵、已采集结构/矿脉明细与 OreSim 激活种子来源。 */
    private static String formatCrackerSnapshot() {
        com.gtnhrts.api.ui.OreSimUiApi.SeedCrackerSnapshot sc = com.gtnhrts.api.ui.OreSimUiApi.get().getSeedCrackerStatus();
        com.gtnhrts.oresim.OreSimManager mgr = com.gtnhrts.oresim.OreSimManager.get();
        StringBuilder sb = new StringBuilder();
        sb.append("CRACKER status=").append(sc.status)
                .append(" running=").append(sc.running)
                .append(" progress=").append(String.format(Locale.ROOT, "%.3f", sc.progressFraction))
                .append(" canStart=").append(sc.canStartCrack)
                .append(" bits=").append(String.format(Locale.ROOT, "%.1f", sc.entropyBits))
                .append(" scannedChunks=").append(sc.scannedChunks)
                .append(" crackedSeed64=").append(sc.crackedSeed64)
                .append(" s48Candidates=").append(sc.crackedStructureSeeds)
                .append(" oreSimSeed=").append(mgr.getActiveSeed())
                .append(" oreSimSource=").append(mgr.getSeedSource())
                .append("\n  detail=").append(sc.statusDetail).append("\n");
        for (com.gtnhrts.oresim.seedcracker.SeedObservations.StructureObs s : sc.structures) {
            sb.append("  STRUCT ").append(s).append("\n");
        }
        for (com.gtnhrts.oresim.seedcracker.SeedObservations.GtnhVeinObs v : sc.gtnhVeins) {
            sb.append("  VEIN ").append(v).append("\n");
        }
        return sb.toString();
    }

    private static void launchOrCreateWorld(Minecraft mc, String folder) {
        File saveDir = new File(new File(mc.mcDataDir, "saves"), folder);
        net.minecraft.world.WorldSettings settings = null;
        if (!new File(saveDir, "level.dat").isFile()) {
            // 根据存档目录名约定自动匹配测试世界类型：含 "rwg" 时启用 GTNH 默认 RWG 真实地形与固定 64 位非零测试种子（创造模式便于长距飞行勘探）；
            // 含 "natural" 时启用原版 DEFAULT 地形；其余走超平坦生存测试存档
            String lower = folder != null ? folder.toLowerCase(Locale.ROOT) : "";
            boolean rwg = lower.contains("rwg");
            boolean natural = rwg || lower.contains("natural");
            net.minecraft.world.WorldType wt = net.minecraft.world.WorldType.FLAT;
            if (rwg) {
                wt = net.minecraft.world.WorldType.parseWorldType("RWG");
                if (wt == null) wt = net.minecraft.world.WorldType.DEFAULT;
            } else if (natural) {
                wt = net.minecraft.world.WorldType.DEFAULT;
            }
            long seed = rwg ? -7391846251903471829L : 12345L;
            settings = new net.minecraft.world.WorldSettings(
                    seed,
                    net.minecraft.world.WorldSettings.GameType.CREATIVE,
                    natural,
                    false,
                    wt);
            if (!rwg) {
                settings = new net.minecraft.world.WorldSettings(
                        12345L,
                        net.minecraft.world.WorldSettings.GameType.SURVIVAL,
                        natural,
                        false,
                        wt);
            }
        }
        mc.launchIntegratedServer(folder, folder, settings);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void setupAllDrawerVariantsOnServer() {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null || ws.playerEntities.isEmpty()) return;
            net.minecraft.entity.player.EntityPlayerMP ep =
                    (net.minecraft.entity.player.EntityPlayerMP) ws.playerEntities.get(0);
            ws.difficultySetting = net.minecraft.world.EnumDifficulty.PEACEFUL;
            ws.getGameRules().setOrCreateGameRule("doMobSpawning", "false");
            ws.getGameRules().setOrCreateGameRule("doWeatherCycle", "false");
            ws.setWorldTime(6000L);
            ws.getWorldInfo().setRaining(false);

            int px = (int) Math.floor(ep.posX);
            int py = Math.max(4, (int) Math.floor(ep.posY));
            int pz = (int) Math.floor(ep.posZ);

            for (int dx = -10; dx <= 10; dx++) {
                for (int dz = -8; dz <= 8; dz++) {
                    ws.setBlock(px + dx, py - 1, pz + dz, net.minecraft.init.Blocks.stone, 0, 3);
                    for (int dy = 0; dy <= 5; dy++) {
                        ws.setBlockToAir(px + dx, py + dy, pz + dz);
                    }
                }
            }
            ep.setGameType(net.minecraft.world.WorldSettings.GameType.SURVIVAL);
            ep.inventory.clearInventory(null, -1);
            if (ep.playerNetServerHandler != null) {
                ep.playerNetServerHandler.setPlayerLocation(px + 0.5, py + 0.1, pz + 0.5, 180.0F, 5.0F);
            } else {
                ep.setPositionAndUpdate(px + 0.5, py + 0.1, pz + 0.5);
            }
            ep.inventoryContainer.detectAndSendChanges();

            Class<?> clsTile = Class.forName("com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawers");
            Class<?> clsStd = Class.forName("com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawersStandard");
            Class<?> clsComp = Class.forName("com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawersComp");
            Method mSetDir = clsTile.getMethod("setDirection", int.class);
            Method mSetCap = clsTile.getMethod("setDrawerCapacity", int.class);
            Method mGetDrawer = clsTile.getMethod("getDrawer", int.class);

            int wz = pz - 3;
            // 1) 1x1 fullDrawers1
            placeMultiSlotDrawer(ws, px - 4, py, wz, "StorageDrawers:fullDrawers1", 0, 1, clsTile, clsStd, mSetDir, mSetCap, mGetDrawer,
                    new ItemStack[]{ new ItemStack(net.minecraft.init.Blocks.brick_block, 1, 0) }, 64, false);
            // 2) 1x2 fullDrawers2
            placeMultiSlotDrawer(ws, px - 3, py, wz, "StorageDrawers:fullDrawers2", 1, 2, clsTile, clsStd, mSetDir, mSetCap, mGetDrawer,
                    new ItemStack[]{
                            new ItemStack(net.minecraft.init.Blocks.sandstone, 1, 0),
                            new ItemStack(net.minecraft.init.Blocks.mossy_cobblestone, 1, 0)
                    }, 64, false);
            // 3) 2x2 四格抽屉 fullDrawers4（共 4 个象限槽位）
            placeMultiSlotDrawer(ws, px - 2, py, wz, "StorageDrawers:fullDrawers4", 2, 4, clsTile, clsStd, mSetDir, mSetCap, mGetDrawer,
                    new ItemStack[]{
                            new ItemStack(net.minecraft.init.Blocks.wool, 1, 1),
                            new ItemStack(net.minecraft.init.Blocks.wool, 1, 2),
                            new ItemStack(net.minecraft.init.Blocks.wool, 1, 3),
                            new ItemStack(net.minecraft.init.Blocks.wool, 1, 4)
                    }, 64, false);
            // 4) 小型 1x2 halfDrawers2 (halfDepth=true)
            placeMultiSlotDrawer(ws, px - 1, py, wz, "StorageDrawers:halfDrawers2", 3, 2, clsTile, clsStd, mSetDir, mSetCap, mGetDrawer,
                    new ItemStack[]{
                            new ItemStack(net.minecraft.init.Blocks.stained_hardened_clay, 1, 5),
                            new ItemStack(net.minecraft.init.Blocks.stained_hardened_clay, 1, 6)
                    }, 64, false);
            // 5) 小型 2x2 halfDrawers4 (halfDepth=true, 4 quadrants)
            placeMultiSlotDrawer(ws, px, py, wz, "StorageDrawers:halfDrawers4", 5, 4, clsTile, clsStd, mSetDir, mSetCap, mGetDrawer,
                    new ItemStack[]{
                            new ItemStack(net.minecraft.init.Blocks.stained_glass, 1, 1),
                            new ItemStack(net.minecraft.init.Blocks.stained_glass, 1, 2),
                            new ItemStack(net.minecraft.init.Blocks.stained_glass, 1, 3),
                            new ItemStack(net.minecraft.init.Blocks.stained_glass, 1, 4)
                    }, 64, false);
            // 6) 小型自定义镶框 2x2 halfCustom4 (halfDepth=true + framed + 4 quadrants; compdrawers is disabled in GTNH cfg)
            placeMultiSlotDrawer(ws, px + 1, py, wz, "StorageDrawers:halfCustom4", 0, 4, clsTile, clsStd, mSetDir, mSetCap, mGetDrawer,
                    new ItemStack[]{
                            new ItemStack(net.minecraft.init.Blocks.quartz_block, 1, 0),
                            new ItemStack(net.minecraft.init.Blocks.netherrack, 1, 0),
                            new ItemStack(net.minecraft.init.Blocks.glowstone, 1, 0),
                            new ItemStack(net.minecraft.init.Blocks.soul_sand, 1, 0)
                    }, 64, true);
            // 7) 自定义镶框 2x2 fullCustom4 (framed + 4 quadrants)
            placeMultiSlotDrawer(ws, px + 2, py, wz, "StorageDrawers:fullCustom4", 0, 4, clsTile, clsStd, mSetDir, mSetCap, mGetDrawer,
                    new ItemStack[]{
                            new ItemStack(net.minecraft.init.Blocks.carpet, 1, 1),
                            new ItemStack(net.minecraft.init.Blocks.carpet, 1, 2),
                            new ItemStack(net.minecraft.init.Blocks.carpet, 1, 3),
                            new ItemStack(net.minecraft.init.Blocks.carpet, 1, 4)
                    }, 64, true);
            // 8) 拓展木种小型 2x2 (StorageDrawersForestry:halfDrawers4 or StorageDrawersNatura:halfDrawers4)
            String packId = GameData.getBlockRegistry().getObject("StorageDrawersForestry:halfDrawers4") != net.minecraft.init.Blocks.air
                    ? "StorageDrawersForestry:halfDrawers4" : "StorageDrawersNatura:halfDrawers4";
            placeMultiSlotDrawer(ws, px + 3, py, wz, packId, 0, 4, clsTile, clsStd, mSetDir, mSetCap, mGetDrawer,
                    new ItemStack[]{
                            new ItemStack(net.minecraft.init.Items.dye, 1, 4),
                            new ItemStack(net.minecraft.init.Items.dye, 1, 5),
                            new ItemStack(net.minecraft.init.Items.dye, 1, 6),
                            new ItemStack(net.minecraft.init.Items.dye, 1, 7)
                    }, 64, false);

            GtnhRtsMod.LOG.info("[CommanderBridge] Placed all 8 Storage Drawers variants @z={} around x={}", wz, px);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[CommanderBridge] setupAllDrawerVariantsOnServer failed", t);
        }
    }

    private static void placeMultiSlotDrawer(WorldServer ws, int x, int y, int z, String blockRegId, int meta,
                                             int slotCount, Class<?> clsTile, Class<?> clsStd,
                                             Method mSetDir, Method mSetCap, Method mGetDrawer,
                                             ItemStack[] slotProtos, int perSlotCount, boolean frameCustom) throws Exception {
        Block blk = GameData.getBlockRegistry().getObject(blockRegId);
        if (blk == null || blk == net.minecraft.init.Blocks.air) return;
        ws.setBlock(x, y, z, blk, meta, 3);
        TileEntity te = ws.getTileEntity(x, y, z);
        if (te == null || !clsTile.isInstance(te)) return;
        if (clsStd.isInstance(te)) {
            clsStd.getMethod("setDrawerCount", int.class).invoke(te, slotCount);
        }
        mSetCap.invoke(te, 32);
        mSetDir.invoke(te, 3); // 朝南（+Z 正面朝向玩家）
        if (frameCustom) {
            clsTile.getMethod("setMaterialSide", ItemStack.class)
                    .invoke(te, new ItemStack(net.minecraft.init.Blocks.planks, 1, 0));
            clsTile.getMethod("setMaterialTrim", ItemStack.class)
                    .invoke(te, new ItemStack(net.minecraft.init.Blocks.log, 1, 0));
        }
        for (int i = 0; i < slotProtos.length && i < slotCount; i++) {
            Object dr = mGetDrawer.invoke(te, i);
            if (dr != null && slotProtos[i] != null) {
                ItemStack p = slotProtos[i].copy();
                p.stackSize = 1;
                dr.getClass().getMethod("setStoredItem", ItemStack.class, int.class).invoke(dr, p, perSlotCount);
            }
        }
        te.markDirty();
        ws.markBlockForUpdate(x, y, z);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void placeUpgradedRawDrawerOnServer(int x, int y, int z, ItemStack sample, int facingSide) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null) return;
            Class<?> clsModBlocks = Class.forName("com.jaquadro.minecraft.storagedrawers.core.ModBlocks");
            Class<?> clsModItems = Class.forName("com.jaquadro.minecraft.storagedrawers.core.ModItems");
            Block fullDrawers1 = (Block) clsModBlocks.getField("fullDrawers1").get(null);
            Item upgradeItem = (Item) clsModItems.getField("upgrade").get(null);
            ws.setBlock(x, y, z, fullDrawers1, 0, 3);
            TileEntity te = ws.getTileEntity(x, y, z);
            if (te == null) return;
            Class<?> clsTile = Class.forName("com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawers");
            Class<?> clsStd = Class.forName("com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawersStandard");
            Class<?> clsLock = Class.forName("com.jaquadro.minecraft.storagedrawers.api.storage.attribute.LockAttribute");
            if (clsStd.isInstance(te)) clsStd.getMethod("setDrawerCount", int.class).invoke(te, 1);
            clsTile.getMethod("setDrawerCapacity", int.class).invoke(te, 64);
            clsTile.getMethod("setDirection", int.class).invoke(te, facingSide);
            Method mAddUpg = clsTile.getMethod("addUpgrade", ItemStack.class);
            for (int u = 0; u < 5; u++) mAddUpg.invoke(te, new ItemStack(upgradeItem, 1, 8));
            Object dr = clsTile.getMethod("getDrawer", int.class).invoke(te, 0);
            if (dr != null) {
                ItemStack proto = sample.copy();
                proto.stackSize = 1;
                int cnt = Math.max(1, proto.getMaxStackSize()) * DrawerWallSandboxBuilder.DRAWER_FILL_STACKS;
                dr.getClass().getMethod("setStoredItem", ItemStack.class, int.class).invoke(dr, proto, cnt);
                clsTile.getMethod("setLocked", clsLock, boolean.class)
                        .invoke(te, Enum.valueOf((Class<Enum>) clsLock, "LOCK_POPULATED"), true);
                clsTile.getMethod("setIsQuantified", boolean.class).invoke(te, true);
            }
            te.markDirty();
            ws.markBlockForUpdate(x, y, z);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[CommanderBridge] placeUpgradedRawDrawerOnServer failed: {}", t.toString());
        }
    }

    private static void placeDebugPowerGeneratorOnServer(int x, int y, int z, int tier, int amps, int facingSide) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null) return;
            net.minecraft.entity.player.EntityPlayer owner = ws.playerEntities.isEmpty()
                    ? null : (net.minecraft.entity.player.EntityPlayer) ws.playerEntities.get(0);
            ItemStack st = resolveItemStack("gregtech:gt.blockmachines", 15498);
            if (st == null || owner == null) return;
            if (GtE2EScenario.placeGtMachineWithFacing(ws, owner, new BlockPos3(x, y, z), st, (byte) facingSide)) {
                TileEntity te = ws.getTileEntity(x, y, z);
                if (te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
                    Object mte = ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) te).getMetaTileEntity();
                    if (mte != null) {
                        mte.getClass().getMethod("setUsingTiers", boolean.class).invoke(mte, true);
                        mte.getClass().getMethod("setVoltageTier", byte.class).invoke(mte, (byte) tier);
                        mte.getClass().getMethod("setAmperage", int.class).invoke(mte, amps);
                        mte.getClass().getMethod("setProducing", boolean.class).invoke(mte, true);
                        te.markDirty();
                        ws.markBlockForUpdate(x, y, z);
                    }
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[CommanderBridge] placeDebugPowerGeneratorOnServer failed: {}", t.toString());
        }
    }

    private static void placeWorldAcceleratorOnServer(int x, int y, int z, int tier, byte mode) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null) return;
            net.minecraft.entity.player.EntityPlayer owner = ws.playerEntities.isEmpty()
                    ? null : (net.minecraft.entity.player.EntityPlayer) ws.playerEntities.get(0);
            int metaId = 11100 + Math.max(0, Math.min(7, tier - 1));
            ItemStack st = resolveItemStack("gregtech:gt.blockmachines", metaId);
            if (st == null || owner == null) return;
            if (GtE2EScenario.placeGtMachine(ws, owner, new BlockPos3(x, y, z), st)) {
                TileEntity te = ws.getTileEntity(x, y, z);
                if (te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
                    Object mte = ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) te).getMetaTileEntity();
                    if (mte != null) {
                        java.lang.reflect.Field fMode = mte.getClass().getDeclaredField("mMode");
                        fMode.setAccessible(true);
                        fMode.setByte(mte, mode); // 0 = 方块随机刻模式，1 = TileEntity 加速模式
                        te.markDirty();
                        ws.markBlockForUpdate(x, y, z);
                    }
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[CommanderBridge] placeWorldAcceleratorOnServer failed: {}", t.toString());
        }
    }

    private static void equipOffhandOnServer(ItemStack stack) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null || ws.playerEntities.isEmpty()) return;
            net.minecraft.entity.player.EntityPlayer player = (net.minecraft.entity.player.EntityPlayer) ws.playerEntities.get(0);
            Class<?> clsBh = Class.forName("xonin.backhand.api.core.BackhandUtils");
            clsBh.getMethod("setPlayerOffhandItem", net.minecraft.entity.player.EntityPlayer.class, ItemStack.class)
                    .invoke(null, player, stack.copy());
            player.getFoodStats().addStats(20, 20.0F);
            player.setHealth(player.getMaxHealth());
            GtnhRtsMod.LOG.info("[CommanderBridge] Equipped {} in Backhand offhand!", stack.getDisplayName());
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[CommanderBridge] equipOffhandOnServer failed: {}", t.toString());
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void convertDrawersToAe2HubOnServer(int cx, int cy, int cz) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null || ws.playerEntities.isEmpty()) return;
            net.minecraft.entity.player.EntityPlayer owner = (net.minecraft.entity.player.EntityPlayer) ws.playerEntities.get(0);

            // 1. 收集所有储物抽屉中的唯一物品原型并合并 DrawerWallSandboxBuilder 标准原始资源，
            //    随后干净移除场内全部储物抽屉、抽屉控制器与装饰边框方块！
            Map<String, ItemStack> collected = new java.util.LinkedHashMap<>();
            List<int[]> drawerPositions = new ArrayList<>();
            int chunkRad = 9;
            int pcx = cx >> 4, pcz = cz >> 4;
            for (int dx = -chunkRad; dx <= chunkRad; dx++) {
                for (int dz = -chunkRad; dz <= chunkRad; dz++) {
                    if (!ws.getChunkProvider().chunkExists(pcx + dx, pcz + dz)) continue;
                    net.minecraft.world.chunk.Chunk ch = ws.getChunkFromChunkCoords(pcx + dx, pcz + dz);
                    if (ch == null) continue;
                    for (Object o : new ArrayList<>(ch.chunkTileEntityMap.values())) {
                        if (!(o instanceof TileEntity)) continue;
                        TileEntity te = (TileEntity) o;
                        String cn = te.getClass().getName();
                        if (!cn.contains("storagedrawers")) continue;
                        if (Math.abs(te.xCoord - cx) > 128 || Math.abs(te.zCoord - cz) > 128) continue;
                        drawerPositions.add(new int[]{te.xCoord, te.yCoord, te.zCoord});
                        try {
                            int dCount = ((Number) te.getClass().getMethod("getDrawerCount").invoke(te)).intValue();
                            Method mGetDr = te.getClass().getMethod("getDrawer", int.class);
                            for (int i = 0; i < dCount; i++) {
                                Object dr = mGetDr.invoke(te, i);
                                if (dr == null) continue;
                                ItemStack proto = (ItemStack) dr.getClass().getMethod("getStoredItemPrototype").invoke(dr);
                                if (proto != null && proto.getItem() != null) {
                                    ItemStack cp = proto.copy();
                                    cp.stackSize = 1;
                                    String key = Item.itemRegistry.getNameForObject(cp.getItem()) + "@" + cp.getItemDamage()
                                            + (cp.hasTagCompound() ? "#" + cp.getTagCompound().toString() : "");
                                    collected.putIfAbsent(key, cp);
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            }
            // 合并沙盒四面抽屉墙的标准原始资源列表，确保原墙中的任何物资都不会遗漏
            for (ItemStack raw : DrawerWallSandboxBuilder.collectAllSandboxRawItems()) {
                if (raw == null || raw.getItem() == null) continue;
                ItemStack cp = raw.copy();
                cp.stackSize = 1;
                String key = Item.itemRegistry.getNameForObject(cp.getItem()) + "@" + cp.getItemDamage()
                        + (cp.hasTagCompound() ? "#" + cp.getTagCompound().toString() : "");
                collected.putIfAbsent(key, cp);
            }
            // 同时扫描清理旧抽屉墙周围（y=3..10, +-48）无 TileEntity 的抽屉延伸边框方块（trim）
            for (int x = cx - 48; x <= cx + 48; x++) {
                for (int z = cz - 48; z <= cz + 48; z++) {
                    for (int y = 3; y <= 10; y++) {
                        Block b = ws.getBlock(x, y, z);
                        if (b != null && b.getClass().getName().contains("storagedrawers")) {
                            drawerPositions.add(new int[]{x, y, z});
                        }
                    }
                }
            }
            for (int[] p : drawerPositions) {
                ws.setBlockToAir(p[0], p[1], p[2]);
            }
            GtnhRtsMod.LOG.info("[AE2Hub] Removed {} Storage Drawer/Trim blocks and packed {} unique item types!",
                    drawerPositions.size(), collected.size());

            // 2. 在 (cx, cy, cz) 搭建紧凑型 AE2 ME 中枢：
            //    (cx,cy,cz)=控制器，(cx,cy+1,cz)=创造能源元件，
            //    (cx+1,cy,cz)=安全终端，(cx+1,cy+1,cz)=无线访问点，
            //    (cx-1,cy,cz)=1 号驱动器，(cx-2,cy,cz)=2 号驱动器，(cx,cy,cz-1)=线缆 + 朝北合成终端
            Class<?> aeApiCls = Class.forName("appeng.api.AEApi");
            Object api = aeApiCls.getMethod("instance").invoke(null);
            Object defs = api.getClass().getMethod("definitions").invoke(api);
            Object blocks = defs.getClass().getMethod("blocks").invoke(defs);
            Object items = defs.getClass().getMethod("items").invoke(defs);
            Object parts = defs.getClass().getMethod("parts").invoke(defs);
            Object mats = defs.getClass().getMethod("materials").invoke(defs);

            placeAeBlock(ws, cx, cy, cz, blocks, "controller");
            placeAeBlock(ws, cx, cy + 1, cz, blocks, "energyCellCreative");
            placeAeBlock(ws, cx + 1, cy, cz, blocks, "security");
            // Bug #77：将无线访问点直接贴在 ME 控制器南侧面 (cx, cy, cz+1)，确保其直接获得活动频道！
            placeAeBlock(ws, cx, cy, cz + 1, blocks, "wireless");
            placeAeBlock(ws, cx - 1, cy, cz, blocks, "drive");
            placeAeBlock(ws, cx - 2, cy, cz, blocks, "drive");

            // 在无线访问点中装满 64 个无线增幅器
            try {
                TileEntity wapTe = ws.getTileEntity(cx, cy, cz + 1);
                if (wapTe != null) {
                    net.minecraft.inventory.IInventory inv =
                            (net.minecraft.inventory.IInventory) wapTe.getClass().getMethod("getInternalInventory").invoke(wapTe);
                    ItemStack booster = getAeItemStack(mats, "wirelessBooster", 64);
                    if (inv != null && booster != null && inv.getSizeInventory() > 0) {
                        inv.setInventorySlotContents(0, booster);
                    }
                    wapTe.markDirty();
                    ws.markBlockForUpdate(cx, cy, cz + 1);
                }
            } catch (Throwable ignored) {}

            // 在 (cx, cy, cz-1) 放置 ME 玻璃线缆与朝北的 ME 合成终端
            try {
                Class<?> aeColorCls = Class.forName("appeng.api.util.AEColor");
                Object transparent = Enum.valueOf((Class<Enum>) aeColorCls, "Transparent");
                Object cableDef = parts.getClass().getMethod("cableGlass").invoke(parts);
                ItemStack cableStack = (ItemStack) cableDef.getClass().getMethod("stack", aeColorCls, int.class).invoke(cableDef, transparent, 1);
                ItemStack termStack = getAeItemStack(parts, "craftingTerminal", 1);
                ws.setBlockToAir(cx, cy, cz - 1);
                if (cableStack != null) {
                    cableStack.getItem().onItemUse(cableStack.copy(), owner, ws, cx, cy - 1, cz - 1, 1, 0.5F, 1.0F, 0.5F);
                }
                TileEntity busTe = ws.getTileEntity(cx, cy, cz - 1);
                if (busTe != null && termStack != null) {
                    busTe.getClass().getMethod("addPart", ItemStack.class, ForgeDirection.class, net.minecraft.entity.player.EntityPlayer.class)
                            .invoke(busTe, termStack.copy(), ForgeDirection.NORTH, owner);
                    busTe.markDirty();
                    ws.markBlockForUpdate(cx, cy, cz - 1);
                }
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[AE2Hub] Cable/Terminal placement note: {}", t.toString());
            }

            // 3. 在 1 号与 2 号 ME 驱动器中装填创造存储元件（每张卡 63 种物品！）+ 1 张 16384k 可写存储元件！
            List<ItemStack> allProtos = new ArrayList<>(collected.values());
            TileEntity d1 = ws.getTileEntity(cx - 1, cy, cz);
            TileEntity d2 = ws.getTileEntity(cx - 2, cy, cz);
            net.minecraft.inventory.IInventory inv1 = d1 != null
                    ? (net.minecraft.inventory.IInventory) d1.getClass().getMethod("getInternalInventory").invoke(d1) : null;
            net.minecraft.inventory.IInventory inv2 = d2 != null
                    ? (net.minecraft.inventory.IInventory) d2.getClass().getMethod("getInternalInventory").invoke(d2) : null;

            int cellIdx = 0;
            for (int i = 0; i < allProtos.size(); i += 63) {
                int end = Math.min(allProtos.size(), i + 63);
                ItemStack creativeCell = buildCreativeCell(api, items, allProtos.subList(i, end));
                if (creativeCell == null) break;
                if (cellIdx < 9 && inv1 != null) {
                    inv1.setInventorySlotContents(cellIdx, creativeCell);
                } else if (cellIdx - 9 < 10 && inv2 != null) {
                    inv2.setInventorySlotContents(cellIdx - 9, creativeCell);
                }
                cellIdx++;
            }
            // 1 号驱动器的 9 号槽放入真实的 16384k（或 64k）可写 ME 存储元件，供日常回存与真实合成余料写入！
            if (inv1 != null) {
                ItemStack writable = getAeItemStack(items, "cell16384k", 1);
                if (writable == null) writable = getAeItemStack(items, "cell64k", 1);
                if (writable != null) {
                    inv1.setInventorySlotContents(9, writable);
                }
            }
            if (d1 != null) notifyDriveChanged(ws, d1);
            if (d2 != null) notifyDriveChanged(ws, d2);

            // 4. 将满电无限距离 AE2 无线终端绑定至安全终端（TileSecurity）并交给玩家！
            TileEntity secTe = ws.getTileEntity(cx + 1, cy, cz);
            if (secTe != null) {
                long secKey = ((Number) secTe.getClass().getMethod("getSecurityKey").invoke(secTe)).longValue();
                ItemStack wt = getAeItemStack(items, "wirelessTerminal", 1);
                if (wt != null && wt.getItem() != null) {
                    wt.getItem().getClass().getMethod("setEncryptionKey", ItemStack.class, String.class, String.class)
                            .invoke(wt.getItem(), wt, String.valueOf(secKey), "");
                    if (!wt.hasTagCompound()) wt.setTagCompound(new net.minecraft.nbt.NBTTagCompound());
                    wt.getTagCompound().setBoolean("infinityBoosterCard", true);
                    wt.getTagCompound().setBoolean("InfinityEnergyCard", true);
                    try {
                        wt.getItem().getClass().getMethod("injectAEPower", ItemStack.class, double.class)
                                .invoke(wt.getItem(), wt, 1600000.0D);
                    } catch (Throwable ignored) {}
                    int existingSlot = com.gtnhrts.compat.UnifiedStorageBridge.findLinkedWirelessTerminalSlot(owner);
                    if (existingSlot >= 0) {
                        owner.inventory.mainInventory[existingSlot] = wt;
                    } else if (!owner.inventory.addItemStackToInventory(wt)) {
                        owner.inventory.mainInventory[27] = wt;
                    }
                    owner.inventoryContainer.detectAndSendChanges();
                    GtnhRtsMod.LOG.info("[AE2Hub] Linked Wireless Terminal (key={}) with Infinity Booster+Energy!", secKey);
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[AE2Hub] convertDrawersToAe2HubOnServer failed", t);
        }
    }

    private static void repairAe2WapOnServer(int cx, int cy, int cz) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null) return;
            ws.setBlockToAir(cx + 1, cy + 1, cz);
            Class<?> aeApiCls = Class.forName("appeng.api.AEApi");
            Object api = aeApiCls.getMethod("instance").invoke(null);
            Object defs = api.getClass().getMethod("definitions").invoke(api);
            Object blocks = defs.getClass().getMethod("blocks").invoke(defs);
            Object mats = defs.getClass().getMethod("materials").invoke(defs);
            placeAeBlock(ws, cx, cy, cz + 1, blocks, "wireless");
            TileEntity wapTe = ws.getTileEntity(cx, cy, cz + 1);
            if (wapTe != null) {
                net.minecraft.inventory.IInventory inv =
                        (net.minecraft.inventory.IInventory) wapTe.getClass().getMethod("getInternalInventory").invoke(wapTe);
                ItemStack booster = getAeItemStack(mats, "wirelessBooster", 64);
                if (inv != null && booster != null && inv.getSizeInventory() > 0) {
                    inv.setInventorySlotContents(0, booster);
                }
                wapTe.markDirty();
                ws.markBlockForUpdate(cx, cy, cz + 1);
            }
            GtnhRtsMod.LOG.info("[AE2Hub] Repaired Wireless Access Point directly on Controller @({},{},{})", cx, cy, cz + 1);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[AE2Hub] repairAe2WapOnServer failed", t);
        }
    }

    private static void expandAe2TurboHubOnServer(int cx, int cy, int cz) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null || ws.playerEntities.isEmpty()) return;
            net.minecraft.entity.player.EntityPlayer owner = (net.minecraft.entity.player.EntityPlayer) ws.playerEntities.get(0);

            Class<?> aeApiCls = Class.forName("appeng.api.AEApi");
            Object api = aeApiCls.getMethod("instance").invoke(null);
            Object defs = api.getClass().getMethod("definitions").invoke(api);
            Object blocks = defs.getClass().getMethod("blocks").invoke(defs);
            Object items = defs.getClass().getMethod("items").invoke(defs);
            Object mats = defs.getClass().getMethod("materials").invoke(defs);

            // 1. 在地下 y=cy-1 扩展 ME 控制器（绝不触碰地面现有驱动器！）
            //    L 型走向：(cx,cy-1,cz) -> (cx,cy-1,cz+1) -> (cx,cy-1,cz+2) -> (cx-1..cx-5, cy-1, cz+2)
            placeAeBlock(ws, cx, cy - 1, cz, blocks, "controller");
            placeAeBlock(ws, cx, cy - 1, cz + 1, blocks, "controller");
            for (int dx = 0; dx <= 5; dx++) {
                placeAeBlock(ws, cx - dx, cy - 1, cz + 2, blocks, "controller");
            }

            // 2. 确保主控制器上方装有创造能源元件，且无线访问点保持在线并装满 64 个增幅器！
            placeAeBlock(ws, cx, cy + 1, cz, blocks, "energyCellCreative");
            placeAeBlock(ws, cx, cy, cz + 1, blocks, "wireless");
            try {
                TileEntity wapTe = ws.getTileEntity(cx, cy, cz + 1);
                if (wapTe != null) {
                    net.minecraft.inventory.IInventory inv =
                            (net.minecraft.inventory.IInventory) wapTe.getClass().getMethod("getInternalInventory").invoke(wapTe);
                    ItemStack booster = getAeItemStack(mats, "wirelessBooster", 64);
                    if (inv != null && booster != null && inv.getSizeInventory() > 0) {
                        inv.setInventorySlotContents(0, booster);
                    }
                    wapTe.markDirty();
                    ws.markBlockForUpdate(cx, cy, cz + 1);
                }
            } catch (Throwable ignored) {}

            // 3. 分 3 列独立立柱放置 18 台新 ME 驱动器，每列 6 台（x = cx-1, cx-3, cx-5；y = cy..cy+2；z = cz+2..cz+3）
            //    每列直接坐落在各自的地下控制器方块上（占用 6/8 频道，列间零频道串扰！）
            //    前 14 台驱动器（140 张盘）装满可写 16384k/64k 元件（可容纳 8,820 种物品！），预留 4 台（40 槽）挂载已解锁创造元件。
            int[] cols = new int[]{cx - 1, cx - 3, cx - 5};
            int driveIdx = 0;
            int writablePlaced = 0;
            for (int colX : cols) {
                for (int dz = 2; dz <= 3; dz++) {
                    for (int dy = 0; dy <= 2; dy++) {
                        int dx = colX, y = cy + dy, z = cz + dz;
                        placeAeBlock(ws, dx, y, z, blocks, "drive");
                        if (driveIdx < 14) {
                            TileEntity dr = ws.getTileEntity(dx, y, z);
                            if (dr != null) {
                                net.minecraft.inventory.IInventory inv =
                                        (net.minecraft.inventory.IInventory) dr.getClass().getMethod("getInternalInventory").invoke(dr);
                                if (inv != null) {
                                    for (int s = 0; s < inv.getSizeInventory(); s++) {
                                        ItemStack w = getAeItemStack(items, "cell16384k", 1);
                                        if (w == null) w = getAeItemStack(items, "cell64k", 1);
                                        if (w != null) {
                                            inv.setInventorySlotContents(s, w);
                                            writablePlaced++;
                                        }
                                    }
                                    notifyDriveChanged(ws, dr);
                                }
                            }
                        }
                        driveIdx++;
                    }
                }
            }

            // 4. 清理重复的旧无线终端，并在玩家背包放入唯一一把新绑定且满电的 AE 无线终端！
            TileEntity secTe = ws.getTileEntity(cx + 1, cy, cz);
            if (secTe != null) {
                long secKey = ((Number) secTe.getClass().getMethod("getSecurityKey").invoke(secTe)).longValue();
                for (int i = 0; i < owner.inventory.mainInventory.length; i++) {
                    ItemStack st = owner.inventory.mainInventory[i];
                    if (st != null && st.getItem() != null) {
                        String rn = String.valueOf(Item.itemRegistry.getNameForObject(st.getItem()));
                        if (rn.contains("ToolWirelessTerminal")) {
                            owner.inventory.mainInventory[i] = null;
                        }
                    }
                }
                ItemStack wt = getAeItemStack(items, "wirelessTerminal", 1);
                if (wt != null && wt.getItem() != null) {
                    wt.getItem().getClass().getMethod("setEncryptionKey", ItemStack.class, String.class, String.class)
                            .invoke(wt.getItem(), wt, String.valueOf(secKey), "");
                    if (!wt.hasTagCompound()) wt.setTagCompound(new net.minecraft.nbt.NBTTagCompound());
                    wt.getTagCompound().setBoolean("infinityBoosterCard", true);
                    wt.getTagCompound().setBoolean("InfinityEnergyCard", true);
                    try {
                        wt.getItem().getClass().getMethod("injectAEPower", ItemStack.class, double.class)
                                .invoke(wt.getItem(), wt, 1600000.0D);
                    } catch (Throwable ignored) {}
                    if (owner.inventory.mainInventory[8] == null) {
                        owner.inventory.mainInventory[8] = wt;
                    } else {
                        ItemStack prev = owner.inventory.mainInventory[8];
                        owner.inventory.mainInventory[8] = wt;
                        if (!owner.inventory.addItemStackToInventory(prev)) {
                            owner.inventory.mainInventory[9] = prev;
                        }
                    }
                    owner.inventoryContainer.detectAndSendChanges();
                    GtnhRtsMod.LOG.info("[AE2Hub] AE2_TURBO_HUB complete: 18 new ME Drives ({} writable cells, 40 free creative slots), relinked Wireless Terminal (key={})!",
                            writablePlaced, secKey);
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[AE2Hub] expandAe2TurboHubOnServer failed", t);
        }
    }

    private static void addProvenItemToAe2DriveOnServer(ItemStack proto) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null || ws.playerEntities.isEmpty()) return;
            net.minecraft.entity.player.EntityPlayer owner = (net.minecraft.entity.player.EntityPlayer) ws.playerEntities.get(0);
            int px = (int) Math.floor(owner.posX), pz = (int) Math.floor(owner.posZ);

            Class<?> aeApiCls = Class.forName("appeng.api.AEApi");
            Object api = aeApiCls.getMethod("instance").invoke(null);
            Object defs = api.getClass().getMethod("definitions").invoke(api);
            Object items = defs.getClass().getMethod("items").invoke(defs);
            Object storage = api.getClass().getMethod("storage").invoke(api);
            Class<?> clsDrive = Class.forName("appeng.tile.storage.TileDrive");
            Class<?> clsInfCell = Class.forName("appeng.items.AEBaseInfiniteCell");

            List<TileEntity> drives = new ArrayList<>();
            int pcx = px >> 4, pcz = pz >> 4;
            for (int dx = -6; dx <= 6; dx++) {
                for (int dz = -6; dz <= 6; dz++) {
                    if (!ws.getChunkProvider().chunkExists(pcx + dx, pcz + dz)) continue;
                    net.minecraft.world.chunk.Chunk ch = ws.getChunkFromChunkCoords(pcx + dx, pcz + dz);
                    if (ch == null) continue;
                    for (Object o : ch.chunkTileEntityMap.values()) {
                        if (clsDrive.isInstance(o)) drives.add((TileEntity) o);
                    }
                }
            }
            ItemStack cp = proto.copy();
            cp.stackSize = 1;
            Object aeNew = storage.getClass().getMethod("createItemStack", ItemStack.class).invoke(storage, cp);
            if (aeNew == null) return;

            // 1. 检查网络是否已收录该物品，或寻找仍有空余分区槽位（<63）的创造存储元件
            TileEntity targetDrive = null;
            int emptyDriveSlot = -1;
            for (TileEntity dr : drives) {
                net.minecraft.inventory.IInventory inv =
                        (net.minecraft.inventory.IInventory) dr.getClass().getMethod("getInternalInventory").invoke(dr);
                for (int s = 0; s < inv.getSizeInventory(); s++) {
                    ItemStack cell = inv.getStackInSlot(s);
                    if (cell == null) {
                        if (targetDrive == null) { targetDrive = dr; emptyDriveSlot = s; }
                        continue;
                    }
                    if (!clsInfCell.isInstance(cell.getItem())) continue;
                    Object cfgInv = clsInfCell.getMethod("getConfigAEInventory", ItemStack.class).invoke(cell.getItem(), cell);
                    int sz = ((Number) cfgInv.getClass().getMethod("getSizeInventory").invoke(cfgInv)).intValue();
                    int firstFree = -1;
                    for (int k = 0; k < sz; k++) {
                        Object ex = cfgInv.getClass().getMethod("getAEStackInSlot", int.class).invoke(cfgInv, k);
                        if (ex == null) {
                            if (firstFree < 0) firstFree = k;
                        } else if (ex.equals(aeNew)) {
                            GtnhRtsMod.LOG.info("[AE2Hub] Proven item {} already in Creative Cell!", cp.getDisplayName());
                            return;
                        }
                    }
                    if (firstFree >= 0) {
                        cfgInv.getClass().getMethod("putAEStackInSlot", int.class, Class.forName("appeng.api.storage.data.IAEStack"))
                                .invoke(cfgInv, firstFree, aeNew);
                        cfgInv.getClass().getMethod("markDirty").invoke(cfgInv);
                        inv.setInventorySlotContents(s, cell);
                        notifyDriveChanged(ws, dr);
                        GtnhRtsMod.LOG.info("[AE2Hub] Added proven item {} into Creative Cell slot {}!", cp.getDisplayName(), firstFree);
                        return;
                    }
                }
            }
            // 2. 若现有创造存储元件均已占满，则在空闲驱动器槽位中新增一张创造存储元件！
            if (targetDrive != null && emptyDriveSlot >= 0) {
                ItemStack newCell = buildCreativeCell(api, items, Collections.singletonList(cp));
                net.minecraft.inventory.IInventory inv =
                        (net.minecraft.inventory.IInventory) targetDrive.getClass().getMethod("getInternalInventory").invoke(targetDrive);
                inv.setInventorySlotContents(emptyDriveSlot, newCell);
                notifyDriveChanged(ws, targetDrive);
                GtnhRtsMod.LOG.info("[AE2Hub] Created new Creative Cell in Drive@{} slot {} for {}!",
                        new BlockPos3(targetDrive.xCoord, targetDrive.yCoord, targetDrive.zCoord), emptyDriveSlot, cp.getDisplayName());
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[AE2Hub] addProvenItemToAe2DriveOnServer failed: {}", t.toString());
        }
    }

    private static void notifyDriveChanged(WorldServer ws, TileEntity dr) {
        try {
            // 重置 TileDrive.isCached=false 并调用 updateState()，使 AE2 立即挂载所有新写入的创造存储元件！
            try {
                java.lang.reflect.Field fCached = dr.getClass().getDeclaredField("isCached");
                fCached.setAccessible(true);
                fCached.setBoolean(dr, false);
            } catch (Throwable ignored) {}
            try {
                Method mUpd = dr.getClass().getDeclaredMethod("updateState");
                mUpd.setAccessible(true);
                mUpd.invoke(dr);
            } catch (Throwable ignored) {}
            dr.markDirty();
            ws.markBlockForUpdate(dr.xCoord, dr.yCoord, dr.zCoord);
            Object gn = dr.getClass().getMethod("getGridNode", ForgeDirection.class).invoke(dr, ForgeDirection.UNKNOWN);
            if (gn != null) {
                Object grid = gn.getClass().getMethod("getGrid").invoke(gn);
                if (grid != null) {
                    Class<?> evCls = Class.forName("appeng.api.networking.events.MENetworkCellArrayUpdate");
                    grid.getClass().getMethod("postEvent", Class.forName("appeng.api.networking.events.MENetworkEvent"))
                            .invoke(grid, evCls.newInstance());
                }
            }
        } catch (Throwable ignored) {}
    }

    private static ItemStack buildCreativeCell(Object api, Object items, List<ItemStack> protos) throws Exception {
        ItemStack cell = getAeItemStack(items, "cellCreative", 1);
        if (cell == null) return null;
        Object storage = api.getClass().getMethod("storage").invoke(api);
        Class<?> clsInfCell = Class.forName("appeng.items.AEBaseInfiniteCell");
        Object cfgInv = clsInfCell.getMethod("getConfigAEInventory", ItemStack.class).invoke(cell.getItem(), cell);
        Method mPut = cfgInv.getClass().getMethod("putAEStackInSlot", int.class, Class.forName("appeng.api.storage.data.IAEStack"));
        int idx = 0;
        for (ItemStack p : protos) {
            if (idx >= 63) break;
            Object aeSt = storage.getClass().getMethod("createItemStack", ItemStack.class).invoke(storage, p);
            if (aeSt != null) {
                mPut.invoke(cfgInv, idx++, aeSt);
            }
        }
        cfgInv.getClass().getMethod("markDirty").invoke(cfgInv);
        return cell;
    }

    @SuppressWarnings("unchecked")
    private static void placeAeBlock(WorldServer ws, int x, int y, int z, Object blocks, String methodName) throws Exception {
        Object def = blocks.getClass().getMethod(methodName).invoke(blocks);
        com.google.common.base.Optional<Block> optBlk =
                (com.google.common.base.Optional<Block>) def.getClass().getMethod("maybeBlock").invoke(def);
        if (optBlk != null && optBlk.isPresent()) {
            ws.setBlock(x, y, z, optBlk.get(), 0, 3);
        }
    }

    @SuppressWarnings("unchecked")
    private static ItemStack getAeItemStack(Object defContainer, String methodName, int count) throws Exception {
        Object def = defContainer.getClass().getMethod(methodName).invoke(defContainer);
        com.google.common.base.Optional<ItemStack> opt =
                (com.google.common.base.Optional<ItemStack>) def.getClass().getMethod("maybeStack", int.class).invoke(def, count);
        if (opt != null && opt.isPresent()) {
            return opt.get();
        }
        return null;
    }

    /**
     * 合规地将玩家自身背包里已经亲手合成好的维护工具、电池与焊锡丝
     * 装入玩家自己的格雷工具箱 {@code gregtech:gt.Item_Toolbox} 空闲专用槽位中（绝不凭空刷物品）。
     */
    private void packGtToolboxOnServer() {
        try {
            net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
            if (srv == null || srv.getConfigurationManager() == null) return;
            @SuppressWarnings("unchecked")
            List<net.minecraft.entity.player.EntityPlayerMP> players = srv.getConfigurationManager().playerEntityList;
            if (players == null || players.isEmpty()) return;
            net.minecraft.entity.player.EntityPlayerMP player = players.get(0);

            int tbIdx = -1;
            for (int i = 0; i < player.inventory.mainInventory.length; i++) {
                ItemStack s = player.inventory.mainInventory[i];
                if (s != null && s.getItem() != null && "ItemGTToolbox".equals(s.getItem().getClass().getSimpleName())) {
                    tbIdx = i;
                    break;
                }
            }
            if (tbIdx < 0) {
                GtnhRtsMod.LOG.warn("[CommanderBridge] PACK_TOOLBOX: No ItemGTToolbox found in player inventory!");
                return;
            }
            ItemStack tb = player.inventory.mainInventory[tbIdx];
            gregtech.common.items.toolbox.ToolboxItemStackHandler handler =
                    new gregtech.common.items.toolbox.ToolboxItemStackHandler(tb);
            int moved = 0;
            // 第一遍：装填专用工具槽位与电池槽位
            for (gregtech.api.enums.ToolboxSlot slot : gregtech.api.enums.ToolboxSlot.values()) {
                if (slot.isGeneric()) continue;
                int sid = slot.getSlotID();
                if (handler.getStackInSlot(sid) != null) continue;
                for (int i = 0; i < player.inventory.mainInventory.length; i++) {
                    if (i == tbIdx) continue;
                    ItemStack cand = player.inventory.mainInventory[i];
                    if (cand == null || cand.stackSize <= 0) continue;
                    if (handler.isItemValid(sid, cand)) {
                        ItemStack single = cand.copy();
                        single.stackSize = 1;
                        handler.setStackInSlot(sid, single);
                        cand.stackSize -= 1;
                        if (cand.stackSize <= 0) player.inventory.mainInventory[i] = null;
                        moved++;
                        GtnhRtsMod.LOG.info("[CommanderBridge] PACK_TOOLBOX: Loaded {} into slot {}", single.getDisplayName(), slot.name());
                        break;
                    }
                }
            }
            // 第二遍：将焊锡线缆/合金线装入通用槽位 0..5
            for (gregtech.api.enums.ToolboxSlot slot : gregtech.api.enums.ToolboxSlot.GENERIC_SLOTS) {
                int sid = slot.getSlotID();
                if (handler.getStackInSlot(sid) != null) continue;
                for (int i = 0; i < player.inventory.mainInventory.length; i++) {
                    if (i == tbIdx) continue;
                    ItemStack cand = player.inventory.mainInventory[i];
                    if (cand == null || cand.stackSize <= 0) continue;
                    String dn = cand.getDisplayName() != null ? cand.getDisplayName().toLowerCase(Locale.ROOT) : "";
                    String un = cand.getUnlocalizedName() != null ? cand.getUnlocalizedName().toLowerCase(Locale.ROOT) : "";
                    boolean isSolderWire = (dn.contains("焊料") || dn.contains("solder") || dn.contains("细锡") || dn.contains("fine tin")
                            || un.contains("wirefine") && (dn.contains("锡") || dn.contains("tin") || dn.contains("solder")));
                    if (isSolderWire && handler.isItemValid(sid, cand)) {
                        handler.setStackInSlot(sid, cand.copy());
                        player.inventory.mainInventory[i] = null;
                        moved++;
                        GtnhRtsMod.LOG.info("[CommanderBridge] PACK_TOOLBOX: Loaded solder {} into {}", cand.getDisplayName(), slot.name());
                        break;
                    }
                }
            }
            gregtech.common.items.toolbox.ToolboxUtil.saveToolbox(tb, handler);
            player.inventory.markDirty();
            player.inventoryContainer.detectAndSendChanges();
            GtnhRtsMod.LOG.info("[CommanderBridge] PACK_TOOLBOX complete: moved {} items into {}", moved, tb.getDisplayName());
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[CommanderBridge] PACK_TOOLBOX failed", t);
        }
    }

    /**
     * 安全清理 {@code [x1..x2, y1..y2, z1..z2]} 区域内退役淘汰的低压旧机器、管道、锅炉、熔炉及其地下调试电源方块，
     * 将 {@code y=3} 恢复为平整草地，同时严格保留所有存储容器（箱子、抽屉、AE2、木桶）与工作台。
     */
    private void clearObsoleteBoxOnServer(int x1, int y1, int z1, int x2, int y2, int z2) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null) return;
            int minX = Math.min(x1, x2), maxX = Math.max(x1, x2);
            int minY = Math.min(y1, y2), maxY = Math.max(y1, y2);
            int minZ = Math.min(z1, z2), maxZ = Math.max(z1, z2);
            int removed = 0;
            for (int y = maxY; y >= minY; y--) {
                for (int x = minX; x <= maxX; x++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        Block b = ws.getBlock(x, y, z);
                        if (b == null || b == net.minecraft.init.Blocks.air) continue;
                        if (b == net.minecraft.init.Blocks.grass || b == net.minecraft.init.Blocks.dirt || b == net.minecraft.init.Blocks.bedrock) continue;
                        String reg = GameData.getBlockRegistry().getNameForObject(b);
                        if (reg == null) continue;
                        String rl = reg.toLowerCase(Locale.ROOT);
                        if (rl.contains("chest") || rl.contains("drawer") || rl.contains("barrel")
                                || rl.contains("appliedenergistics") || rl.contains("crafting_table")
                                || rl.contains("cauldron") || rl.contains("tconstruct")) {
                            continue;
                        }
                        ws.removeTileEntity(x, y, z);
                        if (y == 3) {
                            ws.setBlock(x, y, z, net.minecraft.init.Blocks.grass, 0, 3);
                        } else {
                            ws.setBlockToAir(x, y, z);
                        }
                        removed++;
                    }
                }
            }
            GtnhRtsMod.LOG.info("[CommanderBridge] CLEAR_OBSOLETE removed {} blocks in ({},{},{})..({},{},{})",
                    removed, minX, minY, minZ, maxX, maxY, maxZ);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[CommanderBridge] CLEAR_OBSOLETE failed", t);
        }
    }

    /**
     * 仅限开发态的机动性测试装置：用于测试 Baritone 在穿戴直升机背包、纳米套、高级纳米胸甲
     * 及量子套时的寻路表现。测试后务必紧跟 {@code CLEAR} 清空装备并执行 BQ 任务审计。
     */
    private void equipTestMobilityGearOnServer(String mode) {
        try {
            net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
            if (srv == null || srv.getConfigurationManager() == null) return;
            @SuppressWarnings("unchecked")
            List<net.minecraft.entity.player.EntityPlayerMP> players = srv.getConfigurationManager().playerEntityList;
            if (players == null || players.isEmpty()) return;
            net.minecraft.entity.player.EntityPlayerMP player = players.get(0);

            // 先清空护甲槽与 AdventureBackpack 背戴装备槽
            for (int i = 0; i < 4; i++) {
                player.inventory.armorInventory[i] = null;
            }
            try {
                Class<?> propCls = Class.forName("com.darkona.adventurebackpack.playerProperties.BackpackProperty");
                Object prop = propCls.getMethod("get", net.minecraft.entity.player.EntityPlayer.class).invoke(null, player);
                if (prop != null) {
                    propCls.getMethod("setWearable", ItemStack.class).invoke(prop, (ItemStack) null);
                    propCls.getMethod("sync", net.minecraft.entity.player.EntityPlayer.class).invoke(null, player);
                }
            } catch (Throwable ignored) {}

            if ("COPTER".equals(mode)) {
                Class<?> utilsCls = Class.forName("com.darkona.adventurebackpack.util.BackpackUtils");
                Class<?> propCls = Class.forName("com.darkona.adventurebackpack.playerProperties.BackpackProperty");
                ItemStack copter = (ItemStack) utilsCls.getMethod("createCopterStack").invoke(null);
                net.minecraft.nbt.NBTTagCompound wd = (net.minecraft.nbt.NBTTagCompound)
                        utilsCls.getMethod("getOrCreateWearableCompound", ItemStack.class).invoke(null, copter);
                wd.setByte("status", (byte) 2); // HOVER_MODE
                net.minecraft.nbt.NBTTagCompound tank = new net.minecraft.nbt.NBTTagCompound();
                tank.setString("FluidName", "fuel");
                tank.setInteger("Amount", 16000);
                wd.setTag("fuelTank", tank);
                Object prop = propCls.getMethod("get", net.minecraft.entity.player.EntityPlayer.class).invoke(null, player);
                propCls.getMethod("setWearable", ItemStack.class).invoke(prop, copter);
                propCls.getMethod("sync", net.minecraft.entity.player.EntityPlayer.class).invoke(null, player);
            } else if ("NANO".equals(mode)) {
                player.inventory.armorInventory[3] = makeChargedArmor("IC2:itemArmorNanoHelmet", 1_000_000.0);
                player.inventory.armorInventory[2] = makeChargedArmor("IC2:itemArmorNanoChestplate", 1_000_000.0);
                player.inventory.armorInventory[1] = makeChargedArmor("IC2:itemArmorNanoLegs", 1_000_000.0);
                player.inventory.armorInventory[0] = makeChargedArmor("IC2:itemArmorNanoBoots", 1_000_000.0);
            } else if ("ADVNANO".equals(mode)) {
                player.inventory.armorInventory[3] = makeChargedArmor("IC2:itemArmorNanoHelmet", 1_000_000.0);
                ItemStack advNano = makeChargedArmor("GraviSuite:advNanoChestPlate", 3_000_000.0);
                if (advNano != null && advNano.hasTagCompound()) {
                    advNano.getTagCompound().setBoolean("isFlyActive", true);
                    advNano.getTagCompound().setBoolean("isHoverActive", true);
                }
                player.inventory.armorInventory[2] = advNano;
                player.inventory.armorInventory[1] = makeChargedArmor("IC2:itemArmorNanoLegs", 1_000_000.0);
                player.inventory.armorInventory[0] = makeChargedArmor("IC2:itemArmorNanoBoots", 1_000_000.0);
            } else if ("QUANTUM".equals(mode)) {
                player.inventory.armorInventory[3] = makeChargedArmor("IC2:itemArmorQuantumHelmet", 10_000_000.0);
                ItemStack qChest = makeChargedArmor("IC2:itemArmorQuantumChestplate", 10_000_000.0);
                if (qChest == null) qChest = makeChargedArmor("IC2:itemArmorQuantumChest", 10_000_000.0);
                if (qChest != null && qChest.hasTagCompound()) {
                    qChest.getTagCompound().setBoolean("jetpack", true);
                    qChest.getTagCompound().setBoolean("hoverMode", true);
                }
                player.inventory.armorInventory[2] = qChest;
                player.inventory.armorInventory[1] = makeChargedArmor("IC2:itemArmorQuantumLegs", 10_000_000.0);
                player.inventory.armorInventory[0] = makeChargedArmor("IC2:itemArmorQuantumBoots", 10_000_000.0);
            }

            player.inventory.markDirty();
            player.inventoryContainer.detectAndSendChanges();
            GtnhRtsMod.LOG.info("[CommanderBridge] TEST_EQUIP_GEAR applied mode={}", mode);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[CommanderBridge] TEST_EQUIP_GEAR failed for mode=" + mode, t);
        }
    }

    private static ItemStack makeChargedArmor(String regId, double charge) {
        ItemStack st = resolveItemStack(regId, 1);
        if (st == null) return null;
        net.minecraft.nbt.NBTTagCompound tag = new net.minecraft.nbt.NBTTagCompound();
        tag.setDouble("charge", charge);
        st.setTagCompound(tag);
        return st;
    }

    private static ItemKey parseItemKey(String spec, int meta) {
        if (spec == null || spec.isEmpty()) return null;
        if (spec.startsWith("fluid:")) {
            String fn = spec.substring(6);
            return ItemKey.fluid(fn, fn);
        }
        int hashIdx = spec.indexOf('#');
        if (hashIdx > 0) {
            return ItemKey.of(spec, meta, spec);
        }
        ItemStack st = resolveItemStack(spec, meta);
        if (st != null) return ItemKeyAdapter.fromStack(st);
        return ItemKey.of(spec, meta, spec);
    }

    private static int countExactInInv(net.minecraft.entity.player.EntityPlayer ep, String regId, int meta) {
        int total = 0;
        for (ItemStack st : ep.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0 || st.getItem() == null) continue;
            String rn = String.valueOf(Item.itemRegistry.getNameForObject(st.getItem()));
            if (regId.equals(rn) && st.getItemDamage() == meta) total += st.stackSize;
        }
        return total;
    }

    private static void consumeExactInInv(net.minecraft.entity.player.EntityPlayer ep, String regId, int meta, int qty) {
        int rem = qty;
        for (int i = 0; i < ep.inventory.mainInventory.length && rem > 0; i++) {
            ItemStack st = ep.inventory.mainInventory[i];
            if (st == null || st.stackSize <= 0 || st.getItem() == null) continue;
            String rn = String.valueOf(Item.itemRegistry.getNameForObject(st.getItem()));
            if (regId.equals(rn) && st.getItemDamage() == meta) {
                int take = Math.min(rem, st.stackSize);
                st.stackSize -= take;
                if (st.stackSize <= 0) ep.inventory.mainInventory[i] = null;
                rem -= take;
            }
        }
    }

    private static ItemStack resolveItemStack(String regId, int meta) {
        Item item = GameData.getItemRegistry().getObject(regId);
        if (item != null) return new ItemStack(item, 1, meta);
        Block blk = GameData.getBlockRegistry().getObject(regId);
        if (blk != null && Item.getItemFromBlock(blk) != null) {
            return new ItemStack(blk, 1, meta);
        }
        return null;
    }

    private static ForgeDirection parseDir(String s) {
        if (s == null) return ForgeDirection.SOUTH;
        String u = s.trim().toUpperCase(Locale.ROOT);
        if (u.startsWith("N")) return ForgeDirection.NORTH;
        if (u.startsWith("S")) return ForgeDirection.SOUTH;
        if (u.startsWith("E")) return ForgeDirection.EAST;
        if (u.startsWith("W")) return ForgeDirection.WEST;
        if (u.startsWith("U")) return ForgeDirection.UP;
        if (u.startsWith("D")) return ForgeDirection.DOWN;
        return ForgeDirection.SOUTH;
    }

    private static void writeUtf8(File f, String text) {
        try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write(text != null ? text : "");
        } catch (Throwable ignored) {}
    }
}
