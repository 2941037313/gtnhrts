package com.gtnhrts.execution;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.inventory.Container;
import net.minecraft.network.play.client.C0DPacketCloseWindow;
import net.minecraftforge.client.event.GuiOpenEvent;

/**
 * Pure-client silent/headless container coordinator for RTS screens ({@link BuilderScreen} and
 * {@link LiquidCommanderScreen}).
 *
 * <p>When the user is inside an RTS dummy-container screen ({@link BuilderScreen} or {@link LiquidCommanderScreen})
 * and automated crafting / projection / CropsNH / storage transfer is running
 * ({@link TaskManager#isAutoControlActive()}), server-initiated {@link GuiContainer} popups
 * (vanilla Chests, Furnaces, Workbenches, Iron Chests, AE2 Terminals / Wireless Terminals, Tinkers' stations,
 * GT5u MUI1/MUI2 machines, Multiblock hatches) are intercepted in {@link GuiOpenEvent}:
 * <ul>
 *   <li>Their {@link Container} is attached silently to {@code mc.thePlayer.openContainer} so the server's
 *       {@code windowId}, {@code S30PacketWindowItems}, {@code S2FPacketSetSlot}, and MUI sync packets
 *       flow identically;</li>
 *   <li>{@link GuiOpenEvent} is canceled so the active RTS screen remains uninterrupted on screen
 *       with ZERO popup flicker;</li>
 *   <li>Closing the container sends a standard {@link C0DPacketCloseWindow} and restores
 *       the RTS screen's dummy container without calling {@code displayGuiScreen(null)};</li>
 *   <li>If automation is canceled/stopped while a server open-container packet (e.g. AE2 Wireless Terminal)
 *       is still in flight, the belated popup is suppressed and its server window is cleanly closed on the next tick.</li>
 * </ul>
 */
public final class HeadlessContainerHelper {
    private static final HeadlessContainerHelper INSTANCE = new HeadlessContainerHelper();
    private static final long AUTO_OPEN_CORRELATION_MS = 2500L;

    /** Pure headless-testable policy for late automated container open suppression after stop/cancel. */
    public static final class LatePopupPolicy {
        private LatePopupPolicy() {}

        public static boolean shouldArmSuppression(long lastAutoOpenRequestMs, long nowMs) {
            return lastAutoOpenRequestMs > 0L
                    && nowMs >= lastAutoOpenRequestMs
                    && (nowMs - lastAutoOpenRequestMs) <= AUTO_OPEN_CORRELATION_MS;
        }

        public static boolean isSuppressionActive(long suppressUntilMs, long nowMs) {
            return suppressUntilMs > 0L && nowMs <= suppressUntilMs;
        }
    }

    /** Currently active hidden GuiContainer while operating headlessly inside an RTS screen (if any). */
    private static GuiContainer activeHeadlessGui;
    /** Belated server Container suppressed after automation stopped; closed once FML stamps its windowId. */
    private static Container pendingDeferredCloseContainer;
    private static int pendingDeferredCloseTicks;
    private static long lastAutoOpenRequestMs;
    private static long suppressLateAutoContainerUntilMs;
    private static boolean bogoChecked;
    private static java.lang.reflect.Field bogoCanTakeField;

    private HeadlessContainerHelper() {}

    public static boolean hasActiveHeadlessContainer() {
        return activeHeadlessGui != null || pendingDeferredCloseContainer != null;
    }

    /** Records that an automated action just sent a container-open packet (e.g. AE2 Wireless Terminal use or block right-click). */
    public static void markAutoContainerOpenRequested() {
        lastAutoOpenRequestMs = System.currentTimeMillis();
    }

    /**
     * Arms a short suppression window when an automated action is canceled/stopped shortly after sending a
     * container-open packet, so an in-flight server GUI packet (e.g. AE2 Wireless Terminal) cannot pop up and
     * get stuck open after the task has already become idle. Never arms for manual player interactions.
     */
    public static void suppressLateAutoContainerOpens(long windowMs) {
        long now = System.currentTimeMillis();
        if (LatePopupPolicy.shouldArmSuppression(lastAutoOpenRequestMs, now)) {
            long targetUntil = now + Math.max(200L, Math.min(windowMs, 4000L));
            if (targetUntil > suppressLateAutoContainerUntilMs) {
                suppressLateAutoContainerUntilMs = targetUntil;
            }
        }
    }

    /**
     * Called each client tick to send {@link C0DPacketCloseWindow} for any belated automated server container
     * suppressed in {@link #onGuiOpen(GuiOpenEvent)} once FML/NetHandlerPlayClient has stamped its {@code windowId}.
     */
    public static void tickDeferredCleanup(Minecraft mc) {
        if (pendingDeferredCloseContainer == null) return;
        if (mc == null || mc.thePlayer == null) {
            pendingDeferredCloseContainer = null;
            pendingDeferredCloseTicks = 0;
            activeHeadlessGui = null;
            return;
        }
        Container pending = pendingDeferredCloseContainer;
        boolean stamped = pending.windowId != 0;
        if (!stamped && --pendingDeferredCloseTicks > 0) {
            return;
        }
        pendingDeferredCloseContainer = null;
        pendingDeferredCloseTicks = 0;
        if (stamped) {
            try {
                if (mc.thePlayer.sendQueue != null) {
                    mc.thePlayer.sendQueue.addToSendQueue(new C0DPacketCloseWindow(pending.windowId));
                }
            } catch (Throwable ignored) {}
        }
        try {
            if (activeHeadlessGui != null) {
                activeHeadlessGui.onGuiClosed();
            }
        } catch (Throwable ignored) {}
        activeHeadlessGui = null;
        try {
            pending.onContainerClosed(mc.thePlayer);
        } catch (Throwable ignored) {}
        try {
            mc.thePlayer.inventory.setItemStack(null);
        } catch (Throwable ignored) {}
        if (mc.thePlayer.openContainer == pending) {
            restoreNonServerContainer(mc);
        }
    }

    private static void restoreNonServerContainer(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return;
        if (isInRtsScreen(mc) && mc.currentScreen instanceof GuiContainer) {
            Container rtsDummy = ((GuiContainer) mc.currentScreen).inventorySlots;
            mc.thePlayer.openContainer = rtsDummy != null ? rtsDummy : mc.thePlayer.inventoryContainer;
        } else {
            mc.thePlayer.openContainer = mc.thePlayer.inventoryContainer;
        }
    }

    /**
     * Temporarily sets BogoSorter's {@code ShortcutHandler.SetCanTakeStack} flag (pure client-side).
     * BogoSorter initializes {@code SetCanTakeStack = false} at boot and only flips it to {@code true}
     * on human mouse clicks inside a GuiContainer; without toggling it during programmatic player-inventory
     * {@code windowClick} calls, BogoSorter's {@code SlotMixin} blocks client-side {@code slotClick} while
     * still sending {@code C0EPacketClickWindow} to the server, causing severe client/server cursor desync!
     */
    public static Boolean setBogoCanTakeStack(boolean value) {
        if (!bogoChecked) {
            bogoChecked = true;
            try {
                bogoCanTakeField = Class.forName("com.cleanroommc.bogosorter.ShortcutHandler")
                        .getField("SetCanTakeStack");
            } catch (Throwable ignored) {
                bogoCanTakeField = null;
            }
        }
        if (bogoCanTakeField == null) return null;
        try {
            boolean prev = bogoCanTakeField.getBoolean(null);
            if (prev != value) bogoCanTakeField.setBoolean(null, value);
            return prev;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static HeadlessContainerHelper get() {
        return INSTANCE;
    }

    /** Returns the currently active hidden GuiContainer while operating headlessly inside BuilderScreen, or null. */
    public static GuiContainer getActiveHeadlessGui() {
        return activeHeadlessGui;
    }

    /** True when the player is currently viewing an RTS dummy-container screen (BuilderScreen or LiquidCommanderScreen). */
    public static boolean isInRtsScreen(Minecraft mc) {
        return mc != null && (mc.currentScreen instanceof BuilderScreen
                || mc.currentScreen instanceof LiquidCommanderScreen);
    }

    /**
     * True when the player is viewing ANY user-interactive screen (RTS screens, NEI/Inventory,
     * BetterQuesting/quest screens, mod GUIs) that should NOT be forcibly closed or overwritten
     * when RTS automation opens/closes a server container in the background (Bug #1).
     */
    public static boolean isHeadlessHostScreen(Minecraft mc) {
        if (mc == null || mc.currentScreen == null) return false;
        if (isInRtsScreen(mc)) return true;
        return com.gtnhrts.client.AutoInputGuard.isUserInteractiveGui(mc, mc.currentScreen);
    }

    /**
     * True ONLY when a genuine server-backed container (Chest, Machine, Workbench, Hatch, etc.)
     * is currently open — strictly excludes both {@code inventoryContainer} and {@link BuilderScreen}'s
     * local dummy container ({@code windowId == 0}).
     */
    public static boolean isServerContainerOpen(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return false;
        Container open = mc.thePlayer.openContainer;
        return open != null
                && open != mc.thePlayer.inventoryContainer
                && open.windowId != 0;
    }

    /**
     * Returns the currently open server container if one is open, or {@code null} otherwise.
     */
    public static Container getOpenServerContainer(Minecraft mc) {
        return isServerContainerOpen(mc) ? mc.thePlayer.openContainer : null;
    }

    /**
     * Resolves the real {@code ContainerPlayer.inventorySlots} slotNumber for a given
     * {@code player.inventory.mainInventory[mainInvIdx]} index (0..35).
     * Never assumes {@code slotNumber == mainInvIdx}, because GTNH mods (Baubles, Backhand,
     * Traveller's Gear, Galacticraft, etc.) can insert extra slots into {@code ContainerPlayer}.
     */
    public static int findPlayerInventoryContainerSlot(Minecraft mc, int mainInvIdx) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventoryContainer == null) return -1;
        Container c = mc.thePlayer.inventoryContainer;
        for (Object obj : c.inventorySlots) {
            if (!(obj instanceof net.minecraft.inventory.Slot)) continue;
            net.minecraft.inventory.Slot s = (net.minecraft.inventory.Slot) obj;
            if (s.inventory == mc.thePlayer.inventory && s.getSlotIndex() == mainInvIdx) {
                return s.slotNumber;
            }
        }
        return mainInvIdx;
    }

    /**
     * Pure-Java headless-testable hotbar swap target and post-swap verification policy.
     * Checks {@code chosenHotbar} first and requires full NBT tag equality so filled Universal Fluid Cells
     * or charged electric tools are never confused with empty cells or uncharged tools in hotbar slot 0.
     */
    public static final class HotbarSwapPolicy {
        private HotbarSwapPolicy() {}

        public static int chooseTargetHotbarSlot(int preferredHotbarSlot, boolean[] hotbarOccupied) {
            int clamped = Math.max(0, Math.min(8, preferredHotbarSlot));
            if (hotbarOccupied == null || hotbarOccupied.length < 9) return clamped;
            if (!hotbarOccupied[clamped]) {
                return clamped;
            }
            for (int i = 8; i >= 0; i--) {
                if (!hotbarOccupied[i]) {
                    return i;
                }
            }
            return clamped;
        }

        public static int resolveLandedHotbarSlot(int chosenHotbar, boolean[] exactStackAndTagMatches) {
            int clamped = Math.max(0, Math.min(8, chosenHotbar));
            if (exactStackAndTagMatches == null || exactStackAndTagMatches.length < 9) {
                return clamped;
            }
            if (exactStackAndTagMatches[clamped]) {
                return clamped;
            }
            for (int i = 0; i < 9; i++) {
                if (exactStackAndTagMatches[i]) {
                    return i;
                }
            }
            return clamped;
        }
    }

    /**
     * Legitimately swaps {@code mainInventory[mainInvIdx]} into {@code hotbarSlot} (0..8) using
     * the exact {@code ContainerPlayer} slotNumber, with optional mode-0 pickup/place fallback.
     */
    public static boolean swapMainInventoryToHotbar(Minecraft mc, int mainInvIdx, int hotbarSlot) {
        return swapMainInventoryToHotbar(mc, mainInvIdx, hotbarSlot, false);
    }

    public static boolean swapMainInventoryToHotbar(Minecraft mc, int mainInvIdx, int hotbarSlot, boolean usePickupFallback) {
        if (mc == null || mc.thePlayer == null || mc.playerController == null) return false;
        if (mainInvIdx < 0 || mainInvIdx >= 36 || hotbarSlot < 0 || hotbarSlot >= 9) return false;
        closeServerContainerSafely(mc);

        // Safety: if a previous interrupted click ever left an item on the player cursor, park it in an
        // empty inventory slot (1 packet) before performing any swap on the next tick.
        if (mc.thePlayer.inventory.getItemStack() != null) {
            for (int i = 0; i < 36; i++) {
                if (mc.thePlayer.inventory.mainInventory[i] == null) {
                    int emptySlot = findPlayerInventoryContainerSlot(mc, i);
                    if (emptySlot >= 0) {
                        playerInventoryWindowClick(mc, emptySlot, 0, 0);
                        return false;
                    }
                }
            }
        }

        int srcSlot = findPlayerInventoryContainerSlot(mc, mainInvIdx);
        if (srcSlot < 0) return false;

        boolean[] occupied = new boolean[9];
        for (int i = 0; i < 9; i++) {
            occupied[i] = mc.thePlayer.inventory.mainInventory[i] != null;
        }
        int chosenHotbar = HotbarSwapPolicy.chooseTargetHotbarSlot(hotbarSlot, occupied);

        net.minecraft.item.ItemStack rawExpected = mc.thePlayer.inventory.mainInventory[mainInvIdx];
        net.minecraft.item.ItemStack expected = rawExpected != null ? rawExpected.copy() : null;
        // ALWAYS send EXACTLY ONE atomic MODE_HOTBAR_SWAP (mode=2) packet per tick!
        // Vanilla Container.slotClick(mode=2) atomically moves/swaps srcSlot <-> hotbar[chosenHotbar]
        // whether hotbar[chosenHotbar] is empty OR occupied, with ZERO cursor involvement and ZERO
        // risk of multi-packet same-tick server rejection leaving stacks trapped on the server cursor!
        playerInventoryWindowClick(mc, srcSlot, chosenHotbar, 2);

        // Select whichever hotbar slot now holds the exact item + NBT tags (checking chosenHotbar first!)
        int landedHotbar = chosenHotbar;
        if (expected != null) {
            boolean[] exactMatches = new boolean[9];
            for (int i = 0; i < 9; i++) {
                net.minecraft.item.ItemStack hs = mc.thePlayer.inventory.mainInventory[i];
                exactMatches[i] = hs != null
                        && hs.getItem() == expected.getItem()
                        && hs.getItemDamage() == expected.getItemDamage()
                        && net.minecraft.item.ItemStack.areItemStackTagsEqual(hs, expected);
            }
            landedHotbar = HotbarSwapPolicy.resolveLandedHotbarSlot(chosenHotbar, exactMatches);
        }
        mc.thePlayer.inventory.currentItem = landedHotbar;
        mc.playerController.updateController();
        return true;
    }

    /**
     * Safely executes a player-inventory {@code windowClick(0, ...)} (e.g. hotbar swap or 2x2 craft)
     * even while {@link BuilderScreen} is open (whose dummy container has {@code windowId == 0} and 0 slots),
     * while temporarily enabling BogoSorter's {@code SetCanTakeStack} guard on the client thread.
     */
    public static void playerInventoryWindowClick(Minecraft mc, int slotId, int mouseButton, int mode) {
        if (mc == null || mc.thePlayer == null || mc.playerController == null) return;
        Container prev = mc.thePlayer.openContainer;
        boolean swapped = (prev != mc.thePlayer.inventoryContainer && (prev == null || prev.windowId == 0));
        Boolean prevBogo = setBogoCanTakeStack(true);
        if (swapped) {
            mc.thePlayer.openContainer = mc.thePlayer.inventoryContainer;
        }
        try {
            mc.playerController.windowClick(mc.thePlayer.inventoryContainer.windowId, slotId, mouseButton, mode, mc.thePlayer);
        } finally {
            if (swapped) {
                mc.thePlayer.openContainer = prev;
            }
            if (prevBogo != null && !prevBogo) {
                setBogoCanTakeStack(false);
            }
        }
    }

    /**
     * Safely closes ONLY a server-backed container (never closes {@link BuilderScreen}!).
     * When inside {@link BuilderScreen}, sends {@link C0DPacketCloseWindow}, cleans up the hidden
     * container/MUI state, and restores {@link BuilderScreen}'s dummy container silently.
     */
    public static void closeServerContainerSafely(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) {
            activeHeadlessGui = null;
            pendingDeferredCloseContainer = null;
            pendingDeferredCloseTicks = 0;
            return;
        }
        tickDeferredCleanup(mc);
        Container open = mc.thePlayer.openContainer;
        boolean hasServerWindow = open != null
                && open != mc.thePlayer.inventoryContainer
                && open.windowId != 0;

        if (!hasServerWindow) {
            // Never close BuilderScreen / LiquidCommanderScreen or inventoryContainer!
            // If an automated AE2 Wireless Terminal / CraftAmount GUI is somehow still visible without windowId, close it.
            if (!isInRtsScreen(mc) && mc.currentScreen != null
                    && (mc.currentScreen.getClass().getName().contains("appeng.client.gui.implementations.GuiME")
                    || mc.currentScreen.getClass().getName().contains("wirelesscraftingterminal.client.gui.GuiWireless")
                    || com.gtnhrts.compat.UnifiedStorageBridge.isAe2CraftAmountScreen(mc.currentScreen))) {
                mc.thePlayer.closeScreen();
            }
            activeHeadlessGui = null;
            return;
        }

        if (isHeadlessHostScreen(mc)) {
            int wid = open.windowId;
            try {
                if (mc.thePlayer.sendQueue != null) {
                    mc.thePlayer.sendQueue.addToSendQueue(new C0DPacketCloseWindow(wid));
                }
            } catch (Throwable ignored) {}
            try {
                if (activeHeadlessGui != null) {
                    activeHeadlessGui.onGuiClosed();
                }
            } catch (Throwable ignored) {}
            activeHeadlessGui = null;
            try {
                open.onContainerClosed(mc.thePlayer);
            } catch (Throwable ignored) {}
            try {
                mc.thePlayer.inventory.setItemStack(null);
            } catch (Throwable ignored) {}
            // Restore the host screen's local container (or inventoryContainer) so NEI/Quest/Mod/RTS GUI stays intact
            Container hostContainer = (mc.currentScreen instanceof GuiContainer)
                    ? ((GuiContainer) mc.currentScreen).inventorySlots
                    : mc.thePlayer.inventoryContainer;
            mc.thePlayer.openContainer = hostContainer != null ? hostContainer : mc.thePlayer.inventoryContainer;
            return;
        }

        activeHeadlessGui = null;
        mc.thePlayer.closeScreen();
    }

    /**
     * Called when {@link BuilderScreen} itself is closed by the user (e.g. pressing Esc) so any
     * headless server container opened during RTS automation is cleanly closed on the server.
     */
    public static void onBuilderScreenClosed(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) {
            activeHeadlessGui = null;
            pendingDeferredCloseContainer = null;
            pendingDeferredCloseTicks = 0;
            return;
        }
        tickDeferredCleanup(mc);
        Container open = mc.thePlayer.openContainer;
        if (open != null && open != mc.thePlayer.inventoryContainer && open.windowId != 0) {
            try {
                if (mc.thePlayer.sendQueue != null) {
                    mc.thePlayer.sendQueue.addToSendQueue(new C0DPacketCloseWindow(open.windowId));
                }
            } catch (Throwable ignored) {}
            try {
                if (activeHeadlessGui != null) {
                    activeHeadlessGui.onGuiClosed();
                }
            } catch (Throwable ignored) {}
            try {
                open.onContainerClosed(mc.thePlayer);
            } catch (Throwable ignored) {}
            mc.thePlayer.openContainer = mc.thePlayer.inventoryContainer;
        }
        activeHeadlessGui = null;
        pendingDeferredCloseContainer = null;
        pendingDeferredCloseTicks = 0;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onGuiOpen(GuiOpenEvent event) {
        if (event == null) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return;

        // If the user is leaving a headless-host screen while a hidden server container is attached,
        // cleanly close the hidden server container when returning to world / switching non-container screens.
        if (isHeadlessHostScreen(mc) && activeHeadlessGui != null && event.gui != mc.currentScreen
                && (event.gui == null
                || !(event.gui instanceof GuiContainer)
                || event.gui instanceof BuilderScreen
                || event.gui instanceof LiquidCommanderScreen)) {
            onBuilderScreenClosed(mc);
            return;
        }

        if (event.gui == null) return;
        if (!(event.gui instanceof GuiContainer)) return;
        if (event.gui instanceof BuilderScreen
                || event.gui instanceof LiquidCommanderScreen
                || event.gui instanceof net.minecraft.client.gui.inventory.GuiInventory
                || event.gui instanceof net.minecraft.client.gui.inventory.GuiContainerCreative) return;

        GuiContainer incoming = (GuiContainer) event.gui;
        Container container = incoming.inventorySlots;
        if (container == null || container == mc.thePlayer.inventoryContainer) return;

        boolean autoActive = TaskManager.get().isAutoControlActive();
        if (!autoActive) {
            // Suppress belated server GUI popups (e.g. AE2 Wireless Terminal) whose request packet was still
            // in flight when automation stopped/canceled, and close the server window on the next client tick.
            if (LatePopupPolicy.isSuppressionActive(suppressLateAutoContainerUntilMs, System.currentTimeMillis())) {
                if (activeHeadlessGui != null && activeHeadlessGui != incoming) {
                    try {
                        activeHeadlessGui.onGuiClosed();
                    } catch (Throwable ignored) {}
                }
                mc.thePlayer.openContainer = container;
                activeHeadlessGui = incoming;
                pendingDeferredCloseContainer = container;
                pendingDeferredCloseTicks = 20;
                event.setCanceled(true);
                GtnhRtsMod.LOG.info("[HeadlessContainer] Suppressed late automated GUI {} after task stop",
                        incoming.getClass().getSimpleName());
            }
            return;
        }

        if (!isHeadlessHostScreen(mc)) return;

        // Close any previous hidden GUI cleanly before binding the new container
        if (activeHeadlessGui != null && activeHeadlessGui != incoming) {
            try {
                activeHeadlessGui.onGuiClosed();
            } catch (Throwable ignored) {}
        }
        pendingDeferredCloseContainer = null;
        pendingDeferredCloseTicks = 0;

        // Attach the real server-synced Container to player.openContainer WITHOUT leaving the RTS screen!
        // Note: NetHandlerPlayClient / FMLNetworkHandler / MUI2 stamp container.windowId immediately
        // after displayGuiScreen returns (or before it in MUI2), so windowClick works identically.
        mc.thePlayer.openContainer = container;
        activeHeadlessGui = incoming;

        // Always populate mc/width/height on silently-bound GuiContainers so NEI DefaultOverlayHandler
        // (e.g. GuiCrafting / CraftingStationGui) never hits NullPointerException on gui.mc!
        String clsName = incoming.getClass().getName();
        try {
            incoming.mc = mc;
            if (mc.currentScreen != null) {
                incoming.width = Math.max(320, mc.currentScreen.width);
                incoming.height = Math.max(240, mc.currentScreen.height);
            } else {
                incoming.width = Math.max(320, incoming.width);
                incoming.height = Math.max(240, incoming.height);
            }
        } catch (Throwable ignored) {}
        if (clsName.contains("modularui.common.internal.wrapper.ModularGui")) {
            try {
                incoming.initGui();
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[HeadlessContainer] MUI1 headless initGui warning: {}", t.toString());
            }
        } else if (clsName.startsWith("binnie.core.craftgui.")) {
            try {
                // Binnie Core GuiCraftGUI (e.g. Compartment / 组合箱) registers all 200-400 tabbed CustomSlots
                // on the server via MessageCraftGUI(SLOT_REG) inside Window.initGui() -> WindowCompartment.initialiseClient()!
                incoming.setWorldAndResolution(mc, incoming.width, incoming.height);
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[HeadlessContainer] Binnie CraftGUI headless initGui warning: {}", t.toString());
            }
        }

        event.setCanceled(true);
        GtnhRtsMod.LOG.debug("[HeadlessContainer] Silently bound {} (container={}) while staying in {}",
                incoming.getClass().getSimpleName(), container.getClass().getSimpleName(),
                mc.currentScreen.getClass().getSimpleName());
    }

    /**
     * Pure headless-testable policy detecting containers (such as Binnie Core {@code ContainerCraftGUI})
     * that register their storage slots asynchronously via client-to-server GUI handshake after {@code S2DPacketOpenWindow}.
     */
    public static final class AsyncSlotSyncPolicy {
        public static final int MAX_BINNIE_SLOT_REG_WAIT_TICKS = 20;

        private AsyncSlotSyncPolicy() {}

        public static boolean shouldWaitForDynamicSlotRegistration(String containerClassName,
                                                                   int currentSlotCount,
                                                                   int waitedTicks) {
            if (containerClassName != null && containerClassName.startsWith("binnie.core.craftgui.")) {
                return currentSlotCount <= 36 && waitedTicks < MAX_BINNIE_SLOT_REG_WAIT_TICKS;
            }
            return false;
        }
    }

    public static boolean isAsyncSlotSyncPending(Container open, int waitedTicks) {
        if (open == null || open.inventorySlots == null) return false;
        return AsyncSlotSyncPolicy.shouldWaitForDynamicSlotRegistration(
                open.getClass().getName(), open.inventorySlots.size(), waitedTicks);
    }
}
