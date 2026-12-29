package com.rtsforeman.legacy.building.topdown.client.controller;


import com.rtsforeman.legacy.building.topdown.BuildingModule;
import com.rtsforeman.legacy.building.topdown.client.compat.RtsClientRemoteMenuCompat;
import com.rtsforeman.legacy.building.topdown.client.diagnostic.RtsClientTraceTracker;
import com.rtsforeman.legacy.building.topdown.client.network.RtsClientPacketGateway;
import com.rtsforeman.legacy.building.topdown.client.record.*;
import com.rtsforeman.legacy.building.topdown.client.screen.quickbuild.BuildShape;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.RtsCraftTerminalScreen;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.RtsHomeScreen;
import com.rtsforeman.legacy.building.topdown.client.screen.ultimine.AreaMineShape;
import com.rtsforeman.legacy.building.topdown.client.service.BuildPlacementService;
import com.rtsforeman.legacy.building.topdown.client.service.MiningOperationService;
import com.rtsforeman.legacy.building.topdown.common.build.BuilderMode;
import com.rtsforeman.legacy.building.topdown.common.persist.RtsClientUiStateStore;
import com.rtsforeman.legacy.building.topdown.common.shape.model.ShapeFillMode;
import com.rtsforeman.legacy.building.topdown.compat.remote.RtsRemoteMenuCompat;
import com.rtsforeman.legacy.building.topdown.network.builder.*;
import com.rtsforeman.legacy.building.topdown.network.camera.S2CRtsCameraAnchorPayload;
import com.rtsforeman.legacy.building.topdown.network.camera.S2CRtsCameraStatePayload;
import com.rtsforeman.legacy.building.topdown.network.craft.S2CRtsCraftFeedbackPayload;
import com.rtsforeman.legacy.building.topdown.network.craft.S2CRtsCraftablesPayload;
import com.rtsforeman.legacy.building.topdown.network.feedback.S2CRtsDamageFeedbackPayload;
import com.rtsforeman.legacy.building.topdown.network.plugin.S2CRtsPluginStatePayload;
import com.rtsforeman.legacy.building.topdown.network.progression.S2CRtsProgressionStatePayload;
import com.rtsforeman.legacy.building.topdown.network.progression.S2CRtsQuestDetectStatusPayload;
import com.rtsforeman.legacy.building.topdown.network.storage.RtsStorageSort;
import com.rtsforeman.legacy.building.topdown.network.storage.S2CRtsRemoteMenuHintPayload;
import com.rtsforeman.legacy.building.topdown.network.storage.S2CRtsStorageDirtyPayload;
import com.rtsforeman.legacy.building.topdown.network.storage.S2CRtsStoragePagePayload;
import com.rtsforeman.legacy.building.topdown.server.workflow.model.RtsWorkflowStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.gui.inventory.GuiCrafting;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerWorkbench;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import com.rtsforeman.legacy.building.topdown.platform.math.EnumFacing;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import com.rtsforeman.legacy.building.topdown.platform.math.MathHelper;
import com.rtsforeman.legacy.building.topdown.platform.math.RayTraceResult;
import com.rtsforeman.legacy.building.topdown.platform.math.Vec3d;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraft.util.ChatComponentText;
import com.rtsforeman.legacy.building.topdown.platform.block.BlockState;
import org.lwjgl.input.Keyboard;

import java.util.List;

final class ClientRtsLifecycleOwner {
    private final ClientRtsController controller;

    ClientRtsLifecycleOwner(ClientRtsController controller) {
        this.controller = controller;
    }

    /**
     * 纯客户端 RTS 镜头切换——在单人游戏与任意多人服务器上行为一致，
     * 无需服务端 RTS 实体或自定义网络包。
     */
    void toggleLocalCamera(boolean startAtPlayerHead) {
        setLocalCameraEnabled(!controller.enabled, startAtPlayerHead);
    }

    void setLocalCameraEnabled(boolean enable, boolean startAtPlayerHead) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            return;
        }
        if (!enable) {
            if (!controller.enabled) return;
            applyServerCameraState(new S2CRtsCameraStatePayload(
                    false, -1, 0.0D, 0.0D, 0.0D,
                    com.rtsforeman.legacy.building.topdown.Config.maxActionRadiusBlocks(),
                    18.0D, 0.0F, 70.0F, false, false));
            return;
        }
        double ax = Math.floor(mc.thePlayer.posX) + 0.5D;
        double ay = mc.thePlayer.posY;
        double az = Math.floor(mc.thePlayer.posZ) + 0.5D;
        double maxRadius = com.rtsforeman.legacy.building.topdown.Config.maxActionRadiusBlocks();
        float yaw = Math.round(mc.thePlayer.rotationYaw / 90.0F) * 90.0F;
        float pitch = 70.0F;
        double heightOffset = startAtPlayerHead ? mc.thePlayer.getEyeHeight() : 18.0D;
        applyServerCameraState(new S2CRtsCameraStatePayload(
                true, -1, ax, ay, az, maxRadius, heightOffset, yaw, pitch, false, startAtPlayerHead));
    }

    void applyServerCameraState(S2CRtsCameraStatePayload payload) {
            Minecraft minecraft = Minecraft.getMinecraft();

            if (payload.enabled()) {
                boolean freshEnable = !controller.enabled;
                if (freshEnable) {
                    RtsClientTraceTracker.reset("RTS_ENABLED");
                }
                controller.enabled = true;
                controller.cameraOrbitService.setServerCameraEntityId(payload.cameraEntityId());
                controller.anchorX = payload.anchorX();
                controller.anchorY = payload.anchorY();
                controller.anchorZ = payload.anchorZ();
                controller.maxRadius = payload.maxRadius();
                controller.homeSelectionMode = payload.homeSelection();
                controller.closeRangeAllowed = payload.closeRangeAllowed();

                if (freshEnable) {
                    controller.cameraOrbitService.capturePreviousView(minecraft);
                    // 清除残留的玩家输入，防止进入 RTS 模式前按下的 WASD 键继续影响移动
                    EntityPlayerSP localPlayer = minecraft.thePlayer;
                    if (localPlayer != null) {
                        localPlayer.movementInput.moveForward = 0.0F;
                        localPlayer.movementInput.moveStrafe = 0.0F;
                        localPlayer.movementInput.jump = false;
                        localPlayer.movementInput.sneak = false;
                        localPlayer.setSprinting(false);
                    }
                    if (minecraft.gameSettings != null && minecraft.gameSettings.keyBindSprint != null) {
                        net.minecraft.client.settings.KeyBinding.setKeyBindState(
                                minecraft.gameSettings.keyBindSprint.getKeyCode(), false);
                    }
                }

                controller.cameraOrbitService.applyRtsView(minecraft);

                if (!(minecraft.currentScreen instanceof BuilderScreen)) {
                    minecraft.displayGuiScreen(new BuilderScreen(controller));
                }

                controller.cameraOrbitService.applyEnabledPose(
                        payload.anchorX(), payload.anchorY(), payload.anchorZ(),
                        payload.heightOffset(), payload.yawDeg(), payload.pitchDeg());
                if (freshEnable) {
                    controller.storageStateManager.clearStorageState();
                    controller.buildPlacementService.clearPlacementSelectionPreserveMode();
                    controller.miningOperationService.clearMiningState();
                    controller.storageStateManager.clearQuickSlotsLocal();
                    controller.storageStateManager.clearGuiBindingsLocal();
                }
                controller.lastFunnelTarget = null;
                controller.funnelTargetCooldownTicks = 0;
                controller.pendingCraftTerminalOpen = false;
                controller.pendingCraftTerminalOpenTicks = 0;
                controller.pendingRemoteMenuOpenTicks = 0;
                controller.screenlessRemoteMenuTicks = 0;
                controller.clearRemoteMenuValidationState();

                controller.cameraOrbitService.setBounds(payload.anchorX(), payload.anchorY(), payload.anchorZ(), payload.maxRadius());
                controller.cameraOrbitService.syncVisualCameraFrame(minecraft,
                        payload.anchorX(), payload.anchorY(), payload.anchorZ(),
                        payload.maxRadius(), true);
                return;
            }

            controller.enabled = false;
            RtsClientTraceTracker.reset("RTS_DISABLED");
            controller.cameraOrbitService.resetServerCameraEntityId();
            controller.cameraOrbitService.setLocalStateReady(false);
            controller.homeSelectionMode = false;
            controller.closeRangeAllowed = false;
            controller.cameraOrbitService.clearState();
            controller.lastFunnelTarget = null;
            controller.funnelTargetCooldownTicks = 0;
            controller.pendingCraftTerminalOpen = false;
            controller.pendingCraftTerminalOpenTicks = 0;
            controller.pendingRemoteMenuOpenTicks = 0;
            controller.screenlessRemoteMenuTicks = 0;
            controller.clearRemoteMenuValidationState();

            controller.cameraOrbitService.endRotateCapture(0.0D, 0.0D);

            controller.buildPlacementService.clearPlacementSelectionPreserveMode();
            controller.miningOperationService.clearMiningRenderState();
            controller.storageStateManager.clearQuickSlotsLocal();
            controller.storageStateManager.clearGuiBindingsLocal();
            controller.storageStateManager.clearStorageScanState();
            controller.storageStateManager.clearStorageViewDirty();

            if (minecraft.currentScreen instanceof BuilderScreen) {
                minecraft.displayGuiScreen(null);
            }

            controller.cameraOrbitService.restorePreviousView(minecraft, minecraft.thePlayer);
        }

    void applyServerCameraAnchor(S2CRtsCameraAnchorPayload payload) {
            if (!controller.enabled) {
                return;
            }
            controller.anchorX = payload.anchorX();
            controller.anchorY = payload.anchorY();
            controller.anchorZ = payload.anchorZ();
            controller.maxRadius = payload.maxRadius();
            controller.cameraOrbitService.setBounds(payload.anchorX(), payload.anchorY(), payload.anchorZ(), payload.maxRadius());
        }

    void preTick() {
            Minecraft minecraft = Minecraft.getMinecraft();
            if (minecraft.thePlayer == null || !controller.enabled) {
                controller.clearRemoteMenuValidationState();
            }
        }

    void tick() {
            Minecraft minecraft = Minecraft.getMinecraft();
            if (!controller.enabled) {
                controller.suppressBuilderScreenRestoreUntilRtsRestart = false;
                return;
            }

            if (minecraft.thePlayer == null || minecraft.theWorld == null) {
                return;
            }
            if (controller.handleDeathScreenHandoff(minecraft)) {
                return;
            }

            if (controller.funnelTargetCooldownTicks > 0) {
                controller.funnelTargetCooldownTicks--;
            }

            boolean autoControlActive = com.rtsforeman.legacy.production.execution.TaskManager.get().isAutoControlActive();
            boolean hasRemoteMenuOpen = !autoControlActive
                    && !com.rtsforeman.legacy.production.execution.HeadlessContainerHelper.hasActiveHeadlessContainer()
                    && minecraft.thePlayer.openContainer != null
                    && minecraft.thePlayer.openContainer.windowId != 0;

            if (hasRemoteMenuOpen
                    && minecraft.currentScreen == null
                    && controller.pendingRemoteMenuOpenTicks <= 0) {
                controller.screenlessRemoteMenuTicks++;
                if (controller.screenlessRemoteMenuTicks == 1) {
                    RtsClientTraceTracker.screenMissing(
                            minecraft.thePlayer.openContainer.windowId,
                            minecraft.thePlayer.openContainer.getClass().getName(),
                            ClientRtsController.SCREENLESS_REMOTE_MENU_RECOVERY_TICKS);
                }
                if (controller.screenlessRemoteMenuTicks >= ClientRtsController.SCREENLESS_REMOTE_MENU_RECOVERY_TICKS) {
                    RtsClientTraceTracker.screenlessRecovery(
                            minecraft.thePlayer.openContainer.windowId,
                            minecraft.thePlayer.openContainer.getClass().getName());
                    RtsClientPacketGateway.sendCloseRemoteMenu();
                    minecraft.thePlayer.closeScreen();
                    controller.clearRemoteMenuValidationState();
                    controller.relaxedRemoteMenu = null;
                    hasRemoteMenuOpen = false;
                    controller.screenlessRemoteMenuTicks = 0;
                }
            } else {
                controller.screenlessRemoteMenuTicks = 0;
            }

            if (controller.pendingCraftTerminalOpen
                    && minecraft.thePlayer.openContainer instanceof ContainerWorkbench
                    && minecraft.thePlayer.openContainer.windowId != 0
                    && !(minecraft.currentScreen instanceof RtsCraftTerminalScreen)) {
                ContainerWorkbench pendingMenu = (ContainerWorkbench) minecraft.thePlayer.openContainer;
                minecraft.displayGuiScreen(new RtsCraftTerminalScreen(pendingMenu, minecraft.thePlayer.inventory,
                        new ChatComponentText("RTS Craft Terminal")));
                controller.pendingCraftTerminalOpen = false;
                controller.pendingCraftTerminalOpenTicks = 0;
            }

            if (minecraft.currentScreen instanceof GuiCrafting
                    && minecraft.thePlayer != null
                    && ((GuiCrafting) minecraft.currentScreen).inventorySlots instanceof ContainerWorkbench
                    && !(minecraft.currentScreen instanceof RtsCraftTerminalScreen)) {
                GuiCrafting craftingScreen = (GuiCrafting) minecraft.currentScreen;
                if (controller.shouldUseRtsCraftTerminalScreen(craftingScreen)) {
                    ContainerWorkbench craftingMenu = (ContainerWorkbench) craftingScreen.inventorySlots;
                    minecraft.displayGuiScreen(new RtsCraftTerminalScreen(craftingMenu, minecraft.thePlayer.inventory,
                            new ChatComponentText("RTS Craft Terminal")));
                    controller.pendingCraftTerminalOpen = false;
                    controller.pendingCraftTerminalOpenTicks = 0;
                }
            }
            if (controller.pendingCraftTerminalOpen) {
                if (controller.pendingCraftTerminalOpenTicks > 0) {
                    controller.pendingCraftTerminalOpenTicks--;
                } else {
                    controller.pendingCraftTerminalOpen = false;
                }
            }

            if (hasRemoteMenuOpen) {
                controller.pendingRemoteMenuOpenTicks = 0;
                try {
                    Container activeRemoteMenu = RtsClientRemoteMenuCompat.install(minecraft, minecraft.thePlayer.openContainer);
                    if (controller.relaxedRemoteMenu != activeRemoteMenu) {
                        RtsClientTraceTracker.menuInstalled(
                                activeRemoteMenu.windowId,
                                activeRemoteMenu.getClass().getName(),
                                minecraft.currentScreen == null
                                        ? "null" : minecraft.currentScreen.getClass().getName());
                        RtsClientRemoteMenuCompat.relaxValidation(activeRemoteMenu);
                        controller.relaxedRemoteMenu = activeRemoteMenu;
                    }
                    if (minecraft.currentScreen instanceof BuilderScreen) {
                        // 首次打开 GUI 构造期间可能出现短暂的空界面交接窗口。一旦真实容器菜单
                        // 创建完成，即由其接管界面，不再强行保持 BuilderScreen 处于活动状态。
                        RtsClientTraceTracker.builderHandoff(
                                activeRemoteMenu.windowId,
                                activeRemoteMenu.getClass().getName());
                        minecraft.displayGuiScreen(null);
                    }
                } catch (Throwable throwable) {
                    controller.handleRemoteMenuOpenFailure(minecraft, throwable);
                    hasRemoteMenuOpen = false;
                }
            } else if (controller.pendingRemoteMenuOpenTicks > 0) {
                controller.pendingRemoteMenuOpenTicks--;
                if (controller.pendingRemoteMenuOpenTicks == 0) {
                    RtsClientTraceTracker.hintTimeout(
                            minecraft.thePlayer.openContainer == null
                                    ? "null" : minecraft.thePlayer.openContainer.getClass().getName(),
                            minecraft.currentScreen == null
                                    ? "null" : minecraft.currentScreen.getClass().getName());
                }
            } else {
                if (controller.relaxedRemoteMenu != null) {
                    RtsClientTraceTracker.menuClosed(
                            controller.relaxedRemoteMenu.windowId,
                            controller.relaxedRemoteMenu.getClass().getName(),
                            minecraft.currentScreen == null
                                    ? "null" : minecraft.currentScreen.getClass().getName());
                }
                controller.clearRemoteMenuValidationState();
                controller.relaxedRemoteMenu = null;
            }

            boolean hasAnyOpenContainer = minecraft.thePlayer.openContainer != null
                    && minecraft.thePlayer.openContainer.windowId != 0;
            if (minecraft.currentScreen == null
                    && !controller.suppressBuilderScreenRestoreUntilRtsRestart
                    && !hasRemoteMenuOpen
                    && !hasAnyOpenContainer
                    && controller.pendingRemoteMenuOpenTicks <= 0) {
                minecraft.displayGuiScreen(new BuilderScreen(controller));
            }

            controller.cameraOrbitService.tick(minecraft, controller.anchorX, controller.anchorY, controller.anchorZ, controller.maxRadius);
            boolean storageViewVisible = minecraft.currentScreen instanceof BuilderScreen
                    && ((BuilderScreen) minecraft.currentScreen).isStorageViewVisible();
            controller.storageStateManager.tickStorageAutoRefresh(storageViewVisible);

            // RTS 模式下不要覆盖 player.input，以便玩家实体仍能
            // 正常响应击退与物理效果。
            // BuilderScreen 会拦截输入事件从而阻止 KeyMapping 更新，但由于
            // ServerPlayer 的 input 始终为 null，实体自身的物理效果（击退、重力）
            // 不受影响。
            // 在 RTS 模式下阻止键盘直接控制玩家实体
            // （包括跳跃与潜行）。
            // 1.12 的 isCurrentViewEntity() 由 LocalPlayerMixin 在 RTS 模式下返回 true，
            // 因此 Minecraft 原生同步机制会自动处理位置与朝向数据包。
            EntityPlayerSP localPlayer = minecraft.thePlayer;
            if (localPlayer != null && !autoControlActive) {
                localPlayer.movementInput.jump = false;
                localPlayer.movementInput.sneak = false;
                localPlayer.movementInput.moveForward = 0.0F;
                localPlayer.movementInput.moveStrafe = 0.0F;

                // RTS 飞行垂直控制：当玩家在 RTS 模式下处于飞行状态时，
                // Ctrl+Space = 上升，Shift = 下降（直接查询底层键盘按键状态）
                if (localPlayer.capabilities.isFlying) {
                    boolean ctrlHeld = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL)
                            || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
                    boolean spaceHeld = Keyboard.isKeyDown(Keyboard.KEY_SPACE);
                    boolean shiftHeld = Keyboard.isKeyDown(Keyboard.KEY_LSHIFT)
                            || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT);

                    if (ctrlHeld && spaceHeld) {
                        double upSpeed = localPlayer.capabilities.getFlySpeed() * 3.0;
                        localPlayer.motionY = upSpeed;
                    } else if (ctrlHeld && shiftHeld) {
                        double downSpeed = localPlayer.capabilities.getFlySpeed() * 3.0;
                        localPlayer.motionY = -downSpeed;
                    }
                }
            }

        }

    boolean handleDeathScreenHandoff(Minecraft minecraft) {
            boolean dead = minecraft.thePlayer == null || !minecraft.thePlayer.isEntityAlive() || minecraft.thePlayer.isDead;
            if (!dead) {
                return false;
            }

            controller.suppressBuilderScreenRestoreUntilRtsRestart = true;
            controller.homeSelectionMode = false;
            controller.pendingCraftTerminalOpen = false;
            controller.pendingCraftTerminalOpenTicks = 0;
            controller.pendingRemoteMenuOpenTicks = 0;
            controller.screenlessRemoteMenuTicks = 0;
            controller.miningOperationService.clearMiningRenderState();
            controller.clearRemoteMenuValidationState();

            if (minecraft.currentScreen instanceof BuilderScreen
                    || minecraft.currentScreen instanceof RtsHomeScreen
                    || minecraft.currentScreen instanceof RtsCraftTerminalScreen) {
                minecraft.displayGuiScreen(null);
            }

            controller.cameraOrbitService.restorePreviousView(minecraft, minecraft.thePlayer);

            controller.enabled = false;
            RtsClientTraceTracker.reset("PLAYER_DEAD");
            controller.closeRangeAllowed = false;
            controller.cameraOrbitService.clearStateOnDeath();
            controller.cameraOrbitService.resetServerCameraEntityId();
            RtsClientPacketGateway.sendToggleCamera(false);
            return true;
        }

    void queuePanDrag(double dragX, double dragY) {
            controller.cameraOrbitService.queuePanDrag(dragX, dragY);
        }

    void queueRotateDrag(double dragX, double dragY) {
            controller.cameraOrbitService.queueRotateDrag(dragX, dragY);
        }

    void queueScroll(double scrollY) {
            controller.cameraOrbitService.queueScroll(scrollY);
        }

    void queueRotateQuarter(int direction) {
            controller.cameraOrbitService.queueRotateQuarter(direction);
        }

    void updateFunnelTarget(BlockPos target) {
            if (!controller.storageStateManager.isFunnelEnabled() || target == null) {
                return;
            }
            if (controller.funnelTargetCooldownTicks > 0) {
                return;
            }
            if (controller.lastFunnelTarget != null && controller.lastFunnelTarget.equals(target)) {
                return;
            }
            controller.lastFunnelTarget = new BlockPos(target);
            controller.funnelTargetCooldownTicks = 2;
            RtsClientPacketGateway.sendFunnelTarget(controller.lastFunnelTarget);
        }

}
