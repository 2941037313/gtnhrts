package com.rtsforeman.legacy.client;

import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.features.mining.MiningManager;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.control.NavigationInputBridge;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.ui.island.MuoniumIslandBridge;
import com.rtsforeman.legacy.ui.screen.LiquidCommanderScreen;
import com.rtsforeman.legacy.ui.screen.StandaloneQuantityPickerOverlay;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.InputEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiIngameMenu;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.MouseHelper;
import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.client.event.MouseEvent;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * 当自动化 RTS 生产或旁观锁定模式（Watch-Lock）激活时接管并保护物理鼠标/键盘输入：
 * <ul>
 *   <li>防止 Minecraft 在自动化 GUI/世界交互期间捕获（{@code Mouse.setGrabbed(true)}）或重置跳转
 *       （{@code Mouse.setCursorPosition}）用户的操作系统鼠标指针；</li>
 *   <li>在旁观锁定模式（{@link #watchLocked}）下使游戏窗口变为纯只读视图，避免视口内的点击/按键
 *       干扰自动化流程或抢占用户的鼠标键盘焦点（可按 {@code Ctrl+Shift+U} 手动紧急解锁）。</li>
 * </ul>
 *
 * <p>普通自动动作期间不再吞掉世界内的物理左右键：仅旁观锁定（{@link #watchLocked}）与
 * {@code automationCamera} 的 {@code locksWorldLook} 仍会取消世界内鼠标事件；自动接管容器界面的
 * 物理鼠标事件仍在 {@link #onClientTick} 中丢弃。</p>
 */
public final class AutoInputGuard {
    /**
     * 为 true 时，游戏窗口处于纯旁观/只读锁定模式：
     * 绝不捕获或跳转系统鼠标指针，失去窗口焦点时绝不自动暂停游戏，
     * 拦截世界中的角色操作，保留打开控制台、急停任务与解锁等快捷键。
     */
    public static volatile boolean watchLocked = false;

    private static final class LockedMouseHelper extends MouseHelper {
        private boolean locked() {
            Minecraft mc = Minecraft.getMinecraft();
            return watchLocked || (mc != null && mc.theWorld != null && mc.currentScreen == null && locksWorldLook());
        }

        @Override
        public void grabMouseCursor() {
            if (locked()) {
                if (Mouse.isCreated() && Mouse.isGrabbed()) {
                    Mouse.setGrabbed(false);
                }
                this.deltaX = 0;
                this.deltaY = 0;
                return;
            }
            super.grabMouseCursor();
        }

        @Override
        public void ungrabMouseCursor() {
            if (locked()) {
                // 关键：严禁调用 super.ungrabMouseCursor()，因为该方法会调用 Mouse.setCursorPosition(w/2, h/2)，
                // 导致每次自动打开箱子或机器 GUI 时强行把用户的系统鼠标指针拽回屏幕正中央！
                if (Mouse.isCreated() && Mouse.isGrabbed()) {
                    Mouse.setGrabbed(false);
                }
                this.deltaX = 0;
                this.deltaY = 0;
                return;
            }
            super.ungrabMouseCursor();
        }

        @Override
        public void mouseXYChange() {
            if (locked()) {
                // 清空 LWJGL 硬件鼠标位移增量，但不触碰系统鼠标指针位置
                if (Mouse.isCreated()) {
                    Mouse.getDX();
                    Mouse.getDY();
                }
                this.deltaX = 0;
                this.deltaY = 0;
            } else {
                super.mouseXYChange();
            }
        }
    }

    private static final ScreenLockPolicy.WatchLockPauseTracker PAUSE_FOCUS_TRACKER =
            new ScreenLockPolicy.WatchLockPauseTracker();

    private LockedMouseHelper lockedMouseHelper;
    private boolean unlockChordWasDown;
    private long lastWasdHintMs;

    public static void setWatchLocked(boolean enable) {
        Minecraft mc = Minecraft.getMinecraft();
        boolean changed = watchLocked != enable;
        watchLocked = enable;
        if (mc != null && mc.gameSettings != null) {
            if (changed) KeyBinding.unPressAllKeys();
            mc.gameSettings.pauseOnLostFocus =
                    PAUSE_FOCUS_TRACKER.onToggle(enable, mc.gameSettings.pauseOnLostFocus);
            if (enable) {
                mc.inGameHasFocus = false;
                if (Mouse.isCreated() && Mouse.isGrabbed()) {
                    Mouse.setGrabbed(false);
                }
            } else if (changed && mc.theWorld != null && mc.currentScreen == null
                    && org.lwjgl.opengl.Display.isActive()) {
                mc.setIngameFocus();
            }
        } else if (!enable) {
            PAUSE_FOCUS_TRACKER.reset();
        }
    }

    /** 只在世界画面屏蔽玩家的角色操作；菜单、急停键与导航系统的模拟输入各自照常处理。 */
    public static boolean blocksPhysicalPlayerBinding(KeyBinding binding) {
        if (!watchLocked || binding == null) return false;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.currentScreen != null || mc.gameSettings == null) return false;
        GameSettings keys = mc.gameSettings;
        if (binding == keys.keyBindForward || binding == keys.keyBindBack || binding == keys.keyBindLeft
                || binding == keys.keyBindRight || binding == keys.keyBindJump || binding == keys.keyBindSneak
                || binding == keys.keyBindSprint || binding == keys.keyBindAttack || binding == keys.keyBindUseItem
                || binding == keys.keyBindDrop || binding == keys.keyBindPickBlock) return true;
        for (KeyBinding hotbar : keys.keyBindsHotbar) {
            if (binding == hotbar) return true;
        }
        return false;
    }

    private static boolean locksWorldLook() {
        return !com.rtsforeman.camera.CameraMode.isActive()
                && !com.rtsforeman.legacy.features.lootgames.PuzzleController.get().running()
                && ScreenLockPolicy.locksWorldLook(RtsConfig.automationCamera, TaskManager.get().isAutoControlActive(),
                MiningManager.get().getMiner().isActive(), TaskManager.get().isProductionControlActive());
    }

    public static boolean isMouseLocked(Minecraft mc) {
        if (watchLocked) {
            return mc == null || mc.currentScreen == null;
        }
        if (!TaskManager.get().isAutoControlActive()) return false;
        if (mc == null) return false;
        GuiScreen screen = mc.currentScreen;
        return screen == null ? locksWorldLook() : !isUserInteractiveGui(mc, screen);
    }

    /** 纯 Java、支持无头单元测试的界面交互性与输入守卫策略（零 Minecraft/LWJGL 类引用）。 */
    public static final class ScreenLockPolicy {
        public static final long WASD_HINT_COOLDOWN_MS = 5000L;

        public enum BotContainerKeyAction {
            PASS_THROUGH,
            PAUSE_OR_TOGGLE,
            HARD_STOP,
            BLOCK_CONTAINER_CLOSE
        }

        /** 纯 Java 状态追踪器，用于在切换旁观锁定模式（Watch-Lock）前后保存并恢复玩家原有的 {@code pauseOnLostFocus} 设置。 */
        public static final class WatchLockPauseTracker {
            private Boolean savedPauseOnLostFocus;

            public synchronized boolean onToggle(boolean enable, boolean currentPauseOnLostFocus) {
                if (enable) {
                    if (savedPauseOnLostFocus == null) {
                        savedPauseOnLostFocus = Boolean.valueOf(currentPauseOnLostFocus);
                    }
                    return false;
                }
                if (savedPauseOnLostFocus != null) {
                    boolean restored = savedPauseOnLostFocus.booleanValue();
                    savedPauseOnLostFocus = null;
                    return restored;
                }
                return currentPauseOnLostFocus;
            }

            public synchronized Boolean getSaved() {
                return savedPauseOnLostFocus;
            }

            public synchronized void reset() {
                savedPauseOnLostFocus = null;
            }
        }

        private ScreenLockPolicy() {}

        // 挂机锁定由玩家单独开启。自动视角关闭时，寻路、杂交等不能吞掉鼠标位移。
        public static boolean locksWorldLook(boolean enabled, boolean automaticControl, boolean mining, boolean production) {
            return automaticControl && allowsCameraTurn(enabled, mining, production);
        }

        public static boolean allowsCameraTurn(boolean enabled, boolean mining, boolean production) {
            return enabled && !mining && !production;
        }

        public static boolean isScreenInteractive(boolean quantityOverlayOpen,
                                                  boolean isContainer,
                                                  boolean isServerWindow,
                                                  String className) {
            if (quantityOverlayOpen) return true;
            if (className == null || className.isEmpty()) return false;
            if (!isContainer) return true;
            if (className.startsWith("com.rtsforeman.legacy.building.topdown.")
                    || className.startsWith("codechicken.nei.")
                    || className.endsWith(".LiquidCommanderScreen")
                    || className.equals("net.minecraft.client.gui.inventory.GuiInventory")
                    || className.equals("net.minecraft.client.gui.inventory.GuiContainerCreative")) {
                return true;
            }
            return !isServerWindow;
        }

        /**
         * 对自动化操作服务端容器 GUI 期间按下的物理按键进行分类：
         * Shift+停止键 -> HARD_STOP（紧急硬停止），停止键或 Esc -> PAUSE_OR_TOGGLE（无损暂停/切换），
         * 背包键保护当前容器，其他按键交还当前界面。
         */
        public static BotContainerKeyAction classifyBotContainerKey(int keyCode,
                                                                    int stopKeyCode,
                                                                    int invKeyCode,
                                                                    boolean shiftDown) {
            if (keyCode <= 0) return BotContainerKeyAction.PASS_THROUGH;
            if (stopKeyCode > 0 && keyCode == stopKeyCode) {
                return shiftDown ? BotContainerKeyAction.HARD_STOP : BotContainerKeyAction.PAUSE_OR_TOGGLE;
            }
            // LWJGL KEY_ESCAPE == 1：平稳切换为暂停，避免在点击中途关掉容器而导致当前任务失败！
            if (keyCode == 1) {
                return BotContainerKeyAction.PAUSE_OR_TOGGLE;
            }
            if (invKeyCode > 0 && keyCode == invKeyCode) {
                return BotContainerKeyAction.BLOCK_CONTAINER_CLOSE;
            }
            return BotContainerKeyAction.PASS_THROUGH;
        }

        /**
         * 供 {@code MixinMinecraft.gtnhrts$allowUserInputWhilePathing} 调用的策略：
         * 绝不对 GuiChat、GuiIngameMenu、GuiInventory、NEI GuiRecipe、RTS 界面或任何用户交互式 GUI
         * 强行设置 {@code allowUserInput = true}！
         */
        public static boolean shouldAllowUserInputWhilePathing(boolean navigationActive,
                                                               boolean nativeAllowUserInput,
                                                               String className,
                                                               boolean isUserInteractive) {
            if (nativeAllowUserInput) return true;
            if (!navigationActive) return false;
            if (isUserInteractive) return false;
            if (className == null || className.isEmpty()) return false;
            if (className.equals("net.minecraft.client.gui.GuiChat")
                    || className.equals("net.minecraft.client.gui.GuiSleepMP")
                    || className.equals("net.minecraft.client.gui.GuiIngameMenu")
                    || className.equals("net.minecraft.client.gui.inventory.GuiInventory")
                    || className.equals("net.minecraft.client.gui.inventory.GuiContainerCreative")
                    || className.startsWith("codechicken.nei.")
                    || className.contains("GuiRecipe")
                    || className.startsWith("com.rtsforeman.legacy.building.topdown.")
                    || className.endsWith(".LiquidCommanderScreen")) {
                return false;
            }
            return true;
        }

        /**
         * 供 {@code MixinKeyBinding} 与 {@code MixinGameSettings} 调用的策略：
         * 阻止导航系统模拟的潜行键（Sneak）泄漏到交互式 GUI（NEI/背包）中变成槽位 Shift 点击。
         */
        public static boolean shouldSuppressSyntheticKeyInGui(boolean navigationActive,
                                                              boolean isSneakKey,
                                                              boolean hasOpenScreen,
                                                              boolean isInteractiveGui) {
            if (!navigationActive) return true;
            return isSneakKey && hasOpenScreen && isInteractiveGui;
        }

        public static boolean shouldShowWasdAutoWalkHint(boolean autoWalking,
                                                         boolean hasOpenScreen,
                                                         boolean physicalWasdDown,
                                                         long nowMs,
                                                         long lastHintMs) {
            if (!autoWalking || hasOpenScreen || !physicalWasdDown) return false;
            return lastHintMs <= 0L || (nowMs - lastHintMs) >= WASD_HINT_COOLDOWN_MS;
        }
    }

    public static boolean isScreenInteractive(boolean quantityOverlayOpen,
                                              boolean isContainer,
                                              boolean isServerWindow,
                                              String className) {
        return ScreenLockPolicy.isScreenInteractive(quantityOverlayOpen, isContainer, isServerWindow, className);
    }

    public static boolean isUserInteractiveGui(Minecraft mc, GuiScreen gui) {
        if (StandaloneQuantityPickerOverlay.isOpen()) return true;
        if (gui == null) return false;
        boolean isContainer = gui instanceof net.minecraft.client.gui.inventory.GuiContainer;
        boolean isServerWindow = false;
        if (isContainer) {
            net.minecraft.inventory.Container c = ((net.minecraft.client.gui.inventory.GuiContainer) gui).inventorySlots;
            if (c != null && c.windowId != 0
                    && (mc == null || mc.thePlayer == null || c != mc.thePlayer.inventoryContainer)) {
                if (mc != null && mc.currentScreen == gui && HeadlessContainerHelper.isPlayerOwnedWindow(mc)) {
                    return true;
                }
                isServerWindow = true;
            }
        }
        return isScreenInteractive(false, isContainer, isServerWindow, gui.getClass().getName());
    }

    /** 供 {@code MixinMinecraft} 调用的守卫方法，防止 GuiChat / GuiIngameMenu / GuiInventory / NEI GuiRecipe 泄漏世界输入。 */
    public static boolean shouldAllowUserInputWhilePathing(Minecraft mc, GuiScreen screen) {
        if (screen == null) return true;
        if (screen.allowUserInput) return true;
        if (!NavigationInputBridge.isActive()) return false;
        if (screen instanceof GuiChat
                || screen instanceof GuiIngameMenu
                || screen instanceof net.minecraft.client.gui.inventory.GuiInventory
                || screen instanceof net.minecraft.client.gui.inventory.GuiContainerCreative
                || screen instanceof com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen
                || screen instanceof LiquidCommanderScreen
                || isNeiRecipeHierarchy(screen.getClass())) {
            return false;
        }
        return ScreenLockPolicy.shouldAllowUserInputWhilePathing(
                true, false, screen.getClass().getName(), isUserInteractiveGui(mc, screen));
    }

    private static boolean isNeiRecipeHierarchy(Class<?> cls) {
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            String n = cur.getName();
            if (n.startsWith("codechicken.nei.") || n.endsWith(".GuiRecipe")) {
                return true;
            }
            cur = cur.getSuperclass();
        }
        return false;
    }

    /** 供 {@code MixinKeyBinding} 与 {@code MixinGameSettings} 调用的守卫方法，用于在交互式 GUI 中屏蔽模拟潜行键。 */
    public static boolean shouldAllowNavigationKeyOverride(net.minecraft.client.settings.KeyBinding keyBinding) {
        if (keyBinding == null || !NavigationInputBridge.isActive()) {
            return false;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.gameSettings != null && mc.currentScreen != null) {
            boolean isSneak = (keyBinding == mc.gameSettings.keyBindSneak);
            if (ScreenLockPolicy.shouldSuppressSyntheticKeyInGui(
                    true, isSneak, true, isUserInteractiveGui(mc, mc.currentScreen))) {
                return false;
            }
        }
        return true;
    }

    /**
     * 处理 {@code NeiBridge.keyTyped} 转发的当前按键（
     * 确保 lwjgl3ify / NEI 容器事件循环绝不会因按下 Esc/E 而意外关闭容器）。
     */
    public static boolean handleBotContainerKey(Minecraft mc, int keyCode, boolean shiftDown) {
        int stopCode = RtsKeyHandler.KEY_STOP_ALL.getKeyCode();
        int invCode = (mc != null && mc.gameSettings != null)
                ? mc.gameSettings.keyBindInventory.getKeyCode() : Keyboard.KEY_E;
        ScreenLockPolicy.BotContainerKeyAction action =
                ScreenLockPolicy.classifyBotContainerKey(keyCode, stopCode, invCode, shiftDown);
        if (action == ScreenLockPolicy.BotContainerKeyAction.HARD_STOP) {
            TaskManager.get().stopAll(true);
            MuoniumIslandBridge.publishNotice(
                    RtsI18n.zhEn("一键急停", "Emergency Stop"),
                    RtsI18n.zhEn("全部自动化与建造已强制停止", "All automation and building forcefully stopped"),
                    "err");
            return true;
        }
        if (action == ScreenLockPolicy.BotContainerKeyAction.PAUSE_OR_TOGGLE) {
            TaskManager.get().togglePauseOrStopFromHotkey();
            if (mc != null && !TaskManager.get().isAutoControlActive()) {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
            }
            return true;
        }
        return action == ScreenLockPolicy.BotContainerKeyAction.BLOCK_CONTAINER_CLOSE;
    }

    private void syncMouseHelper(Minecraft mc) {
        if (mc == null) return;
        if (lockedMouseHelper == null) {
            lockedMouseHelper = new LockedMouseHelper();
        }
        if (mc.mouseHelper != lockedMouseHelper) {
            mc.mouseHelper = lockedMouseHelper;
        }
        // GUI 关闭时旧控制器可能已经释放了光标。只在游戏本来拥有焦点时恢复鼠标采样。
        if (!watchLocked && mc.currentScreen == null && mc.inGameHasFocus && mc.theWorld != null
                && TaskManager.get().isAutoControlActive() && !locksWorldLook()
                // 2026-12-25 fix: rtsforeman 的 /rtsforeman view 相机激活时不要抢回鼠标——
                // 否则自动控制（队列/生产）一开，本方法每 tick 都把光标 grab 回屏幕中心。
                && !com.rtsforeman.camera.CameraMode.isActive()
                && org.lwjgl.opengl.Display.isActive() && Mouse.isCreated() && !Mouse.isGrabbed()) {
            lockedMouseHelper.grabMouseCursor();
        }
    }

    private static boolean isPhysicalKeyDown(int keyCode) {
        return keyCode > 0 && Keyboard.isCreated() && keyCode < Keyboard.KEYBOARD_SIZE && Keyboard.isKeyDown(keyCode);
    }

    private static boolean isPhysicalWasdHeld(Minecraft mc) {
        if (mc == null || mc.gameSettings == null || !Keyboard.isCreated()) return false;
        return isPhysicalKeyDown(mc.gameSettings.keyBindForward.getKeyCode())
                || isPhysicalKeyDown(mc.gameSettings.keyBindBack.getKeyCode())
                || isPhysicalKeyDown(mc.gameSettings.keyBindLeft.getKeyCode())
                || isPhysicalKeyDown(mc.gameSettings.keyBindRight.getKeyCode());
    }

    public static boolean manualProductionMovement(Minecraft mc) {
        if (mc.currentScreen != null || !mc.inGameHasFocus || mc.gameSettings == null || watchLocked
                || !TaskManager.get().isProductionControlActive()) return false;
        net.minecraft.client.settings.GameSettings keys = mc.gameSettings;
        return physicalBindingDown(keys.keyBindForward) || physicalBindingDown(keys.keyBindBack)
                || physicalBindingDown(keys.keyBindLeft) || physicalBindingDown(keys.keyBindRight)
                || physicalBindingDown(keys.keyBindJump) || physicalBindingDown(keys.keyBindSneak)
                || physicalBindingDown(keys.keyBindSprint);
    }

    public static boolean physicalBindingDown(net.minecraft.client.settings.KeyBinding binding) {
        if (binding == null) return false;
        int code = binding.getKeyCode();
        if (code >= 0) return code != Keyboard.KEY_NONE && isPhysicalKeyDown(code);
        int button = code + 100;
        return Mouse.isCreated() && button >= 0 && button < Mouse.getButtonCount() && Mouse.isButtonDown(button);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onClientTick(TickEvent.ClientTickEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        syncMouseHelper(mc);
        if (mc == null || event.phase != TickEvent.Phase.START) return;

        // 使 pauseOnLostFocus 与旁观锁定状态保持同步（解锁时自动恢复用户原始设置！）
        if (watchLocked) {
            if (mc.gameSettings != null) {
                mc.gameSettings.pauseOnLostFocus =
                        PAUSE_FOCUS_TRACKER.onToggle(true, mc.gameSettings.pauseOnLostFocus);
            }
            if (mc.currentScreen == null) {
                if (mc.inGameHasFocus) {
                    mc.inGameHasFocus = false;
                }
                if (Mouse.isCreated() && Mouse.isGrabbed()) {
                    Mouse.setGrabbed(false);
                }
            }
            // 检测 Ctrl+Shift+U 物理紧急解锁组合键
            boolean ctrl = Keyboard.isCreated()
                    && (Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL));
            boolean shift = Keyboard.isCreated()
                    && (Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT));
            boolean uDown = Keyboard.isCreated() && Keyboard.isKeyDown(Keyboard.KEY_U);
            boolean chord = ctrl && shift && uDown;
            if (chord && !unlockChordWasDown) {
                setWatchLocked(false);
                unlockChordWasDown = true;
                TaskManager.sendChat(EnumChatFormatting.YELLOW + RtsI18n.zhEn(
                        "[GTNH-RTS] 屏幕视角锁定已解除，现在可以正常移动视角。",
                        "[GTNH-RTS] Camera watch-lock released; mouse look restored."));
                return;
            }
            unlockChordWasDown = chord;

            // 屏幕锁定仅拦截视角转动与世界内点击；
            // 仍允许正常点击和交互 NEI、背包、任务书（BetterQuesting）、其他模组 GUI 以及 RTS 界面！
            if (mc.currentScreen == null) {
                if (Mouse.isCreated()) {
                    while (Mouse.next()) {
                        // 视角锁定时丢弃世界内的原始鼠标移动与点击事件
                    }
                }
            }
        } else {
            unlockChordWasDown = false;
            if (PAUSE_FOCUS_TRACKER.getSaved() != null && mc.gameSettings != null) {
                mc.gameSettings.pauseOnLostFocus =
                        PAUSE_FOCUS_TRACKER.onToggle(false, mc.gameSettings.pauseOnLostFocus);
            }
        }

        boolean autoActive = TaskManager.get().isAutoControlActive();
        if (!autoActive || com.rtsforeman.legacy.features.lootgames.PuzzleController.get().running()) {
            return;
        }

        // 当玩家在自动寻路行走期间按住物理 WASD 键时，按节流频率给出人性化操作提示
        if (mc.currentScreen == null && !TaskManager.get().isProductionControlActive()
                && NavigationEngine.get().isBusy()) {
            long now = System.currentTimeMillis();
            if (ScreenLockPolicy.shouldShowWasdAutoWalkHint(
                    true, false, isPhysicalWasdHeld(mc), now, lastWasdHintMs)) {
                lastWasdHintMs = now;
                String keyLbl = RtsKeyHandler.stopAllKeyLabel();
                String hint = RtsI18n.zhEn(
                        "自动寻路进行中 · 按 [" + keyLbl + "] 暂停接管移动（Shift+" + keyLbl + " 急停）",
                        "Auto-pathing active · Press [" + keyLbl + "] to pause & take control (Shift+" + keyLbl + " hard stop)");
                MuoniumIslandBridge.publishNotice(
                        RtsI18n.zhEn("自动寻路中", "Auto-Pathing"),
                        RtsI18n.zhEn("按 [" + keyLbl + "] 暂停接管移动", "Press [" + keyLbl + "] to pause & take over"),
                        "info");
                com.rtsforeman.legacy.ui.screen.Builder3DHud.GlobalToastBus.postWithMeta(hint, "info", true);
            }
        }

        // 键盘交给原版与 NEI 的事件循环，守卫只在对应的按键回调中处理任务快捷键。
        if (mc.currentScreen != null && !isUserInteractiveGui(mc, mc.currentScreen)) {
            if (Mouse.isCreated()) {
                while (Mouse.next()) {
                    // 吞掉作用在自动化接管的服务端容器上的物理鼠标点击、拖拽与滚轮事件
                }
            }
            return;
        }
    }

    /**
     * 世界内物理鼠标事件：仅在旁观锁定（{@link #watchLocked}）或 {@code locksWorldLook()} 生效时取消；
     * 自动控制激活本身不再吞掉世界内左右键（自动动作走直接 API，不依赖取消 {@code MouseEvent}）。
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onWorldMouse(MouseEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        boolean inWorld = (mc == null || mc.currentScreen == null);
        if (inWorld && (watchLocked || locksWorldLook())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onGuiOpen(GuiOpenEvent event) {
        // 在 watchLocked 模式下保持 pauseOnLostFocus=false，但允许用户打开 NEI / 任务书 / 模组 / 暂停菜单 GUI
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onRawKeyInput(InputEvent.KeyInputEvent event) {
        // 不吞掉键盘事件，以便用户能正常打开背包/NEI/任务书/模组 GUI 并正常打字输入
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onRawMouseInput(InputEvent.MouseInputEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        if (watchLocked && (mc == null || mc.currentScreen == null) && event != null && event.isCancelable()) {
            event.setCanceled(true);
        }
    }
}
