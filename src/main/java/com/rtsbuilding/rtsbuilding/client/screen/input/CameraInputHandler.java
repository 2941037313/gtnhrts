package com.rtsbuilding.rtsbuilding.client.screen.input;

import com.rtsbuilding.rtsbuilding.client.bootstrap.ClientKeyMappings;
import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import com.rtsbuilding.rtsbuilding.client.screen.blueprint.BlueprintPanel;
import com.rtsbuilding.rtsbuilding.client.screen.interaction.InteractionTypes;
import com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen;
import com.rtsbuilding.rtsbuilding.client.screen.ultimine.UltimineUiAdapter;
import com.rtsbuilding.rtsbuilding.client.service.MiningOperationService;
import com.rtsbuilding.rtsbuilding.common.build.BuilderMode;
import net.minecraft.client.Minecraft;
import com.rtsbuilding.rtsbuilding.platform.block.BlockState;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import com.rtsbuilding.rtsbuilding.platform.math.BlockPos;
import com.rtsbuilding.rtsbuilding.platform.math.RayTraceResult;
import org.lwjgl.input.Keyboard;

import java.util.Collections;
import java.util.List;

import static com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreenConstants.MIDDLE_CLICK_DRAG_THRESHOLD;
import static com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreenConstants.RIGHT_CLICK_DRAG_THRESHOLD;

/**
 * Handles RTS camera and input interaction state management.
 * <p>
 * Manages mouse dragging (right-click rotation, middle-click pan),
 * mining actions, keyboard camera control, and keyboard pan-drag states.
 * All state is used in BuilderScreen event methods; this class stores and
 * manages these states and provides helper methods for input detection
 * and action execution.
 * <p>
 * Default mouse bindings:
 * <ul>
 *   <li>Right-click drag -> camera rotation</li>
 *   <li>Middle-click drag -> camera pan (movement)</li>
 *   <li>Middle-click without drag -> pick block for placement</li>
 * </ul>
 */
public final class CameraInputHandler {
    private BuilderScreen screen;
    private ClientRtsController controller;

    // ======================== Mouse/Camera state ========================

    /** Whether right-click drag is active */
    private boolean rightPressActive = false;
    /** Mouse button that triggered right-click drag */
    private int rightPressButton = -1;
    /** Whether current right press can trigger primary action */
    private boolean rightPressCanPrimary = false;
    /** Whether pan drag has occurred (distinguishes click vs drag) */
    private boolean rightDragRotated = false;
    /** Accumulated right-click drag distance */
    private double rightDragDistance = 0.0D;
    /** 本次右键按下的起点；点击/拖动必须按总位移判断，不能累加鼠标抖动。 */
    private double rightPressStartX = Double.NaN;
    private double rightPressStartY = Double.NaN;
    /** 跨过拖动阈值前暂存的水平位移，避免微拖既转镜头又触发点击。 */
    private double pendingRightDragX = 0.0D;
    /** 跨过拖动阈值前暂存的垂直位移。 */
    private double pendingRightDragY = 0.0D;

    /** Whether middle-click drag is active */
    private boolean middlePressActive = false;
    /** Mouse button that triggered middle-click drag */
    private int middlePressButton = -1;
    /** Whether current middle press can pan */
    private boolean middlePressCanPan = false;
    /** Whether current middle press can pick blocks */
    private boolean middlePressCanPick = false;
    /** Accumulated middle-click drag distance */
    private double middleDragDistance = 0.0D;

    /** Keyboard pan-drag - last mouse X (for delta calculation) */
    private double keyboardPanLastMouseX = Double.NaN;
    /** Keyboard pan-drag - last mouse Y */
    private double keyboardPanLastMouseY = Double.NaN;

    /** Whether left-click mining is active */
    private boolean leftMiningActive = false;
    /** Mouse button that activated mining (-1 for keyboard-triggered) */
    private int activeMiningMouseButton = -1;
    /** Whether mining was triggered by keyboard */
    private boolean activeMiningKeyboard = false;

    /** Camera up action held state */
    private boolean cameraUpActionHeld = false;
    /** Camera down action held state */
    private boolean cameraDownActionHeld = false;

    public void init(BuilderScreen screen, ClientRtsController controller) {
        this.screen = screen;
        this.controller = controller;
    }

    // ======================== 静态输入辅助方法 ========================

    public static boolean isPrimaryActionMouse(int button) {
        return matchesMouse(ClientKeyMappings.ACTION_PRIMARY, button);
    }

    public static boolean isBreakActionMouse(int button) {
        return matchesMouse(ClientKeyMappings.ACTION_BREAK, button);
    }

    public static boolean isRotateDragActionMouse(int button) {
        // Right-click-hold / mouse-button camera rotation has been completely removed.
        // Camera rotation is exclusively Hold Ctrl + Mouse Move.
        return false;
    }

    public static boolean isPanDragActionMouse(int button) {
        return matchesMouse(ClientKeyMappings.CAMERA_PAN_DRAG, button);
    }

    public static boolean isKeyboardPanDragActionHeld() {
        int keyCode = ClientKeyMappings.CAMERA_PAN_DRAG.getKeyCode();
        return keyCode >= 0 && Keyboard.isKeyDown(keyCode);
    }

    public static boolean isPickBlockActionMouse(int button) {
        return matchesMouse(ClientKeyMappings.PICK_BLOCK, button);
    }

    public static boolean canStartBreakActionOnMouse(int button) {
        return !isPrimaryActionMouse(button)
                && !isRotateDragActionMouse(button)
                && !isPanDragActionMouse(button)
                && !isPickBlockActionMouse(button);
    }

    // ======================== 镜头/输入状态查询 ========================

    public boolean isCameraUpActionHeld() {
        return this.cameraUpActionHeld || isKeyboardDown(ClientKeyMappings.CAMERA_UP);
    }

    public boolean isCameraDownActionHeld() {
        return this.cameraDownActionHeld || isKeyboardDown(ClientKeyMappings.CAMERA_DOWN);
    }

    public boolean isLeftMiningActive() {
        return this.leftMiningActive;
    }

    public boolean isRightPressActive() {
        return this.rightPressActive;
    }

    public int getRightPressButton() {
        return this.rightPressButton;
    }

    public boolean isRightPressCanPrimary() {
        return this.rightPressCanPrimary;
    }

    public boolean isRightDragRotated() {
        return this.rightDragRotated;
    }

    public boolean isMiddlePressActive() {
        return this.middlePressActive;
    }

    public int getMiddlePressButton() {
        return this.middlePressButton;
    }

    public boolean isMiddlePressCanPick() {
        return this.middlePressCanPick;
    }

    public double getMiddleDragDistance() {
        return this.middleDragDistance;
    }

    // ======================== 右键拖拽状态管理 ========================

    /**
     * 取消尚未结束的鼠标点击/拖动判定。
     *
     * <p>模式轮盘等模态界面接管鼠标时必须调用本方法，避免打开轮盘前按下的
     * 右键在轮盘关闭后又被解释成一次世界交互或旋转操作。</p>
     */
    public void cancelPointerGestures() {
        this.rightPressActive = false;
        this.rightPressButton = -1;
        this.rightPressCanPrimary = false;
        this.rightDragRotated = false;
        this.rightDragDistance = 0.0D;
        this.rightPressStartX = Double.NaN;
        this.rightPressStartY = Double.NaN;
        this.pendingRightDragX = 0.0D;
        this.pendingRightDragY = 0.0D;
        this.middlePressActive = false;
        this.middlePressButton = -1;
        this.middlePressCanPan = false;
        this.middlePressCanPick = false;
        this.middleDragDistance = 0.0D;
    }

    public void beginRightPress(double mouseX, double mouseY, int button, boolean primaryMouse) {
        this.rightPressActive = true;
        this.rightPressButton = button;
        this.rightPressCanPrimary = primaryMouse;
        this.rightDragRotated = false;
        this.rightDragDistance = 0.0D;
        this.rightPressStartX = mouseX;
        this.rightPressStartY = mouseY;
        this.pendingRightDragX = 0.0D;
        this.pendingRightDragY = 0.0D;
    }

    public boolean isRightDragActive(int button) {
        return this.rightPressActive && button == this.rightPressButton;
    }

    /**
     * Handles pan drag if the pressed button is bound to pan.
     * Right-click-hold camera rotation has been completely removed so right-click
     * stays crisp for primary actions (placing projections / interacting).
     */
    public boolean handleRightDrag(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (this.rightPressActive
                && button == this.rightPressButton
                && screen.isWorldArea(mouseX, mouseY)
                && !isAltDown()) {
            // Only pan-bound buttons can enter drag mode; right-click never rotates or cancels clicks.
            if (!CameraInputHandler.isPanDragActionMouse(button)) {
                return false;
            }
            this.rightDragDistance = PointerGestureClassifier.distanceFromPress(
                    this.rightPressStartX, this.rightPressStartY, mouseX, mouseY);
            this.pendingRightDragX += dragX;
            this.pendingRightDragY += dragY;
            if (!PointerGestureClassifier.isIntentionalDrag(
                    this.rightPressStartX, this.rightPressStartY,
                    mouseX, mouseY, RIGHT_CLICK_DRAG_THRESHOLD)) {
                return true;
            }
            this.rightDragRotated = true;
            this.controller.queuePanDrag(this.pendingRightDragX, this.pendingRightDragY);
            this.pendingRightDragX = 0.0D;
            this.pendingRightDragY = 0.0D;
            return true;
        }
        return false;
    }

    /**
     * Ends right/middle-click press.
     * <ul>
     *   <li>If pan occurred during drag, returns false (no primary action).</li>
     *   <li>If middle-click (pick block) without drag, triggers {@link #tryPickHoveredBlockForPlacement()}.</li>
     *   <li>Otherwise returns true iff a primary action should be triggered at the release position.</li>
     * </ul>
     */
    public boolean endRightPress(double mouseX, double mouseY, int button) {
        if (!this.rightPressActive || button != this.rightPressButton) {
            return false;
        }
        boolean canPrimary = this.rightPressCanPrimary;
        this.rightPressActive = false;
        this.rightPressButton = -1;
        this.rightPressCanPrimary = false;
        this.rightPressStartX = Double.NaN;
        this.rightPressStartY = Double.NaN;
        this.pendingRightDragX = 0.0D;
        this.pendingRightDragY = 0.0D;
        if (this.rightDragRotated) {
            this.rightDragRotated = false;
            this.rightDragDistance = 0.0D;
            return false;
        }
        // Middle-click without drag → try pick block for placement (no primary action)
        if (CameraInputHandler.isPickBlockActionMouse(button) && screen.isWorldArea(mouseX, mouseY)) {
            this.rightDragDistance = 0.0D;
            tryPickHoveredBlockForPlacement();
            return false;
        }
        if (!screen.isWorldArea(mouseX, mouseY) || !canPrimary) {
            this.rightDragDistance = 0.0D;
            return false;
        }
        this.rightDragDistance = 0.0D;
        return true;
    }

    // ======================== 中键拖拽状态管理 ========================

    public void beginMiddlePress(boolean worldArea, int button, boolean panMouse, boolean pickMouse) {
        this.middlePressActive = worldArea;
        this.middlePressButton = button;
        this.middlePressCanPan = panMouse;
        this.middlePressCanPick = pickMouse;
        this.middleDragDistance = 0.0D;
    }

    public boolean handleMiddleDrag(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (this.middlePressActive
                && button == this.middlePressButton
                && this.middlePressCanPan
                && screen.isWorldArea(mouseX, mouseY)) {
            this.middleDragDistance += Math.abs(dragX) + Math.abs(dragY);
            this.controller.queuePanDrag(dragX, dragY);
            return true;
        }
        return false;
    }

    /**
     * 结束中键拖拽，返回 true 表示事件已处理。
     * 如果中键按下时未发生拖拽且可拾取，则触发 tryPickHoveredBlockForPlacement。
     */
    public boolean endMiddlePress(double mouseX, double mouseY, int button) {
        if (this.middlePressActive && button == this.middlePressButton) {
            if (this.middlePressCanPick
                    && this.middleDragDistance <= MIDDLE_CLICK_DRAG_THRESHOLD
                    && screen.isWorldArea(mouseX, mouseY)) {
                tryPickHoveredBlockForPlacement();
            }
            this.middlePressActive = false;
            this.middlePressButton = -1;
            this.middlePressCanPan = false;
            this.middlePressCanPick = false;
            this.middleDragDistance = 0.0D;
            return true;
        }
        return false;
    }

    // ======================== 键盘拖拽平移 ========================

    public boolean canUseKeyboardPanDrag(double mouseX, double mouseY) {
        return isKeyboardPanDragActionHeld()
                && screen.isWorldArea(mouseX, mouseY)
                && !screen.isMouseOverFloatingWindow(mouseX, mouseY)
                && !screen.isSearchFocused();
    }

    public void updateKeyboardPanDrag(double mouseX, double mouseY) {
        if (canUseKeyboardPanDrag(mouseX, mouseY)) {
            if (!Double.isNaN(this.keyboardPanLastMouseX) && !Double.isNaN(this.keyboardPanLastMouseY)) {
                double dragX = mouseX - this.keyboardPanLastMouseX;
                double dragY = mouseY - this.keyboardPanLastMouseY;
                if (Math.abs(dragX) > 0.0D || Math.abs(dragY) > 0.0D) {
                    this.controller.queuePanDrag(dragX, dragY);
                }
            }
            this.keyboardPanLastMouseX = mouseX;
            this.keyboardPanLastMouseY = mouseY;
        } else {
            this.keyboardPanLastMouseX = Double.NaN;
            this.keyboardPanLastMouseY = Double.NaN;
        }
    }

    public boolean handleKeyboardPanDragAt(double mouseX, double mouseY, double dragX, double dragY) {
        if (canUseKeyboardPanDrag(mouseX, mouseY)) {
            this.controller.queuePanDrag(dragX, dragY);
            this.keyboardPanLastMouseX = mouseX;
            this.keyboardPanLastMouseY = mouseY;
            return true;
        }
        return false;
    }

    // ======================== 镜头垂直方向 ========================

    public boolean updateCameraVerticalHeldState(int keyCode, int scanCode, boolean down) {
        boolean handled = false;
        if (ClientKeyMappings.CAMERA_UP.getKeyCode() == keyCode) {
            this.cameraUpActionHeld = down;
            handled = true;
        }
        if (ClientKeyMappings.CAMERA_DOWN.getKeyCode() == keyCode) {
            this.cameraDownActionHeld = down;
            handled = true;
        }
        return handled;
    }

    public void resetCameraVerticalHeld() {
        this.cameraUpActionHeld = false;
        this.cameraDownActionHeld = false;
    }

    // ======================== 挖矿动作 ========================

    public boolean startMiningAt(double mouseX, double mouseY, int mouseButton, boolean keyboard) {
        if (screen.getPendingGuiBindSlot() >= 0
                || BlueprintPanel.isCaptureModeActive()
                || !screen.isWorldArea(mouseX, mouseY)) {
            return false;
        }
        // Refactored A5 QuickBuild Destroy Mode: area-select to batch-remove Ghost Projections (zero server mining packets!)
        if (screen.isQuickBuildRangeDestroyMode()) {
            if (!screen.isQuickBuildRangeDestroyChainMode()) {
                return screen.handleQuickBuildRangeDestroyClick(mouseX, mouseY);
            }
            // Chain mode on a GhostProjection removes all connected identical GhostProjections!
            com.rtsbuilding.rtsbuilding.platform.math.Vec3d origin = screen.currentRayOrigin();
            com.rtsbuilding.rtsbuilding.platform.math.Vec3d dir = screen.computeCursorRayDirection();
            if (origin != null && dir != null) {
                com.gtnhrts.projection.GhostProjection hitProj =
                        com.gtnhrts.projection.ProjectionManager.get().raycastProjection(
                                origin.x, origin.y, origin.z, dir.x, dir.y, dir.z, 192.0D);
                if (hitProj != null) {
                    java.util.List<com.gtnhrts.baritone.api.BlockPos3> connected =
                            collectConnectedProjections(hitProj, Math.max(1, screen.getUltimineLimit()));
                    com.gtnhrts.projection.ProjectionManager.get().removeProjectionsIn(connected, true);
                    return true;
                }
            }
            return false;
        }
        // Normal mode: left-clicking an active Ghost Projection removes it cleanly (unless in ROTATE mode)
        if (this.controller.getMode() != BuilderMode.ROTATE) {
            com.rtsbuilding.rtsbuilding.platform.math.Vec3d origin = screen.currentRayOrigin();
            com.rtsbuilding.rtsbuilding.platform.math.Vec3d dir = screen.computeCursorRayDirection();
            if (origin != null && dir != null) {
                com.gtnhrts.projection.GhostProjection hitProj =
                        com.gtnhrts.projection.ProjectionManager.get().raycastProjection(
                                origin.x, origin.y, origin.z, dir.x, dir.y, dir.z, 192.0D);
                if (hitProj != null) {
                    com.gtnhrts.projection.ProjectionManager.get().removeProjection(hitProj.pos);
                    com.gtnhrts.projection.ProjectionManager.postHudToast(
                            com.gtnhrts.client.RtsI18n.trf(
                                    "chat.gtnhrts.projection.removed",
                                    "[GTNH-RTS] Removed projection: %s @(%d, %d, %d)",
                                    hitProj.itemKey.displayName,
                                    hitProj.pos.x, hitProj.pos.y, hitProj.pos.z));
                    return true;
                }
            }
        }
        return false;
    }

    private static java.util.List<com.gtnhrts.baritone.api.BlockPos3> collectConnectedProjections(
            com.gtnhrts.projection.GhostProjection seed, int limit) {
        java.util.List<com.gtnhrts.baritone.api.BlockPos3> out = new java.util.ArrayList<>();
        java.util.Set<com.gtnhrts.baritone.api.BlockPos3> visited = new java.util.HashSet<>();
        java.util.ArrayDeque<com.gtnhrts.baritone.api.BlockPos3> q = new java.util.ArrayDeque<>();
        visited.add(seed.pos);
        q.add(seed.pos);
        int[][] dirs = {{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
        while (!q.isEmpty() && out.size() < limit) {
            com.gtnhrts.baritone.api.BlockPos3 cur = q.poll();
            out.add(cur);
            for (int[] d : dirs) {
                com.gtnhrts.baritone.api.BlockPos3 nb = new com.gtnhrts.baritone.api.BlockPos3(
                        cur.x + d[0], cur.y + d[1], cur.z + d[2]);
                if (!visited.add(nb)) continue;
                com.gtnhrts.projection.GhostProjection p = com.gtnhrts.projection.ProjectionManager.get().getProjection(nb);
                if (p != null && p.itemKey.matches(seed.itemKey)) {
                    q.add(nb);
                }
            }
        }
        return out;
    }

    public void stopActiveMining() {
        if (!this.leftMiningActive && this.activeMiningMouseButton < 0 && !this.activeMiningKeyboard) {
            return;
        }
        this.leftMiningActive = false;
        this.activeMiningMouseButton = -1;
        this.activeMiningKeyboard = false;
        this.controller.abortMining(screen.getSelectedToolSlot());
    }

    public boolean isKeyboardMining() {
        return this.activeMiningKeyboard;
    }

    public int getActiveMiningMouseButton() {
        return this.activeMiningMouseButton;
    }

    // ======================== 鼠标拾取方块到物品栏 ========================

    public boolean tryPickHoveredBlockForPlacement() {
        Minecraft mc = screen.getMinecraft();
        if (mc == null || mc.theWorld == null) {
            return false;
        }
        RayTraceResult hit = screen.pickBlockHit();
        if (hit == null || hit.typeOfHit != RayTraceResult.Type.BLOCK) {
            return false;
        }
        BlockState state = BlockState.fromWorld(mc.theWorld, hit.getBlockPos());
        Item item = Item.getItemFromBlock(state.getBlock());
        if (item == null) {
            return false;
        }
        ResourceLocation itemId = com.rtsbuilding.rtsbuilding.platform.registry.RtsRegistries.ITEMS.getNameForObject(item);
        if (itemId == null) {
            return false;
        }
        ItemStack preview = new ItemStack(item);
        if (com.rtsbuilding.rtsbuilding.platform.storage.StackCompat.isEmpty(preview)) {
            return false;
        }
        screen.clearShapeBuildSession();
        if (mc.thePlayer != null) {
            final net.minecraft.entity.player.InventoryPlayer inventory = mc.thePlayer.inventory;
            RtsPickBlockPlacementSelector.Selection selection = RtsPickBlockPlacementSelector.resolve(
                    inventory.mainInventory.length,
                    slot -> {
                        ItemStack candidate = inventory.mainInventory[slot];
                        return !com.rtsbuilding.rtsbuilding.platform.storage.StackCompat.isEmpty(candidate) && candidate.getItem() == preview.getItem();
                    });
            if (selection.route() == RtsPickBlockPlacementSelector.Route.HOTBAR) {
                inventory.currentItem = selection.slot();
                this.controller.clearPlacementSelectionPreserveMode();
                this.controller.copyPlacementState(state);
                this.controller.setMode(BuilderMode.INTERACT);
                return true;
            }
            if (selection.route() == RtsPickBlockPlacementSelector.Route.MAIN_INVENTORY
                    && mc.playerController != null) {
                // 1.7.10 没有 pickItem API；使用原版窗口的“与快捷栏槽位交换”协议，避免客户端背包失同步。
                mc.playerController.windowClick(
                        mc.thePlayer.inventoryContainer.windowId,
                        selection.slot(), inventory.currentItem, 2, mc.thePlayer);
                this.controller.clearPlacementSelectionPreserveMode();
                this.controller.copyPlacementState(state);
                this.controller.setMode(BuilderMode.INTERACT);
                return true;
            }
        }
        this.controller.selectItemForPlacement(itemId.toString(), preview.getDisplayName(), preview);
        this.controller.copyPlacementState(state);
        return true;
    }

    // ======================== 输入灵敏度 ========================

    // ======================== Modifier 查询 ========================

    private static boolean isAltDown() {
        return Keyboard.isKeyDown(Keyboard.KEY_LMENU) || Keyboard.isKeyDown(Keyboard.KEY_RMENU);
    }

    private static boolean matchesMouse(KeyBinding binding, int button) {
        return binding != null && binding.getKeyCode() == button - 100;
    }

    private static boolean isKeyboardDown(KeyBinding binding) {
        return binding != null && binding.getKeyCode() >= 0 && Keyboard.isKeyDown(binding.getKeyCode());
    }
}
