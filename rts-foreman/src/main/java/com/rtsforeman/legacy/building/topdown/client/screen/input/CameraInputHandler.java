package com.rtsforeman.legacy.building.topdown.client.screen.input;

import com.rtsforeman.legacy.building.topdown.client.bootstrap.ClientKeyMappings;
import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.screen.blueprint.BlueprintPanel;
import com.rtsforeman.legacy.building.topdown.client.screen.interaction.InteractionTypes;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;
import com.rtsforeman.legacy.building.topdown.client.screen.ultimine.UltimineUiAdapter;
import com.rtsforeman.legacy.building.topdown.client.service.MiningOperationService;
import com.rtsforeman.legacy.building.topdown.common.build.BuilderMode;
import net.minecraft.client.Minecraft;
import com.rtsforeman.legacy.building.topdown.platform.block.BlockState;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import com.rtsforeman.legacy.building.topdown.platform.math.RayTraceResult;
import org.lwjgl.input.Keyboard;

import java.util.Collections;
import java.util.List;

import static com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreenConstants.MIDDLE_CLICK_DRAG_THRESHOLD;
import static com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreenConstants.RIGHT_CLICK_DRAG_THRESHOLD;

/**
 * 管理 RTS 镜头与输入交互状态。
 * <p>
 * 负责鼠标拖拽（右键旋转、中键平移）、挖掘操作、键盘镜头控制以及键盘平移拖拽状态。
 * 所有状态均供 BuilderScreen 事件方法使用；本类负责存储与维护这些状态，
 * 并提供输入检测与动作执行的辅助方法。
 * <p>
 * 默认鼠标绑定：
 * <ul>
 *   <li>右键拖拽 -> 镜头旋转</li>
 *   <li>中键拖拽 -> 镜头平移（移动）</li>
 *   <li>中键单击（不拖拽） -> 拾取方块用于放置</li>
 * </ul>
 */
public final class CameraInputHandler {
    private BuilderScreen screen;
    private ClientRtsController controller;

    // ======================== 鼠标 / 镜头状态 ========================

    /** 右键拖拽是否处于激活状态 */
    private boolean rightPressActive = false;
    /** 触发右键拖拽的鼠标按键 */
    private int rightPressButton = -1;
    /** 当前右键按压是否可触发主操作 */
    private boolean rightPressCanPrimary = false;
    /** 是否已发生平移拖拽（用于区分单击与拖拽） */
    private boolean rightDragRotated = false;
    /** 右键累计拖拽距离 */
    private double rightDragDistance = 0.0D;
    /** 本次右键按下的起点；点击/拖动必须按总位移判断，不能累加鼠标抖动。 */
    private double rightPressStartX = Double.NaN;
    private double rightPressStartY = Double.NaN;
    /** 跨过拖动阈值前暂存的水平位移，避免微拖既转镜头又触发点击。 */
    private double pendingRightDragX = 0.0D;
    /** 跨过拖动阈值前暂存的垂直位移。 */
    private double pendingRightDragY = 0.0D;

    /** 中键拖拽是否处于激活状态 */
    private boolean middlePressActive = false;
    /** 触发中键拖拽的鼠标按键 */
    private int middlePressButton = -1;
    /** 当前中键按压是否允许平移 */
    private boolean middlePressCanPan = false;
    /** 当前中键按压是否允许拾取方块 */
    private boolean middlePressCanPick = false;
    /** 中键累计拖拽距离 */
    private double middleDragDistance = 0.0D;

    /** 键盘平移拖拽 - 上一次鼠标 X 坐标（用于计算位移增量） */
    private double keyboardPanLastMouseX = Double.NaN;
    /** 键盘平移拖拽 - 上一次鼠标 Y 坐标 */
    private double keyboardPanLastMouseY = Double.NaN;

    /** 左键挖掘是否处于激活状态 */
    private boolean leftMiningActive = false;
    /** 激活挖掘的鼠标按键（键盘触发时为 -1） */
    private int activeMiningMouseButton = -1;
    /** 挖掘是否由键盘触发 */
    private boolean activeMiningKeyboard = false;

    /** 镜头上升动作按住状态 */
    private boolean cameraUpActionHeld = false;
    /** 镜头下降动作按住状态 */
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
        // 按住右键/鼠标按键旋转镜头的机制已彻底移除。
        // 镜头旋转现在仅通过“按住 Ctrl + 移动鼠标”触发。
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
     * 若按下的按键绑定了平移操作，则处理平移拖拽。
     * 按住右键旋转镜头已彻底移除，以确保右键能干脆利落地触发主操作（放置投影 / 交互）。
     */
    public boolean handleRightDrag(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (this.rightPressActive
                && button == this.rightPressButton
                && screen.isWorldArea(mouseX, mouseY)
                && !isAltDown()) {
            // 仅绑定平移的按键可进入拖拽模式；右键绝不旋转镜头或取消点击。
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
     * 结束右键/中键按压状态。
     * <ul>
     *   <li>若拖拽期间发生了平移，返回 {@code false}（不触发主操作）。</li>
     *   <li>若为中键（拾取方块）且未发生拖拽，触发 {@link #tryPickHoveredBlockForPlacement()}。</li>
     *   <li>其余情况下，当且仅当应在松开位置触发主操作时返回 {@code true}。</li>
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
        // 中键单击且未拖拽 → 尝试拾取悬停方块用于放置（不触发主操作）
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
        // 重构 A5 快速建造拆除模式：框选批量移除幽灵投影（零服务端挖掘发包！）
        if (screen.isQuickBuildRangeDestroyMode()) {
            if (!screen.isQuickBuildRangeDestroyChainMode()) {
                return screen.handleQuickBuildRangeDestroyClick(mouseX, mouseY);
            }
            // 对幽灵投影使用连锁模式时，一并移除所有相连的同种幽灵投影！
            com.rtsforeman.legacy.building.topdown.platform.math.Vec3d origin = screen.currentRayOrigin();
            com.rtsforeman.legacy.building.topdown.platform.math.Vec3d dir = screen.computeCursorRayDirection();
            if (origin != null && dir != null) {
                com.rtsforeman.legacy.building.projection.GhostProjection hitProj =
                        com.rtsforeman.legacy.building.projection.ProjectionManager.get().raycastProjection(
                                origin.x, origin.y, origin.z, dir.x, dir.y, dir.z, 192.0D);
                if (hitProj != null) {
                    java.util.List<com.rtsforeman.legacy.world.BlockPos3> connected =
                            collectConnectedProjections(hitProj, Math.max(1, screen.getUltimineLimit()));
                    com.rtsforeman.legacy.building.projection.ProjectionManager.get().removeProjectionsIn(connected, true);
                    return true;
                }
            }
            return false;
        }
        // 普通模式：左键点击活跃幽灵投影可直接将其干净移除（处于 ROTATE 模式时除外）
        if (this.controller.getMode() != BuilderMode.ROTATE) {
            com.rtsforeman.legacy.building.topdown.platform.math.Vec3d origin = screen.currentRayOrigin();
            com.rtsforeman.legacy.building.topdown.platform.math.Vec3d dir = screen.computeCursorRayDirection();
            if (origin != null && dir != null) {
                com.rtsforeman.legacy.building.projection.GhostProjection hitProj =
                        com.rtsforeman.legacy.building.projection.ProjectionManager.get().raycastProjection(
                                origin.x, origin.y, origin.z, dir.x, dir.y, dir.z, 192.0D);
                if (hitProj != null) {
                    com.rtsforeman.legacy.building.projection.ProjectionManager.get().removeProjection(hitProj.pos);
                    com.rtsforeman.legacy.building.projection.ProjectionManager.postHudToast(
                            com.rtsforeman.legacy.client.RtsI18n.trf(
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

    private static java.util.List<com.rtsforeman.legacy.world.BlockPos3> collectConnectedProjections(
            com.rtsforeman.legacy.building.projection.GhostProjection seed, int limit) {
        java.util.List<com.rtsforeman.legacy.world.BlockPos3> out = new java.util.ArrayList<>();
        java.util.Set<com.rtsforeman.legacy.world.BlockPos3> visited = new java.util.HashSet<>();
        java.util.ArrayDeque<com.rtsforeman.legacy.world.BlockPos3> q = new java.util.ArrayDeque<>();
        visited.add(seed.pos);
        q.add(seed.pos);
        int[][] dirs = {{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
        while (!q.isEmpty() && out.size() < limit) {
            com.rtsforeman.legacy.world.BlockPos3 cur = q.poll();
            out.add(cur);
            for (int[] d : dirs) {
                com.rtsforeman.legacy.world.BlockPos3 nb = new com.rtsforeman.legacy.world.BlockPos3(
                        cur.x + d[0], cur.y + d[1], cur.z + d[2]);
                if (!visited.add(nb)) continue;
                com.rtsforeman.legacy.building.projection.GhostProjection p = com.rtsforeman.legacy.building.projection.ProjectionManager.get().getProjection(nb);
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
        ResourceLocation itemId = com.rtsforeman.legacy.building.topdown.platform.registry.RtsRegistries.ITEMS.getNameForObject(item);
        if (itemId == null) {
            return false;
        }
        ItemStack preview = new ItemStack(item);
        if (com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(preview)) {
            return false;
        }
        screen.clearShapeBuildSession();
        if (mc.thePlayer != null) {
            final net.minecraft.entity.player.InventoryPlayer inventory = mc.thePlayer.inventory;
            RtsPickBlockPlacementSelector.Selection selection = RtsPickBlockPlacementSelector.resolve(
                    inventory.mainInventory.length,
                    slot -> {
                        ItemStack candidate = inventory.mainInventory[slot];
                        return !com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(candidate) && candidate.getItem() == preview.getItem();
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
