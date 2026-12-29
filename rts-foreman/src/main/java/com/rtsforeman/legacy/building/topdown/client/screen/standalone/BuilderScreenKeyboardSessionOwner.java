package com.rtsforeman.legacy.building.topdown.client.screen.standalone;


import com.rtsforeman.legacy.building.topdown.client.bootstrap.ClientKeyMappings;
import com.rtsforeman.legacy.building.topdown.client.screen.blueprint.*;
import com.rtsforeman.legacy.building.topdown.client.screen.layout.BottomPanelLayoutTypes;
import com.rtsforeman.legacy.building.topdown.common.build.BuilderMode;
import org.lwjgl.input.Keyboard;
import net.minecraft.client.settings.KeyBinding;


import static com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreenConstants.*;

/**
 * BuilderScreen 的KeyboardSessionOwner职责所有者。
 *
 * <p>它只处理这一类完整职责，不拥有 Screen 生命周期，也不复制面板状态。</p>
 */
final class BuilderScreenKeyboardSessionOwner {
    private final BuilderScreen screen;

    BuilderScreenKeyboardSessionOwner(BuilderScreen screen) {
        this.screen = screen;
    }

    /** 处理漏斗热键与镜头垂直升降按键的松开事件。 */
        public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
            if (screen.placementStateWheel.isOpen()) {
                return true;
            }
            if (keyCode == Keyboard.KEY_LMENU || keyCode == Keyboard.KEY_RMENU) {
                screen.modeWheel.close();
                screen.modeWheelAltWasDown = screen.isAltDown();
                return true;
            }
            if (matches(ClientKeyMappings.QUICK_FUNNEL, keyCode) && screen.funnelHotkeyHeld) {
                screen.funnelHotkeyHeld = false;
                screen.deactivateFunnelHotkey();
                return true;
            }
            if (screen.cameraInput.isLeftMiningActive()
                    && screen.cameraInput.isKeyboardMining()
                    && matches(ClientKeyMappings.ACTION_BREAK, keyCode)) {
                screen.cameraInput.stopActiveMining();
                return true;
            }
            if (screen.cameraInput.updateCameraVerticalHeldState(keyCode, scanCode, false)) {
                return true;
            }
            return screen.forwardUnhandledKeyReleased(keyCode, scanCode, modifiers);
        }

    void handleRtsFlightToggle() {
            if (screen.getMinecraft() == null || screen.getMinecraft().thePlayer == null) return;
            if (!screen.getMinecraft().thePlayer.capabilities.allowFlying) return;

            boolean wasFlying = screen.getMinecraft().thePlayer.capabilities.isFlying;
            screen.getMinecraft().thePlayer.capabilities.isFlying = !wasFlying;

            // 在地面上开启飞行时，额外施加一次跳跃冲量使其离地起飞。
            // 若玩家始终贴地，原版 MC 不会真正进入飞行状态。
            if (!wasFlying && screen.getMinecraft().thePlayer.onGround) {
                screen.getMinecraft().thePlayer.jump();
            }

            screen.getMinecraft().thePlayer.sendPlayerAbilities();
        }

    boolean handleModeKeyPressed(int keyCode, int scanCode) {
            boolean modeKey = matches(ClientKeyMappings.MODE_INTERACT, keyCode)
                    || matches(ClientKeyMappings.MODE_ROTATE, keyCode);
            if (screen.isBlueprintPlacementModeLocked() && modeKey) {
                screen.enforceBlueprintPlacementModeLock();
                return true;
            }
            if (matches(ClientKeyMappings.MODE_INTERACT, keyCode)) {
                return screen.switchToModeFromKey(BuilderMode.INTERACT, false);
            }
            if (matches(ClientKeyMappings.MODE_ROTATE, keyCode)) {
                return screen.switchToModeFromKey(BuilderMode.ROTATE, false);
            }
            return false;
        }

    boolean switchToModeFromKey(BuilderMode mode, boolean funnelEnabled) {
            if (mode == null || (screen.controller.getMode() == mode && screen.controller.isFunnelEnabled() == funnelEnabled)) {
                return false;
            }
            screen.cameraInput.stopActiveMining();
            screen.shapeController.clearShapeBuildSession();
            screen.controller.setMode(mode);
            screen.controller.setFunnelEnabled(funnelEnabled);
            screen.funnelHotkeyHeld = false;
            screen.funnelHotkeyTemporaryMode = false;
            screen.funnelMouseHoldButton = -1;
            screen.rotationHandles.clear();
            screen.closePlacementStateWheel();
            return true;
        }

    /** 处理字符输入事件，依次路由至数量输入弹窗、蓝图命名弹窗、搜索框及连锁上限输入框。 */
        public boolean charTyped(char codePoint, int modifiers) {
            if (screen.floatingWindowLayer.charTyped(codePoint, modifiers)) {
                return true;
            }
            if (screen.isBlueprintSearchFocused() && screen.unifiedDock.charTyped(codePoint)) {
                return true;
            }
            if (screen.searchBox != null && screen.searchBox.isFocused()) {
                if (screen.searchBox.textboxKeyTyped(codePoint, 0)) {
                    screen.bottomPanel.handleStorageSearchChanged(screen.searchBox.getText());
                }
                return true;
            }
            if (screen.craftSearchBox != null && screen.craftSearchBox.isFocused()) {
                screen.craftSearchBox.textboxKeyTyped(codePoint, 0);
                return true;
            }
            return screen.forwardUnhandledCharTyped(codePoint, modifiers);
        }

    private static boolean matches(KeyBinding binding, int keyCode) {
        return binding != null && binding.getKeyCode() == keyCode;
    }
}
