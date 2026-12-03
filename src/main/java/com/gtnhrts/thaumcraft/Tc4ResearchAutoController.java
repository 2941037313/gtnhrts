package com.gtnhrts.thaumcraft;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.execution.TaskManager;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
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

    private static boolean reflectInit;
    private static boolean tc4Available;
    private static Class<?> clsGuiResearchTable;
    private static Class<?> clsAspect;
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
        reflectInit = true;
        try {
            clsGuiResearchTable = Class.forName("thaumcraft.client.gui.GuiResearchTable");
            clsAspect = Class.forName("thaumcraft.api.aspects.Aspect");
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
        event.buttonList.add(new GuiButton(SOLVE_BUTTON_ID, bx, by, 72, 18, "自动解题"));
    }

    @SubscribeEvent
    public void onGuiButtonAction(GuiScreenEvent.ActionPerformedEvent.Pre event) {
        initReflection();
        if (!tc4Available || event.gui == null || !clsGuiResearchTable.isInstance(event.gui)) return;
        if (event.button != null && event.button.id == SOLVE_BUTTON_ID) {
            solveOpenResearchTable(Minecraft.getMinecraft());
            event.setCanceled(true);
        }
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
                lastStatus = "TC4 自动解题发包完成！";
                TaskManager.sendChat(EnumChatFormatting.GREEN + "[GTNH-RTS] " + lastStatus);
            }
        }
    }

    /** Solves the currently open Thaumcraft 4 Research Table note and queues official placement packets. */
    @SuppressWarnings("unchecked")
    public boolean solveOpenResearchTable(Minecraft mc) {
        initReflection();
        if (!tc4Available || mc == null || mc.thePlayer == null) return false;
        GuiScreen gui = mc.currentScreen;
        if (gui == null || !clsGuiResearchTable.isInstance(gui)) {
            lastStatus = "请先打开神秘时代研究台界面";
            return false;
        }
        try {
            Object note = fGuiNote.get(gui);
            TileEntity te = (TileEntity) fGuiTile.get(gui);
            if (note == null || te == null) {
                lastStatus = "研究台中未放入研究笔记";
                TaskManager.sendChat(EnumChatFormatting.YELLOW + "[GTNH-RTS] " + lastStatus);
                return false;
            }
            if (Boolean.TRUE.equals(fNoteComplete.get(note))) {
                lastStatus = "当前研究笔记已完成！";
                return true;
            }

            Map<String, Object> allAspects = (Map<String, Object>) fAspectMap.get(null);
            Tc4ResearchPuzzleSolver.AspectGraph graph = new Tc4ResearchPuzzleSolver.AspectGraph();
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

            Map<String, Integer> pool = readPlayerAspectPool(mc.thePlayer, te);
            Tc4ResearchPuzzleSolver.SolveResult res = Tc4ResearchPuzzleSolver.solve(board, roots, graph, pool);
            if (!res.solved) {
                lastStatus = "TC4 自动解题失败: " + res.message;
                TaskManager.sendChat(EnumChatFormatting.RED + "[GTNH-RTS] " + lastStatus);
                return false;
            }

            pendingPackets.clear();
            for (Tc4ResearchPuzzleSolver.CombineStep cs : res.combines) {
                Object a1 = allAspects.get(cs.aspect1);
                Object a2 = allAspects.get(cs.aspect2);
                if (a1 != null && a2 != null) {
                    pendingPackets.add(ctorCombinePkt.newInstance(
                            mc.thePlayer, te.xCoord, te.yCoord, te.zCoord, a1, a2, false, false, true));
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
            lastStatus = "TC4 自动解题开始：合成 " + res.combines.size() + " 次，放置 " + res.placements.size() + " 格";
            TaskManager.sendChat(EnumChatFormatting.AQUA + "[GTNH-RTS] " + lastStatus);
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[TC4Solver] Error solving open research table", t);
            lastStatus = "TC4 解题异常: " + t.getMessage();
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Integer> readPlayerAspectPool(EntityPlayer player, TileEntity tableTe) {
        Map<String, Integer> pool = new HashMap<>();
        try {
            Class<?> tcCls = Class.forName("thaumcraft.common.Thaumcraft");
            Object proxy = tcCls.getField("proxy").get(null);
            Object pk = proxy.getClass().getField("playerKnowledge").get(proxy);
            Object aspectList = pk.getClass().getMethod("getAspectsDiscovered", String.class)
                    .invoke(pk, player.getCommandSenderName());
            if (aspectList != null) {
                Map<Object, Integer> map = (Map<Object, Integer>) aspectList.getClass().getField("aspects").get(aspectList);
                for (Map.Entry<Object, Integer> e : map.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                        String tag = (String) mAspectGetTag.invoke(e.getKey());
                        pool.merge(tag, e.getValue(), Integer::sum);
                    }
                }
            }
            // Add table bonus aspects stored in TileResearchTable.bonusAspects
            Field fBonus = tableTe.getClass().getField("bonusAspects");
            Object bonusList = fBonus.get(tableTe);
            if (bonusList != null) {
                Map<Object, Integer> bmap = (Map<Object, Integer>) bonusList.getClass().getField("aspects").get(bonusList);
                for (Map.Entry<Object, Integer> e : bmap.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                        String tag = (String) mAspectGetTag.invoke(e.getKey());
                        pool.merge(tag, e.getValue(), Integer::sum);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return pool;
    }
}
