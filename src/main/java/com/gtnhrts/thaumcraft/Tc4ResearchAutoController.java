package com.gtnhrts.thaumcraft;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.TaskManager;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumChatFormatting;
import net.minecraftforge.client.event.GuiScreenEvent;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/**
 * Live Thaumcraft 4 Research Table Auto-Solver Controller (Item 11).
 *
 * <p>Injects a crisp {@code [自动解题]} button onto {@code GuiResearchTable} and also exposes
 * {@link #solveOpenResearchTable(Minecraft)} for RTS automation. Sends official TC4
 * {@code PacketAspectCombinationToServer} and {@code PacketAspectPlaceToServer} packets at a
 * safe 3-tick cadence so both Singleplayer and Multiplayer servers validate every move cleanly.</p>
 */
public final class Tc4ResearchAutoController {
    private static final Tc4ResearchAutoController INSTANCE = new Tc4ResearchAutoController();
    private static final int SOLVE_BUTTON_ID = 94741;

    private static final Object REFLECT_LOCK = new Object();
    private static volatile boolean reflectInit;
    private static volatile boolean tc4Available;
    private static Class<?> clsGuiResearchTable;
    private static Class<?> clsAspect;
    private static Class<?> clsScribeTools;
    private static Field fGuiNote;
    private static Field fGuiTile;
    private static Field fNoteHexes;
    private static Field fNoteHexEntries;
    private static Field fNoteComplete;
    private static Field fHexQ;
    private static Field fHexR;
    private static Field fEntryAspect;
    private static Field fEntryType;
    private static Field fAspectMap;
    private static Field fAspectListMap;
    private static Field fTableBonusAspects;
    private static Field fTcProxy;
    private static volatile Field fProxyPlayerKnowledge;
    private static volatile Method mGetAspectsDiscovered;
    private static Method mAspectGetTag;
    private static Method mAspectGetComponents;
    private static SimpleNetworkWrapper tcPacketHandler;
    private static Constructor<?> ctorPlacePkt;
    private static Constructor<?> ctorCombinePkt;

    private final Queue<Object> pendingPackets = new ArrayDeque<>();
    private int packetCooldownTicks;
    private String lastStatus = "";

    private Tc4ResearchAutoController() {}

    public static Tc4ResearchAutoController get() {
        return INSTANCE;
    }

    public boolean isBusy() {
        return !pendingPackets.isEmpty();
    }

    public String getLastStatus() {
        return lastStatus;
    }

    private static void initReflection() {
        if (reflectInit) return;
        synchronized (REFLECT_LOCK) {
            if (reflectInit) return;
            try {
                clsGuiResearchTable = Class.forName("thaumcraft.client.gui.GuiResearchTable");
                clsAspect = Class.forName("thaumcraft.api.aspects.Aspect");
                try {
                    clsScribeTools = Class.forName("thaumcraft.api.IScribeTools");
                } catch (Throwable ignored) {
                    clsScribeTools = null;
                }
                fGuiNote = clsGuiResearchTable.getDeclaredField("note");
                fGuiNote.setAccessible(true);
                fGuiTile = clsGuiResearchTable.getDeclaredField("tileEntity");
                fGuiTile.setAccessible(true);

                Class<?> clsNote = Class.forName("thaumcraft.common.lib.research.ResearchNoteData");
                fNoteHexes = clsNote.getField("hexes");
                fNoteHexEntries = clsNote.getField("hexEntries");
                fNoteComplete = clsNote.getField("complete");

                Class<?> clsHex = Class.forName("thaumcraft.common.lib.utils.HexUtils$Hex");
                fHexQ = clsHex.getField("q");
                fHexR = clsHex.getField("r");

                Class<?> clsHexEntry = Class.forName("thaumcraft.common.lib.research.ResearchManager$HexEntry");
                fEntryAspect = clsHexEntry.getField("aspect");
                fEntryType = clsHexEntry.getField("type");

                fAspectMap = clsAspect.getField("aspects");
                mAspectGetTag = clsAspect.getMethod("getTag");
                mAspectGetComponents = clsAspect.getMethod("getComponents");

                try {
                    Class<?> clsAspectList = Class.forName("thaumcraft.api.aspects.AspectList");
                    fAspectListMap = clsAspectList.getField("aspects");
                } catch (Throwable ignored) {}
                try {
                    Class<?> clsTable = Class.forName("thaumcraft.common.tiles.TileResearchTable");
                    fTableBonusAspects = clsTable.getField("bonusAspects");
                } catch (Throwable ignored) {}
                try {
                    Class<?> clsTc = Class.forName("thaumcraft.common.Thaumcraft");
                    fTcProxy = clsTc.getField("proxy");
                } catch (Throwable ignored) {}

                Class<?> clsPktHandler = Class.forName("thaumcraft.common.lib.network.PacketHandler");
                tcPacketHandler = (SimpleNetworkWrapper) clsPktHandler.getField("INSTANCE").get(null);

                Class<?> clsPlace = Class.forName("thaumcraft.common.lib.network.playerdata.PacketAspectPlaceToServer");
                ctorPlacePkt = clsPlace.getConstructor(EntityPlayer.class, byte.class, byte.class,
                        int.class, int.class, int.class, clsAspect);

                Class<?> clsCombine = Class.forName("thaumcraft.common.lib.network.playerdata.PacketAspectCombinationToServer");
                ctorCombinePkt = clsCombine.getConstructor(EntityPlayer.class, int.class, int.class, int.class,
                        clsAspect, clsAspect, boolean.class, boolean.class, boolean.class);
                tc4Available = true;
            } catch (Throwable ignored) {
                tc4Available = false;
            } finally {
                reflectInit = true;
            }
        }
    }

    public static boolean isAvailable() {
        initReflection();
        return tc4Available;
    }

    /** Builds the live Thaumcraft 4 + GTNH addon Aspect synthesis graph from {@code Aspect.aspects}. */
    @SuppressWarnings("unchecked")
    public static Tc4ResearchPuzzleSolver.AspectGraph buildLiveAspectGraph() {
        initReflection();
        Tc4ResearchPuzzleSolver.AspectGraph graph = new Tc4ResearchPuzzleSolver.AspectGraph();
        if (!tc4Available) return graph;
        try {
            Map<String, Object> allAspects = (Map<String, Object>) fAspectMap.get(null);
            for (Map.Entry<String, Object> e : allAspects.entrySet()) {
                Object asp = e.getValue();
                String tag = (String) mAspectGetTag.invoke(asp);
                Object[] comps = (Object[]) mAspectGetComponents.invoke(asp);
                if (comps != null && comps.length == 2 && comps[0] != null && comps[1] != null) {
                    graph.addAspect(tag, (String) mAspectGetTag.invoke(comps[0]), (String) mAspectGetTag.invoke(comps[1]));
                } else {
                    graph.addAspect(tag, null, null);
                }
            }
        } catch (Throwable ignored) {}
        return graph;
    }

    @SuppressWarnings("unchecked")
    @SubscribeEvent
    public void onGuiInitPost(GuiScreenEvent.InitGuiEvent.Post event) {
        initReflection();
        if (!tc4Available || event.gui == null || !clsGuiResearchTable.isInstance(event.gui)) return;
        int bx = Math.max(6, event.gui.width / 2 - 128);
        int by = Math.max(6, event.gui.height / 2 - 104);
        String btnText = isBusy()
                ? RtsI18n.zhEn("停止解题", "Stop Solve")
                : RtsI18n.zhEn("自动解题", "Auto Solve");
        event.buttonList.add(new GuiButton(SOLVE_BUTTON_ID, bx, by, 72, 18, btnText));
    }

    @SubscribeEvent
    public void onGuiButtonAction(GuiScreenEvent.ActionPerformedEvent.Pre event) {
        initReflection();
        if (!tc4Available || event.gui == null || !clsGuiResearchTable.isInstance(event.gui)) return;
        if (event.button != null && event.button.id == SOLVE_BUTTON_ID) {
            if (isBusy()) {
                pendingPackets.clear();
                lastStatus = RtsI18n.zhEn("已停止 TC4 自动解题", "Stopped TC4 auto-solving");
                event.button.displayString = RtsI18n.zhEn("自动解题", "Auto Solve");
                event.setCanceled(true);
                return;
            }
            if (solveOpenResearchTable(Minecraft.getMinecraft()) && isBusy()) {
                event.button.displayString = RtsI18n.zhEn("停止解题", "Stop Solve");
            }
            event.setCanceled(true);
        }
    }

    private static void syncSolveButtonLabel(GuiScreen screen, boolean busy) {
        if (screen == null) return;
        try {
            Field fBtnList = GuiScreen.class.getDeclaredField("buttonList");
            fBtnList.setAccessible(true);
            Object listObj = fBtnList.get(screen);
            if (listObj instanceof List) {
                for (Object o : (List<?>) listObj) {
                    if (o instanceof GuiButton && ((GuiButton) o).id == SOLVE_BUTTON_ID) {
                        ((GuiButton) o).displayString = busy
                                ? RtsI18n.zhEn("停止解题", "Stop Solve")
                                : RtsI18n.zhEn("自动解题", "Auto Solve");
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (pendingPackets.isEmpty()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.currentScreen == null
                || !clsGuiResearchTable.isInstance(mc.currentScreen)) {
            pendingPackets.clear();
            return;
        }
        if (packetCooldownTicks > 0) {
            packetCooldownTicks--;
            return;
        }
        Object pkt = pendingPackets.poll();
        if (pkt instanceof IMessage && tcPacketHandler != null) {
            tcPacketHandler.sendToServer((IMessage) pkt);
            packetCooldownTicks = 3;
            if (pendingPackets.isEmpty()) {
                syncSolveButtonLabel(mc.currentScreen, false);
                lastStatus = RtsI18n.zhEn("TC4 自动解题发包完成！", "TC4 auto-solving complete!");
                TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + lastStatus);
            }
        }
    }

    private static boolean hasUsableScribeTools(TileEntity tableTe) {
        if (!(tableTe instanceof IInventory)) return false;
        ItemStack scribe = ((IInventory) tableTe).getStackInSlot(0);
        if (scribe == null || scribe.getItem() == null || scribe.stackSize <= 0) return false;
        if (clsScribeTools != null && !clsScribeTools.isInstance(scribe.getItem())) return false;
        int maxDamage = scribe.getMaxDamage();
        return maxDamage <= 0 || scribe.getItemDamage() < maxDamage;
    }

    /** Solves the currently open Thaumcraft 4 Research Table note and queues official placement packets. */
    @SuppressWarnings("unchecked")
    public boolean solveOpenResearchTable(Minecraft mc) {
        initReflection();
        if (!tc4Available || mc == null || mc.thePlayer == null) return false;
        if (isBusy()) {
            lastStatus = RtsI18n.zhEn("TC4 自动解题正在发包执行中，请稍候...", "TC4 auto-solver is sending packets, please wait...");
            return false;
        }
        GuiScreen gui = mc.currentScreen;
        if (gui == null || !clsGuiResearchTable.isInstance(gui)) {
            lastStatus = RtsI18n.zhEn("请先打开神秘时代研究台界面", "Please open a Thaumcraft Research Table GUI first");
            return false;
        }
        try {
            Object note = fGuiNote.get(gui);
            TileEntity te = (TileEntity) fGuiTile.get(gui);
            if (note == null || te == null) {
                lastStatus = RtsI18n.zhEn("研究台中未放入研究笔记", "No Research Note placed in the Research Table");
                TaskManager.sendChat(EnumChatFormatting.YELLOW + "[GTNH-RTS] " + lastStatus);
                return false;
            }
            if (Boolean.TRUE.equals(fNoteComplete.get(note))) {
                lastStatus = RtsI18n.zhEn("当前研究笔记已完成！", "Current Research Note is already complete!");
                return true;
            }
            // Verify non-depleted IScribeTools in TileResearchTable slot 0 BEFORE consuming any aspects!
            if (!hasUsableScribeTools(te)) {
                lastStatus = RtsI18n.zhEn(
                        "研究台缺少笔墨或墨水已耗尽，请先补充笔墨后再解题",
                        "Missing or depleted Scribing Tools in Research Table — please refill ink first");
                TaskManager.sendChat(EnumChatFormatting.YELLOW + "[GTNH-RTS] " + lastStatus);
                return false;
            }

            Map<String, Object> allAspects = (Map<String, Object>) fAspectMap.get(null);
            Tc4ResearchPuzzleSolver.AspectGraph graph = buildLiveAspectGraph();

            Map<String, Object> hexes = (Map<String, Object>) fNoteHexes.get(note);
            Map<String, Object> entries = (Map<String, Object>) fNoteHexEntries.get(note);
            Map<Tc4ResearchPuzzleSolver.HexCoord, String> board = new LinkedHashMap<>();
            Set<Tc4ResearchPuzzleSolver.HexCoord> roots = new HashSet<>();

            for (Map.Entry<String, Object> he : hexes.entrySet()) {
                Object hexObj = he.getValue();
                int q = fHexQ.getInt(hexObj);
                int r = fHexR.getInt(hexObj);
                Tc4ResearchPuzzleSolver.HexCoord coord = new Tc4ResearchPuzzleSolver.HexCoord(q, r);
                Object entryObj = entries.get(he.getKey());
                String aspTag = null;
                if (entryObj != null) {
                    Object aspObj = fEntryAspect.get(entryObj);
                    int type = fEntryType.getInt(entryObj);
                    if (aspObj != null) {
                        aspTag = (String) mAspectGetTag.invoke(aspObj);
                        if (type == 1) roots.add(coord);
                    }
                }
                board.put(coord, aspTag);
            }

            Map<String, Integer> playerPool = readPlayerDiscoveredPool(mc.thePlayer);
            Map<String, Integer> bonusPool = readTableBonusPool(te);
            Map<String, Integer> combinedPool = Tc4ResearchPuzzleSolver.mergeAspectPools(playerPool, bonusPool);

            Tc4ResearchPuzzleSolver.SolveResult res = Tc4ResearchPuzzleSolver.solve(board, roots, graph, combinedPool);
            if (!res.solved) {
                lastStatus = RtsI18n.zhEn("TC4 自动解题失败: ", "TC4 auto-solve failed: ") + res.message;
                TaskManager.sendChat(EnumChatFormatting.RED + "[GTNH-RTS] " + lastStatus);
                return false;
            }

            List<Tc4ResearchPuzzleSolver.CombinePacketPlan> combinePlans =
                    Tc4ResearchPuzzleSolver.planCombinePacketFlags(res.combines, playerPool, bonusPool);

            pendingPackets.clear();
            for (Tc4ResearchPuzzleSolver.CombinePacketPlan cp : combinePlans) {
                Object a1 = allAspects.get(cp.step.aspect1);
                Object a2 = allAspects.get(cp.step.aspect2);
                if (a1 != null && a2 != null) {
                    pendingPackets.add(ctorCombinePkt.newInstance(
                            mc.thePlayer, te.xCoord, te.yCoord, te.zCoord,
                            a1, a2, cp.bonusAspect1, cp.bonusAspect2, true));
                }
            }
            for (Tc4ResearchPuzzleSolver.PlaceStep ps : res.placements) {
                Object asp = allAspects.get(ps.aspectTag);
                if (asp != null) {
                    pendingPackets.add(ctorPlacePkt.newInstance(
                            mc.thePlayer, (byte) ps.coord.q, (byte) ps.coord.r,
                            te.xCoord, te.yCoord, te.zCoord, asp));
                }
            }
            packetCooldownTicks = 0;
            syncSolveButtonLabel(gui, !pendingPackets.isEmpty());
            lastStatus = RtsI18n.zhEn(
                    "TC4 自动解题开始：合成 " + res.combines.size() + " 次，放置 " + res.placements.size() + " 格",
                    "TC4 auto-solve started: " + res.combines.size() + " combine(s), " + res.placements.size() + " placement(s)");
            TaskManager.sendChat(EnumChatFormatting.AQUA + "[GTNH-RTS] " + lastStatus);
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[TC4Solver] Error solving open research table", t);
            lastStatus = RtsI18n.zhEn("TC4 解题异常: ", "TC4 solver error: ") + t.getMessage();
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Integer> readPlayerDiscoveredPool(EntityPlayer player) {
        Map<String, Integer> pool = new HashMap<>();
        if (player == null || fTcProxy == null) return pool;
        try {
            Object proxy = fTcProxy.get(null);
            if (proxy == null) return pool;
            Field pkField = fProxyPlayerKnowledge;
            if (pkField == null) {
                pkField = proxy.getClass().getField("playerKnowledge");
                fProxyPlayerKnowledge = pkField;
            }
            Object pk = pkField.get(proxy);
            if (pk == null) return pool;
            Method discMethod = mGetAspectsDiscovered;
            if (discMethod == null) {
                discMethod = pk.getClass().getMethod("getAspectsDiscovered", String.class);
                mGetAspectsDiscovered = discMethod;
            }
            Object aspectList = discMethod.invoke(pk, player.getCommandSenderName());
            extractAspectListInto(aspectList, pool);
        } catch (Throwable ignored) {}
        return pool;
    }

    private static Map<String, Integer> readTableBonusPool(TileEntity tableTe) {
        Map<String, Integer> pool = new HashMap<>();
        if (tableTe == null) return pool;
        try {
            Field bonusField = fTableBonusAspects != null ? fTableBonusAspects : tableTe.getClass().getField("bonusAspects");
            if (fTableBonusAspects == null) fTableBonusAspects = bonusField;
            Object bonusList = bonusField.get(tableTe);
            extractAspectListInto(bonusList, pool);
        } catch (Throwable ignored) {}
        return pool;
    }

    @SuppressWarnings("unchecked")
    private static void extractAspectListInto(Object aspectList, Map<String, Integer> target) throws Exception {
        if (aspectList == null) return;
        Field listField = fAspectListMap != null ? fAspectListMap : aspectList.getClass().getField("aspects");
        if (fAspectListMap == null) fAspectListMap = listField;
        Map<Object, Integer> map = (Map<Object, Integer>) listField.get(aspectList);
        if (map == null) return;
        for (Map.Entry<Object, Integer> e : map.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                String tag = (String) mAspectGetTag.invoke(e.getKey());
                target.merge(tag, e.getValue(), Integer::sum);
            }
        }
    }
}
