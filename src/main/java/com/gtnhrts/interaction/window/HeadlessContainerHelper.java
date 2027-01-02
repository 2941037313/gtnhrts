package com.gtnhrts.interaction.window;


import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.interaction.InteractionHost;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.world.BlockPos3;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.inventory.Container;
import net.minecraft.network.play.client.C08PacketPlayerBlockPlacement;
import net.minecraft.network.play.client.C0DPacketCloseWindow;
import net.minecraftforge.client.event.GuiOpenEvent;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * 面向 RTS 界面（{@link BuilderScreen} 与 {@link LiquidCommanderScreen}）的纯客户端静默/无头容器协调器。
 *
 * <p>当玩家处于 RTS 虚拟容器界面（{@link BuilderScreen} 或 {@link LiquidCommanderScreen}），
 * 且自动合成 / 投影建造 / CropsNH / 仓储搬运正在运行（{@link InteractionHost#isAutoControlActive()}）时，
 * 服务端下发的 {@link GuiContainer} 弹窗（原版箱子、熔炉、工作台、更多箱子、AE2 终端/无线终端、匠魂工作站、
 * GT5u MUI1/MUI2 机器、多方块输入输出仓等）会在 {@link GuiOpenEvent} 中被拦截：
 * <ul>
 *   <li>将其 {@link Container} 静默挂载到 {@code mc.thePlayer.openContainer}，使服务端的
 *       {@code windowId}、{@code S30PacketWindowItems}、{@code S2FPacketSetSlot} 及 MUI 同步包照常流转；</li>
 *   <li>取消 {@link GuiOpenEvent}，使当前活动的 RTS 界面保持无中断显示，实现零弹窗闪烁；</li>
 *   <li>关闭容器时发送标准 {@link C0DPacketCloseWindow} 并恢复 RTS 界面的虚拟容器，而不调用 {@code displayGuiScreen(null)}；</li>
 *   <li>若自动化在服务端开窗包（如 AE2 无线终端）仍在途时被取消/停止，迟到的弹窗会被拦截并在下一 tick 干净关闭服务端窗口。</li>
 * </ul>
 */
public final class HeadlessContainerHelper {
    // 只给回收诊断提供关窗来源。窗口号会复用，不能拿上一次同号窗口推断本次关窗。
    private static java.lang.ref.WeakReference<Container> serverClose = new java.lang.ref.WeakReference<>(null);
    private static java.lang.ref.WeakReference<Container> commanderClose = new java.lang.ref.WeakReference<>(null);

    public static void serverClosing(Container open) {
        if (open != null && open.windowId != 0) serverClose = new java.lang.ref.WeakReference<>(open);
    }

    public static String closeSource(Container open) {
        if (open != null && serverClose.get() == open) return "服务器通知关闭";
        if (open != null && commanderClose.get() == open) return "指挥官请求关闭";
        return "未观察到关窗指令";
    }

    private static final HeadlessContainerHelper INSTANCE = new HeadlessContainerHelper();
    private static final long AUTO_OPEN_CORRELATION_MS = 2500L;
    public static final int MACHINE_OPEN_TICKS = 100;

    /** 可无头测试的纯策略逻辑：用于在停止/取消后拦截迟到的自动化开窗事件。 */
    public static final class LatePopupPolicy {
        private LatePopupPolicy() {}

        public static boolean shouldArmSuppression(long lastAutoOpenRequestMs, long nowMs) {
            return isPending(lastAutoOpenRequestMs, nowMs, AUTO_OPEN_CORRELATION_MS);
        }

        public static boolean isPending(long lastAutoOpenRequestMs, long nowMs, long budgetMs) {
            return lastAutoOpenRequestMs > 0L
                    && nowMs >= lastAutoOpenRequestMs
                    && (nowMs - lastAutoOpenRequestMs) <= budgetMs;
        }

        public static long storageBudgetMs(int waitTicks) {
            return Math.max(AUTO_OPEN_CORRELATION_MS, 50L * Math.min(200, waitTicks) + 500L);
        }

        public static boolean isSuppressionActive(long suppressUntilMs, long nowMs) {
            return suppressUntilMs > 0L && nowMs <= suppressUntilMs;
        }

        public static boolean isPlayerOpen(boolean manualRequest, boolean autoActive, boolean production,
                                           boolean requested, boolean suppressedLateReply) {
            if (manualRequest) return true;
            if (!autoActive) return !suppressedLateReply;
            return production && !requested;
        }

        /**
         * 判断非开窗类自动化交互（如潜行贴机器放置方块或安装 GT 覆盖板）触发的意外服务端容器弹窗是否应被静默拦截并立即关闭，
         * 防止该意外弹窗被误判为玩家手动开窗而将任务永久阻塞在“等待玩家完成容器交互”。
         */
        public static boolean shouldSuppressUnintendedAutoGui(boolean manualRequest,
                                                              boolean explicitAutoOpenRequested,
                                                              long suppressUnintendedUntilMs,
                                                              long nowMs) {
            return !manualRequest
                    && !explicitAutoOpenRequested
                    && isSuppressionActive(suppressUnintendedUntilMs, nowMs);
        }
    }

    /** 在 RTS 界面内以无头模式运行时当前挂载的隐藏 GuiContainer（若有）。 */
    private static GuiContainer activeHeadlessGui;
    /** 远程 MTE GUI 探针用：在请求发出到容器到达之间临时启用无头托管。 */
    private static java.util.function.Predicate<Container> probeWindow;
    private static boolean productionProbe;
    private static GuiContainer handoff;
    private static Object handoffPlayer;
    private record InventoryRequest(Object player, Object world, GuiScreen previous, GuiScreen inventory) {}
    private static InventoryRequest inventoryRequest;

    /** GuiInventory.initGui replaces openContainer with window zero. Let the current
     * transfer close its own server window first, then yield normally to the player. */
    private static boolean inventoryBusy(Minecraft mc) {
        return InteractionHost.current().isContainerAutomationActive() && !isPlayerOwnedWindow(mc)
                && (activeHeadlessGui != null || awaitingAutoOpen(System.currentTimeMillis())
                || ClickReceipts.live().unsettled() || mc.thePlayer.inventory.getItemStack() != null);
    }

    /** 收起指挥台只等当前这次搬运，无需等待机器完工或隐藏窗口关闭。 */
    public static boolean transferringOnClose(Minecraft mc) {
        return mc != null && mc.thePlayer != null && InteractionHost.current().isContainerAutomationActive()
                && !isPlayerOwnedWindow(mc) && (ClickReceipts.live().unsettled()
                || activeHeadlessGui != null && activeHeadlessGui.inventorySlots == mc.thePlayer.openContainer
                && mc.thePlayer.inventory.getItemStack() != null);
    }

    public static void tickInventoryRequest(Minecraft mc) {
        var request = inventoryRequest;
        if (request == null) return;
        if (mc == null || mc.thePlayer != request.player || mc.theWorld != request.world
                || mc.currentScreen != request.previous || handoff != null || isPlayerOwnedWindow(mc)) {
            inventoryRequest = null;
            return;
        }
        if (inventoryBusy(mc)) return;
        inventoryRequest = null;
        if (!isServerContainerOpen(mc) && mc.thePlayer.inventory.getItemStack() == null)
            mc.displayGuiScreen(request.inventory);
    }

    /** Called around the vanilla GuiContainer.initGui assignment on opening/resizing an RTS screen. */
    public static void restoreAfterRtsInit(Minecraft mc, Container previous, Container dummy) {
        if (previous != null && activeHeadlessGui != null && previous == activeHeadlessGui.inventorySlots
                && mc.thePlayer.openContainer == dummy) mc.thePlayer.openContainer = previous;
    }

    /** Do not close a server window with an unsettled cursor. Show the same GUI instance,
     * without sending another right-click. Never replace a foreground GUI chosen by the player. */
    public static void requestPlayerHandoff(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return;
        Container open = mc.thePlayer.openContainer;
        if (open == null || open == mc.thePlayer.inventoryContainer || InteractionHost.current().isRtsDummyContainer(open)) return;
        playerWindows.add(open);
        if (pendingDeferredCloseContainer == open) {
            pendingDeferredCloseContainer = null;
            pendingDeferredCloseTicks = 0;
        }
        if (activeHeadlessGui != null && activeHeadlessGui.inventorySlots == open) {
            handoff = activeHeadlessGui;
            handoffPlayer = mc.thePlayer;
            activeHeadlessGui = null;
        }
    }

    public static void tickPlayerHandoff(Minecraft mc) {
        if (handoff == null) return;
        if (mc.thePlayer != handoffPlayer || mc.theWorld == null || mc.thePlayer.openContainer != handoff.inventorySlots
                || mc.currentScreen == handoff) {
            handoff = null;
            handoffPlayer = null;
        } else if (mc.currentScreen == null && handoff.inventorySlots.windowId != 0) {
            markManualContainerOpenRequested();
            mc.displayGuiScreen(handoff);
            if (mc.currentScreen == handoff) {
                handoff = null;
                handoffPlayer = null;
            }
        }
    }

    private static boolean preserveWindow(Minecraft mc) {
        if ((mc.thePlayer.inventory == null || mc.thePlayer.inventory.getItemStack() == null)
                && !ClickReceipts.live().owns(mc.thePlayer.openContainer)) return false;
        requestPlayerHandoff(mc);
        return true;
    }
    /** 自动化停止后被拦截的迟到服务端 Container；待 FML 写入其 windowId 后立即发包关闭。 */
    private static Container pendingDeferredCloseContainer;
    private static int pendingDeferredCloseTicks;
    private static final Set<Container> playerWindows = Collections.newSetFromMap(new WeakHashMap<Container, Boolean>());
    private static long manualOpenUntilMs;
    private static long lastAutoOpenRequestMs;
    private static long autoOpenCorrelationMs = AUTO_OPEN_CORRELATION_MS;
    private static volatile NativeGuiOpenAttempt<Container> exactAutoOpen;
    private static long suppressLateAutoContainerUntilMs;
    /** 非开窗类自动化右键（如放置方块、贴覆盖板）期间开启的意外容器弹窗抑制截止时间戳。 */
    private static long suppressUnintendedAutoGuiUntilMs;
    private static boolean bogoChecked;
    private static java.lang.reflect.Field bogoCanTakeField;

    private HeadlessContainerHelper() {}

    public static boolean hasActiveHeadlessContainer() {
        return activeHeadlessGui != null || pendingDeferredCloseContainer != null;
    }

    /** 记录自动化动作刚刚发出了打开容器请求包（如使用 AE2 无线终端或右键方块）。 */
    public static void markAutoContainerOpenRequested() {
        exactAutoOpen = null;
        suppressUnintendedAutoGuiUntilMs = 0L;
        autoOpenCorrelationMs = LatePopupPolicy.storageBudgetMs(MACHINE_OPEN_TICKS);
        lastAutoOpenRequestMs = System.currentTimeMillis();
    }

    /** 远程 MTE GUI 探针发出的容器请求，不经过玩家右键，使用临时自动托管。 */
    public static void beginSyntheticAuto(boolean production, java.util.function.Predicate<Container> match) {
        productionProbe = production;
        probeWindow = match;
    }

    public static void endSyntheticAuto() {
        probeWindow = null;
        productionProbe = false;
    }

    public static boolean canProbe(Minecraft mc, Container owned) {
        return !InteractionHost.current().isAutoControlActive() && !InteractionHost.current().isContainerAutomationActive()
                && canReadDuringStep(mc, owned);
    }

    /** Only the foreground production step can wait for its own observation window. */
    public static boolean canReadDuringStep(Minecraft mc, Container owned) {
        return mc != null && mc.thePlayer != null
                && (mc.currentScreen == null || isInRtsScreen(mc))
                && !shouldYieldContainerActions(mc) && handoff == null && !ClickReceipts.live().unsettled()
                && mc.thePlayer.inventory.getItemStack() == null && !awaitingAutoOpen(System.currentTimeMillis())
                && (!isServerContainerOpen(mc) || owned == mc.thePlayer.openContainer);
    }

    private static boolean awaitingAutoOpen(long now) {
        // The client's tick budget can outlast the wall-clock estimate, especially during a lag spike.
        // The exact request is retired by the owning action on completion, cancellation or manual use.
        var request = exactAutoOpen;
        if (request != null && request.awaitingBlockWindow() && InteractionHost.current().isAutoControlActive()) return true;
        return LatePopupPolicy.isPending(lastAutoOpenRequestMs, now, autoOpenCorrelationMs);
    }

    /** 仅延长当前仓储请求的识别时间，手动交互仍立即撤销关联。 */
    public static void runStorageOpen(NativeGuiOpenAttempt<Container> exact, int waitTicks, Runnable rightClick) {
        runAutoContainerOpen(exact, () -> {
            autoOpenCorrelationMs = LatePopupPolicy.storageBudgetMs(waitTicks);
            rightClick.run();
        });
    }

    /** 只撤销仍属本次取存的请求。手动交互或下一次开窗会立即解除迟到窗口抑制。 */
    public static void retireStorageOpen(NativeGuiOpenAttempt<Container> exact) {
        if (exact == null || exactAutoOpen != exact) return;
        exactAutoOpen = null;
        lastAutoOpenRequestMs = 0L;
        autoOpenCorrelationMs = AUTO_OPEN_CORRELATION_MS;
        markAutoNonGuiInteraction(1500L);
    }

    /** 部分原生工作台会打开两次：本地使用方块时一次，FML 处理服务端通知时再开一次。 */
    public static void runAutoContainerOpen(NativeGuiOpenAttempt<Container> exact, Runnable rightClick) {
        markAutoContainerOpenRequested();
        exactAutoOpen = exact;
        if (exact != null) exact.beginUse();
        try { rightClick.run(); }
        finally { if (exact != null) exact.endUse(); }
    }

    private static boolean inspectingPlayerUse;

    /** Do not start a competing use or its manual window timer during a metered pour.
     * Existing player windows and explicit emergency stops always keep priority. */
    public static boolean beginPlayerUse(Minecraft mc) {
        var host = InteractionHost.current();
        if (host.isMeteringCell()
                && isServerContainerOpen(mc) && !isPlayerOwnedWindow(mc)) {
            inspectingPlayerUse = false;
            host.notifyUser(com.gtnhrts.client.RtsI18n.zhEn("固化器正在按量加工，收回模具后可继续交互",
                    "Wait for the solidifier mold to return before interacting"));
            return false;
        }
        markManualContainerOpenRequested();
        inspectingPlayerUse = !isServerContainerOpen(mc);
        InteractionHost.current().onManualUseRequested(null);
        if (inspectingPlayerUse) InteractionHost.current().onInspectionClick(mc, null);
        return true;
    }

    public static void endPlayerUse() { inspectingPlayerUse = false; }

    public static void blockChanged(Object connection, int x, int y, int z) {
        var request = exactAutoOpen;
        if (request != null) request.blockChanged(connection, x, y, z);
    }

    /** 只关联右键期间实际发出的方块包，不采信准星指向。 */
    public static void observeBlockUse(Object connection, C08PacketPlayerBlockPlacement use) {
        var request = exactAutoOpen;
        if (request != null) request.sentBlockUse(connection, use.func_149576_c(), use.func_149571_d(),
                use.func_149570_e(), use.func_149568_f());
        if (use.func_149568_f() == 255) return;
        var pos = new BlockPos3(use.func_149576_c(), use.func_149571_d(), use.func_149570_e());
        if (connection instanceof com.gtnhrts.compat.FunctionalDrawer.ServerTime time)
            time.gtnhrts$drawerActivations().sent(pos);
        if (ClickReceipts.dispatching() || !inspectingPlayerUse) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && connection == mc.getNetHandler()) {
            InteractionHost.current().onInspectionClick(mc, pos);
            InteractionHost.current().onManualUseRequested(pos);
        }
    }

    /** 玩家实际使用方块/物品后，优先等待其服务端窗口；没有窗口的右键会自然超时。 */
    public static void markManualContainerOpenRequested() {
        inventoryRequest = null;
        exactAutoOpen = null;
        lastAutoOpenRequestMs = 0L;
        suppressLateAutoContainerUntilMs = 0L;
        suppressUnintendedAutoGuiUntilMs = 0L;
        manualOpenUntilMs = System.currentTimeMillis() + AUTO_OPEN_CORRELATION_MS;
    }

    /**
     * 记录自动化动作刚刚执行了一次明确不希望打开 GUI 容器的世界交互（如贴着机器/仓室潜行放方块或安装 GT 覆盖板）。
     * 若在 {@code windowMs} 窗口内意外收到服务端开窗事件，将自动拦截并在下一 tick 发送关窗包，绝不污染 {@code playerWindows}。
     */
    public static void markAutoNonGuiInteraction(long windowMs) {
        long now = System.currentTimeMillis();
        long targetUntil = now + Math.max(200L, Math.min(windowMs, 4000L));
        if (targetUntil > suppressUnintendedAutoGuiUntilMs) {
            suppressUnintendedAutoGuiUntilMs = targetUntil;
        }
    }

    public static boolean isPlayerOwnedWindow(Minecraft mc) {
        return isServerContainerOpen(mc) && playerWindows.contains(mc.thePlayer.openContainer);
    }

    /** 分装或取货在光标持物时中断，交还原窗口。此时关窗可能丢出容器和余液。 */
    public static boolean retainCursorWindow(Container open, net.minecraft.entity.player.InventoryPlayer inventory) {
        if (open == null || InteractionHost.current().isRtsDummyContainer(open) || inventory.getItemStack() == null) return false;
        playerWindows.add(open);
        if (pendingDeferredCloseContainer == open) {
            pendingDeferredCloseContainer = null;
            pendingDeferredCloseTicks = 0;
        }
        return true;
    }

    public static boolean isPersonalInventoryScreen(net.minecraft.client.gui.GuiScreen screen) {
        return InteractionHost.current().isScreenHoldingLocalStack(screen)
                || screen instanceof net.minecraft.client.gui.inventory.GuiInventory
                || screen instanceof net.minecraft.client.gui.inventory.GuiContainerCreative;
    }

    public static boolean shouldYieldContainerActions(Minecraft mc) {
        // 背包使用 windowId=0。玩家整理背包时，不能给同一个玩家再挂载机器或 AE2 窗口。
        return (mc != null && isPersonalInventoryScreen(mc.currentScreen)) || isPlayerOwnedWindow(mc)
                || LatePopupPolicy.isSuppressionActive(manualOpenUntilMs, System.currentTimeMillis());
    }

    /** Between completed steps only. A manual window, its cursor and any in-flight
     * click belong to their current owner until the normal handoff completes. */
    public static boolean readyForResupply(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || shouldYieldContainerActions(mc)
                || ClickReceipts.live().unsettled() || handoff != null) return false;
        if (mc.thePlayer.inventory.getItemStack() != null)
            throw new ClickReceipts.Hold("上一笔操作仍有光标物品，请核对后继续");
        if (!isServerContainerOpen(mc)) return true;
        if (activeHeadlessGui != null && activeHeadlessGui.inventorySlots == mc.thePlayer.openContainer)
            closeServerContainerSafely(mc);
        return false;
    }

    /**
     * 当自动化动作在发出开窗请求包后不久即被取消/停止时，开启一个短暂的弹窗抑制窗口，
     * 防止在途的服务端 GUI 包（如 AE2 无线终端）在任务已归于空闲后突然弹出并卡在屏幕上。绝不对玩家手动交互生效。
     */
    public static void suppressLateAutoContainerOpens(long windowMs) {
        long now = System.currentTimeMillis();
        if (awaitingAutoOpen(now)) {
            long targetUntil = now + Math.max(200L, Math.min(windowMs, 4000L));
            if (targetUntil > suppressLateAutoContainerUntilMs) {
                suppressLateAutoContainerUntilMs = targetUntil;
            }
        }
    }

    /**
     * 每个客户端 tick 调用：一旦 FML/NetHandlerPlayClient 为 {@link #onGuiOpen(GuiOpenEvent)} 中被拦截的
     * 迟到自动化服务端容器写入了 {@code windowId}，立即补发 {@link C0DPacketCloseWindow} 将其关闭。
     */
    public static void tickDeferredCleanup(Minecraft mc) {
        if (exactAutoOpen != null && (mc == null || mc.theWorld == null
                || !awaitingAutoOpen(System.currentTimeMillis()))) {
            exactAutoOpen = null;
        }
        if (activeHeadlessGui != null && (mc == null || mc.thePlayer == null
                || mc.thePlayer.openContainer != activeHeadlessGui.inventorySlots)) {
            GtnhRtsMod.LOG.debug("[HeadlessContainer] Lost window {} ({}) on {}",
                    activeHeadlessGui.inventorySlots.windowId, activeHeadlessGui.inventorySlots.getClass().getSimpleName(),
                    mc == null || mc.currentScreen == null ? "world" : mc.currentScreen.getClass().getSimpleName());
            activeHeadlessGui = null;
        }
        // 等用户退出前台界面，再显示仍然属于当前玩家的原窗口。无需重新右键。
        if (activeHeadlessGui != null && mc.currentScreen == null && mc.theWorld != null && isPlayerOwnedWindow(mc)) {
            GuiContainer held = activeHeadlessGui;
            activeHeadlessGui = null;
            markManualContainerOpenRequested();
            mc.displayGuiScreen(held);
        }
        if (pendingDeferredCloseContainer == null) return;
        if (mc == null || mc.thePlayer == null) {
            pendingDeferredCloseContainer = null;
            pendingDeferredCloseTicks = 0;
            activeHeadlessGui = null;
            return;
        }
        Container pending = pendingDeferredCloseContainer;
        if (mc.thePlayer.openContainer != pending) {
            // 新开窗口取代了延迟关闭的旧窗口。旧窗口号可能复用，不能关窗或清空新光标。
            pendingDeferredCloseContainer = null;
            pendingDeferredCloseTicks = 0;
            if (activeHeadlessGui != null && activeHeadlessGui.inventorySlots == pending) activeHeadlessGui = null;
            return;
        }
        if (preserveWindow(mc) || retainCursorWindow(pending, mc.thePlayer.inventory)) return;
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
     * 临时设置 BogoSorter 的 {@code ShortcutHandler.SetCanTakeStack} 标志位（纯客户端）。
     * BogoSorter 启动时将 {@code SetCanTakeStack} 初始化为 {@code false}，仅当真人在 GuiContainer 内点击鼠标时
     * 才会翻转为 {@code true}；若不在程序化调用玩家背包 {@code windowClick} 期间临时开启它，
     * BogoSorter 的 {@code SlotMixin} 会拦截客户端本地 {@code slotClick}，却照常向服务端发送
     * {@code C0EPacketClickWindow}，从而引发严重的客户端/服务端鼠标光标物品失步！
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

    /** 返回在 BuilderScreen 内以无头模式运行时当前挂载的隐藏 GuiContainer，无则返回 null。 */
    public static GuiContainer getActiveHeadlessGui() {
        return activeHeadlessGui;
    }

    /** 当玩家当前正在查看 RTS 虚拟容器界面（BuilderScreen 或 LiquidCommanderScreen）时返回 true。 */
    public static boolean isInRtsScreen(Minecraft mc) {
        return mc != null && InteractionHost.current().isRtsVirtualScreen(mc.currentScreen);
    }

    /**
     * 当玩家正在查看任何用户交互界面（RTS 界面、NEI/背包、BetterQuesting 任务书、模组 GUI 等）时返回 true；
     * RTS 自动化在后台打开/关闭服务端容器时绝不能强行关闭或覆盖这些界面（Bug #1）。
     */
    public static boolean isHeadlessHostScreen(Minecraft mc) {
        if (mc == null || mc.currentScreen == null) return false;
        if (isInRtsScreen(mc)) return true;
        return AutoInputGuard.isUserInteractiveGui(mc, mc.currentScreen);
    }

    /**
     * 仅当当前确实打开了真实的服务端同步容器（箱子、机器、工作台、仓室等）时返回 true——
     * 严格排除原版 {@code inventoryContainer} 以及 {@link BuilderScreen} 的本地虚拟容器（{@code windowId == 0}）。
     */
    public static boolean isServerContainerOpen(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return false;
        Container open = mc.thePlayer.openContainer;
        return open != null
                && open != mc.thePlayer.inventoryContainer
                && open.windowId != 0;
    }

    /**
     * 返回当前打开的服务端容器；若当前未打开任何服务端容器则返回 {@code null}。
     */
    public static Container getOpenServerContainer(Minecraft mc) {
        return isServerContainerOpen(mc) ? mc.thePlayer.openContainer : null;
    }

    /**
     * 为给定的 {@code player.inventory.mainInventory[mainInvIdx]} 索引（0..35）解析真实的
     * {@code ContainerPlayer.inventorySlots} 槽位号（slotNumber）。
     * 绝不假定 {@code slotNumber == mainInvIdx}，因为 GTNH 中的各类模组（Baubles、Backhand、
     * Traveller's Gear、星系 Galacticraft 等）都可能向 {@code ContainerPlayer} 插入额外槽位。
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
     * 可无头测试的纯 Java 快捷栏交换目标选择与交换后校验策略。
     * 优先检查 {@code chosenHotbar} 并要求完整 NBT 标签严格相等，确保装满流体的通用流体单元（UFC）
     * 或有电的电动工具绝不会与快捷栏 0 号槽里的空单元或没电工具混淆。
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

        public static int chooseProductionSlot(int preferred, boolean[] occupied, int reservedSlots) {
            int candidate = chooseTargetHotbarSlot(preferred, occupied);
            if (!occupied[candidate] || (reservedSlots & (1 << candidate)) == 0) return candidate;
            for (int i = 8; i >= 0; i--) {
                if ((reservedSlots & (1 << i)) == 0) return i;
            }
            // 九格都已占用。使用主背包与快捷栏的原子交换，ProductionHotbar 负责保管和还原。
            return candidate;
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
     * 使用精确解析的 {@code ContainerPlayer} 槽位号合法地将 {@code mainInventory[mainInvIdx]} 交换至
     * {@code hotbarSlot}（0..8），并支持可选的 mode-0 拾取/放置回退。
     */
    public static boolean swapMainInventoryToHotbar(Minecraft mc, int mainInvIdx, int hotbarSlot) {
        return swapMainInventoryToHotbar(mc, mainInvIdx, hotbarSlot, false);
    }

    public static boolean swapMainInventoryToHotbar(Minecraft mc, int mainInvIdx, int hotbarSlot, boolean usePickupFallback) {
        if (mc == null || mc.thePlayer == null || mc.playerController == null) return false;
        if (isPlayerOwnedWindow(mc)) return false;
        if (mainInvIdx < 0 || mainInvIdx >= 36 || hotbarSlot < 0 || hotbarSlot >= 9) return false;
        boolean[] occupied = new boolean[9];
        for (int i = 0; i < occupied.length; i++) occupied[i] = mc.thePlayer.inventory.mainInventory[i] != null;
        int chosenHotbar = InteractionHost.current().chooseHotbarSwapSlot(hotbarSlot, occupied);
        if (chosenHotbar < 0) chosenHotbar = HotbarSwapPolicy.chooseTargetHotbarSlot(hotbarSlot, occupied);
        closeServerContainerSafely(mc);
        if (isPlayerOwnedWindow(mc)) return false;

        // A hotbar swap cannot establish who owns an interrupted cursor.
        if (isServerContainerOpen(mc) || mc.thePlayer.inventory.getItemStack() != null) {
            if (ClickReceipts.dispatching()) throw new ClickReceipts.Hold("快捷栏交换前请先核对窗口与光标物品");
            return false;
        }

        int srcSlot = findPlayerInventoryContainerSlot(mc, mainInvIdx);
        if (srcSlot < 0) return false;

        net.minecraft.item.ItemStack rawExpected = mc.thePlayer.inventory.mainInventory[mainInvIdx];
        net.minecraft.item.ItemStack expected = rawExpected != null ? rawExpected.copy() : null;
        // 每 tick 始终只发送唯一一个原子的 MODE_HOTBAR_SWAP（mode=2）数据包！
        // 原版 Container.slotClick(mode=2) 会原子化交换/移动 srcSlot <-> hotbar[chosenHotbar]，
        // 无论 hotbar[chosenHotbar] 为空还是已有物品均不经过鼠标光标，彻底杜绝
        // 同 tick 多包被服务端拒绝而导致物品卡在服务端光标上的风险！
        net.minecraft.item.ItemStack displaced = net.minecraft.item.ItemStack.copyItemStack(
                mc.thePlayer.inventory.mainInventory[chosenHotbar]);
        playerInventoryWindowClick(mc, srcSlot, chosenHotbar, 2);
        InteractionHost.current().onHotbarSwap(mainInvIdx, chosenHotbar, displaced);

        // 选中当前持有目标物品且 NBT 完全匹配的快捷栏槽位（优先检查 chosenHotbar！）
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
     * 安全执行玩家背包的 {@code windowClick(0, ...)}（如快捷栏交换或 2x2 合成），
     * 即便当前打开了 {@link BuilderScreen}（其虚拟容器 {@code windowId == 0} 且槽位数为 0）也能正常工作，
     * 同时在客户端线程临时放行 BogoSorter 的 {@code SetCanTakeStack} 守卫。
     */
    public static void playerInventoryWindowClick(Minecraft mc, int slotId, int mouseButton, int mode) {
        if (mc == null || mc.thePlayer == null || mc.playerController == null) return;
        if (isPlayerOwnedWindow(mc)) return;
        Container prev = mc.thePlayer.openContainer;
        if (slotId < 0 || slotId >= mc.thePlayer.inventoryContainer.inventorySlots.size()
                || (prev != null && prev != mc.thePlayer.inventoryContainer && prev.windowId != 0)) {
            if (ClickReceipts.dispatching()) throw new ClickReceipts.Hold("背包窗口或目标格已变化");
            return;
        }
        boolean swapped = (prev != mc.thePlayer.inventoryContainer && (prev == null || prev.windowId == 0));
        Boolean prevBogo = setBogoCanTakeStack(true);
        if (swapped) {
            mc.thePlayer.openContainer = mc.thePlayer.inventoryContainer;
        }
        try {
            GuiClickDriver.playerClick(mc, slotId, mouseButton, mode);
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
     * 仅安全关闭服务端同步容器（绝不关闭 {@link BuilderScreen} 本身！）。
     * 处于 {@link BuilderScreen} 内时，发送 {@link C0DPacketCloseWindow}，清理隐藏的容器/MUI 状态，
     * 并静默恢复 {@link BuilderScreen} 的本地虚拟容器。
     */
    public static void closeServerContainerSafely(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) {
            activeHeadlessGui = null;
            pendingDeferredCloseContainer = null;
            pendingDeferredCloseTicks = 0;
            return;
        }
        tickDeferredCleanup(mc);
        if (isPlayerOwnedWindow(mc) || preserveWindow(mc)) return;
        Container open = mc.thePlayer.openContainer;
        boolean hasServerWindow = open != null
                && open != mc.thePlayer.inventoryContainer
                && open.windowId != 0;

        if (!hasServerWindow) {
            // 绝不关闭 BuilderScreen / LiquidCommanderScreen 或 inventoryContainer！
            // 若自动打开的 AE2 无线终端 / CraftAmount 数量界面在无 windowId 的情况下仍停留在前台，将其关闭。
            if (!isInRtsScreen(mc) && mc.currentScreen != null
                    && (!(mc.currentScreen instanceof GuiContainer)
                    || !playerWindows.contains(((GuiContainer) mc.currentScreen).inventorySlots))
                    && (mc.currentScreen.getClass().getName().contains("appeng.client.gui.implementations.GuiME")
                    || mc.currentScreen.getClass().getName().contains("wirelesscraftingterminal.client.gui.GuiWireless")
                    || UnifiedStorageBridge.isAe2CraftAmountScreen(mc.currentScreen))) {
                mc.thePlayer.closeScreen();
            }
            activeHeadlessGui = null;
            return;
        }

        if (retainCursorWindow(open, mc.thePlayer.inventory)) return;
        commanderClose = new java.lang.ref.WeakReference<>(open);
        InventoryReturnSync.closing(mc.thePlayer, open);
        if (isHeadlessHostScreen(mc) || (activeHeadlessGui != null && activeHeadlessGui.inventorySlots == open)) {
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
            // 恢复宿主界面的本地容器（或 inventoryContainer），保持 NEI/任务书/模组/RTS 界面完好无损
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
     * 当用户主动关闭 {@link BuilderScreen} 本身（例如按下 Esc）时调用，
     * 公共自动化动作自己管理后台窗口，退出宿主不能关闭仍在使用的服务器容器。
     */
    public static void onBuilderScreenClosed(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) {
            activeHeadlessGui = null;
            pendingDeferredCloseContainer = null;
            pendingDeferredCloseTicks = 0;
            return;
        }
        tickDeferredCleanup(mc);
        if (activeHeadlessGui != null && activeHeadlessGui.inventorySlots == mc.thePlayer.openContainer
                && (InteractionHost.current().isContainerAutomationActive()
                        || ClickReceipts.live().unsettled())) return;
        if (isPlayerOwnedWindow(mc) || preserveWindow(mc)) return;
        Container open = mc.thePlayer.openContainer;
        if (activeHeadlessGui != null && open == activeHeadlessGui.inventorySlots
                && open != null && open != mc.thePlayer.inventoryContainer && open.windowId != 0) {
            if (retainCursorWindow(open, mc.thePlayer.inventory)) return;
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
        } else if (InteractionHost.current().isRtsDummyContainer(open) && mc.thePlayer.inventoryContainer != null) {
            // FIX-017：若当前挂载的是纯客户端占位容器 RtsDummyContainer（windowId == 0），无需向服务端发关窗包，直接复位为玩家背包容器
            mc.thePlayer.openContainer = mc.thePlayer.inventoryContainer;
        }
        activeHeadlessGui = null;
        pendingDeferredCloseContainer = null;
        pendingDeferredCloseTicks = 0;
    }

    /**
     * 当 RTS 虚拟界面通过 {@code displayGuiScreen(null)} 关闭时，
     * 原版 {@code GuiContainer.onGuiClosed()} 不会自动把 {@code thePlayer.openContainer} 还原为 {@code inventoryContainer}；
     * 此处在无活跃隐藏服务端容器时安全复位，杜绝占位容器残留在主世界会话中（FIX-017）。
     */
    public static void restorePlayerContainerOnRtsScreenClosed(Minecraft mc, Container screenDummyContainer) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventoryContainer == null) return;
        Container open = mc.thePlayer.openContainer;
        if (open == screenDummyContainer || InteractionHost.current().isRtsDummyContainer(open)) {
            mc.thePlayer.openContainer = mc.thePlayer.inventoryContainer;
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onGuiOpen(GuiOpenEvent event) {
        if (event == null || (handoff != null && event.gui == handoff)) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return;

        if (event.gui instanceof net.minecraft.client.gui.inventory.GuiInventory
                || event.gui instanceof net.minecraft.client.gui.inventory.GuiContainerCreative) {
            // Creative inventory already assigned its local container in the constructor.
            if (event.gui instanceof net.minecraft.client.gui.inventory.GuiContainerCreative creative
                    && activeHeadlessGui != null && mc.thePlayer.openContainer == creative.inventorySlots)
                mc.thePlayer.openContainer = activeHeadlessGui.inventorySlots;
            if (inventoryBusy(mc)) {
                inventoryRequest = new InventoryRequest(mc.thePlayer, mc.theWorld, mc.currentScreen, event.gui);
                event.setCanceled(true);
                InteractionHost.current().notifyUser(com.gtnhrts.client.RtsI18n.zhEn("本次操作完成后打开背包",
                        "Opening inventory after the current transfer"));
                return;
            }
        }
        // Returning to the world must not tear down an active transfer.
        if (isHeadlessHostScreen(mc) && activeHeadlessGui != null && event.gui != mc.currentScreen
                && (event.gui == null
                || !(event.gui instanceof GuiContainer)
                || InteractionHost.current().isRtsVirtualScreen(event.gui))) {
            onBuilderScreenClosed(mc);
            return;
        }

        if (activeHeadlessGui != null && isPersonalInventoryScreen(event.gui)
                && activeHeadlessGui.inventorySlots == mc.thePlayer.openContainer) {
            closeServerContainerSafely(mc);
        }
        if (event.gui == null) return;
        if (!(event.gui instanceof GuiContainer)) return;
        if (InteractionHost.current().isRtsVirtualScreen(event.gui)
                || event.gui instanceof net.minecraft.client.gui.inventory.GuiInventory
                || event.gui instanceof net.minecraft.client.gui.inventory.GuiContainerCreative) return;

        GuiContainer incoming = (GuiContainer) event.gui;
        Container container = incoming.inventorySlots;
        if (container == null || container == mc.thePlayer.inventoryContainer) return;

        boolean synthetic = probeWindow != null && (productionProbe ? canReadDuringStep(mc, container)
                : canProbe(mc, container)) && probeWindow.test(container);
        boolean autoActive = InteractionHost.current().isAutoControlActive() || synthetic;
        long now = System.currentTimeMillis();
        boolean requested = awaitingAutoOpen(now) || synthetic;
        boolean late = !autoActive && LatePopupPolicy.isSuppressionActive(suppressLateAutoContainerUntilMs, now);
        boolean manual = LatePopupPolicy.isSuppressionActive(manualOpenUntilMs, now);
        boolean inventoryTookOver = !manual && requested && isPersonalInventoryScreen(mc.currentScreen);
        if (inventoryTookOver || LatePopupPolicy.shouldSuppressUnintendedAutoGui(manual, requested, suppressUnintendedAutoGuiUntilMs, now)) {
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
            GtnhRtsMod.LOG.debug("[HeadlessContainer] Deferred close of {} ({})", incoming.getClass().getSimpleName(),
                    inventoryTookOver ? "player inventory open" : "unexpected automation window");
            return;
        }
        if (exactAutoOpen != null && requested && autoActive && !manual) {
            NativeGuiOpenAttempt.Event kind = exactAutoOpen.observe(incoming.getClass().getName(), container, container.windowId == 0);
            if (kind == NativeGuiOpenAttempt.Event.LOCAL_PREVIEW) {
                // 客户端正在处理方块交互，此时不要改动玩家当前打开的容器。
                // FML 会另建实际容器，并在 GuiOpenEvent 返回后设置它的窗口编号。
                event.setCanceled(true);
                GtnhRtsMod.LOG.debug("[HeadlessContainer] Ignored local workbench preview; waiting for FML server window");
                return;
            }
            exactAutoOpen = null;
            if (kind == NativeGuiOpenAttempt.Event.FOREIGN) {
                lastAutoOpenRequestMs = 0L;
                requested = false;
            }
        }
        boolean backgroundAction = InteractionHost.current().isContainerAutomationActive() || synthetic;
        if (LatePopupPolicy.isPlayerOpen(manual,
                autoActive, backgroundAction, requested, late)) {
            // GuiOpenEvent 到达时 windowId 可能尚未写入，按 Container 对象记录归属。
            if (activeHeadlessGui == null || activeHeadlessGui.inventorySlots != container) {
                playerWindows.add(container);
                InteractionHost.current().onInspectionWindow(mc, manual ? container : null);
                if (isInRtsScreen(mc) && !incoming.getClass().getName().startsWith("codechicken.nei.")) {
                    // displayGuiScreen 随后会调用旧 Builder 的 onGuiClosed。服务器已切到新窗，
                    // 此时再为旧窗发送 CloseWindow 可能会连玩家刚开的新窗一并关闭。
                    activeHeadlessGui = null;
                    pendingDeferredCloseContainer = null;
                    pendingDeferredCloseTicks = 0;
                }
                manualOpenUntilMs = 0L;
            }
            return;
        }
        if (!autoActive) {
            // 拦截自动化停止/取消时请求包仍在途的迟到服务端 GUI 弹窗（如 AE2 无线终端），
            // 并在下一个客户端 tick 将对应的服务端窗口发包关闭。
            if (late) {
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

        boolean backgroundProduction = (mc.currentScreen == null && backgroundAction && requested) || synthetic;
        lastAutoOpenRequestMs = 0L;
        if (!backgroundProduction && !isHeadlessHostScreen(mc)) return;

        // 绑定新容器前先干净地关闭前一个隐藏 GUI
        if (activeHeadlessGui != null && activeHeadlessGui != incoming) {
            try {
                activeHeadlessGui.onGuiClosed();
            } catch (Throwable ignored) {}
        }
        pendingDeferredCloseContainer = null;
        pendingDeferredCloseTicks = 0;

        // 在不退出 RTS 界面的前提下，将真实的服务端同步 Container 挂载到 player.openContainer！
        // 注：NetHandlerPlayClient / FMLNetworkHandler / MUI2 会在 displayGuiScreen 返回后立即
        // （MUI2 则在其之前）写入 container.windowId，因此后续 windowClick 行为完全一致。
        mc.thePlayer.openContainer = container;
        activeHeadlessGui = incoming;

        // 始终为静默绑定的 GuiContainer 填充 mc/width/height，防止 NEI 的 DefaultOverlayHandler
        // （例如 GuiCrafting / CraftingStationGui）在访问 gui.mc 时触发 NullPointerException！
        String clsName = incoming.getClass().getName();
        try {
            incoming.mc = mc;
            if (mc.currentScreen != null) {
                incoming.width = Math.max(320, mc.currentScreen.width);
                incoming.height = Math.max(240, mc.currentScreen.height);
            } else {
                net.minecraft.client.gui.ScaledResolution resolution = new net.minecraft.client.gui.ScaledResolution(
                        mc, mc.displayWidth, mc.displayHeight);
                incoming.width = resolution.getScaledWidth();
                incoming.height = resolution.getScaledHeight();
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
                // Binnie Core 的 GuiCraftGUI（如 Compartment / 组合箱）的全部 200-400 个分页 CustomSlots
                // 会在 Window.initGui() -> WindowCompartment.initialiseClient() 内通过 MessageCraftGUI(SLOT_REG) 向服务端完成注册！
                incoming.setWorldAndResolution(mc, incoming.width, incoming.height);
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[HeadlessContainer] Binnie CraftGUI headless initGui warning: {}", t.toString());
            }
        }

        event.setCanceled(true);
        GtnhRtsMod.LOG.debug("[HeadlessContainer] Silently bound {} (container={}) while staying in {}",
                incoming.getClass().getSimpleName(), container.getClass().getSimpleName(),
                mc.currentScreen == null ? "world" : mc.currentScreen.getClass().getSimpleName());
    }

    /**
     * 可无头测试的纯策略逻辑：识别在收到 {@code S2DPacketOpenWindow} 后需通过客户端->服务端 GUI 握手
     * 异步注册存储槽位的容器（例如 Binnie Core 的 {@code ContainerCraftGUI}）。
     */
    public static final class AsyncSlotSyncPolicy {
        public static final int MAX_BINNIE_SLOT_REG_WAIT_TICKS = 20;
        public static final int MAX_BINNIE_FULL_SYNC_WAIT_TICKS = BinnieSyncPolicy.MAX_BINNIE_FULL_SYNC_WAIT_TICKS;

        private AsyncSlotSyncPolicy() {}

        public static boolean shouldWaitForDynamicSlotRegistration(String containerClassName,
                                                                   int currentSlotCount,
                                                                   int waitedTicks) {
            if (BinnieSyncPolicy.isBinnieContainerClass(containerClassName)) {
                return currentSlotCount <= 36 && waitedTicks < MAX_BINNIE_SLOT_REG_WAIT_TICKS;
            }
            return false;
        }

        /**
         * Binnie {@code ContainerCraftGUI} 客户端会立即本地创建全部 436 格，但服务端要等两批
         * {@code MessageCraftGUI(slot-reg)} 处理完毕后才会下发长度匹配 436 的完整 {@code S30PacketWindowItems}。
         * 在收到完整 {@code S30} 之前必须继续等待，禁止提前结束开窗或发点击包。
         */
        public static boolean shouldWaitForDynamicSlotRegistration(String containerClassName,
                                                                   int currentSlotCount,
                                                                   boolean fullWindowSynced,
                                                                   int waitedTicks) {
            if (currentSlotCount <= 36) {
                return shouldWaitForDynamicSlotRegistration(containerClassName, currentSlotCount, waitedTicks);
            }
            return BinnieSyncPolicy.isBinnieContainerClass(containerClassName)
                    && !fullWindowSynced && waitedTicks < MAX_BINNIE_FULL_SYNC_WAIT_TICKS;
        }
    }

    public static boolean isAsyncSlotSyncPending(Container open, int waitedTicks) {
        if (open == null || open.inventorySlots == null) return false;
        return AsyncSlotSyncPolicy.shouldWaitForDynamicSlotRegistration(
                open.getClass().getName(),
                open.inventorySlots.size(),
                com.gtnhrts.interaction.window.ChestWindowSync.received(open),
                waitedTicks);
    }
}
