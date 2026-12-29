package com.rtsforeman.legacy.building.topdown.client.screen.handler;

import com.rtsforeman.legacy.building.topdown.Config;
import com.rtsforeman.legacy.building.topdown.client.bootstrap.ClientKeyMappings;
import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.rendering.animation.PlacementAnimationRenderer;
import com.rtsforeman.legacy.building.topdown.client.screen.culling.RtsCullingBox;
import com.rtsforeman.legacy.building.topdown.client.screen.interaction.InteractionTypes;
import com.rtsforeman.legacy.building.topdown.client.screen.quickbuild.BuildShape;
import com.rtsforeman.legacy.building.topdown.client.screen.shape.ConfirmedDestroyPreviewState;
import com.rtsforeman.legacy.building.topdown.client.screen.shape.ShapeConfirmedDestroyWorkArea;
import com.rtsforeman.legacy.building.topdown.client.screen.shape.ShapeBuildTypes;
import com.rtsforeman.legacy.building.topdown.client.screen.shape.ShapeDataRecords;
import com.rtsforeman.legacy.building.topdown.client.screen.shape.ShapeDestroyTargetClassifier;
import com.rtsforeman.legacy.building.topdown.client.screen.shape.ShapeGhostPreviewProvider;
import com.rtsforeman.legacy.building.topdown.client.screen.shape.ShapeGeometryUtil;
import com.rtsforeman.legacy.building.topdown.client.screen.shape.ShapeModeState;
import com.rtsforeman.legacy.building.topdown.client.screen.shape.ShapePlacementTargetResolver;
import com.rtsforeman.legacy.building.topdown.client.screen.shape.ShapeSelectionTextPresenter;
import com.rtsforeman.legacy.building.topdown.client.screen.shape.ShapeSelectionBoxController;
import com.rtsforeman.legacy.building.topdown.client.screen.shape.ShapeSelectionSession;
import com.rtsforeman.legacy.building.topdown.client.screen.shape.ShapeWorldOperationPlanner;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;
import com.rtsforeman.legacy.building.topdown.common.shape.model.ShapeFillMode;
import net.minecraft.client.Minecraft;
import com.rtsforeman.legacy.building.topdown.platform.block.BlockState;
import com.rtsforeman.legacy.building.topdown.platform.math.EnumFacing;
import com.rtsforeman.legacy.building.topdown.platform.math.AxisAlignedBB;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import com.rtsforeman.legacy.building.topdown.platform.math.RayTraceResult;
import com.rtsforeman.legacy.building.topdown.platform.math.Vec3d;
import org.lwjgl.input.Keyboard;

import java.util.Collections;
import java.util.List;
import java.util.Set;

import static com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreenConstants.SHAPE_ROTATE_STEP_DEGREES;

public final class ScreenShapeController implements ShapeGhostPreviewProvider.Runtime {
    private BuilderScreen screen;
    private ClientRtsController controller;
    private final ShapeSelectionSession selectionSession = new ShapeSelectionSession();
    private final ShapeSelectionBoxController selectionBox = new ShapeSelectionBoxController();
    private final ShapeModeState modeState = new ShapeModeState();

    private final ShapeConfirmedDestroyWorkArea confirmedDestroyWorkArea = new ShapeConfirmedDestroyWorkArea();
    private final ShapeGhostPreviewProvider ghostPreviews = new ShapeGhostPreviewProvider();
    private final PlacementHistoryManager placementHistory = new PlacementHistoryManager();
    private final ShapeWorldOperationPlanner worldOperations = new ShapeWorldOperationPlanner();

    public void init(BuilderScreen screen, ClientRtsController controller) {
        this.screen = screen;
        this.controller = controller;
        this.selectionBox.init(screen, this.selectionSession::current, this.selectionSession::replace);
        this.selectionSession.init(screen, this.selectionBox);
        this.placementHistory.init(screen, controller);
        this.worldOperations.init(screen, controller, this.modeState, this.selectionSession, this.selectionBox);
        this.confirmedDestroyWorkArea.init(screen, controller, this.worldOperations::filterToBounds);
        this.ghostPreviews.init(screen, controller, this.confirmedDestroyWorkArea.state(), this);
    }

    // ===== 公共状态访问器 =====

    public ShapeFillMode getShapeFillMode() {
        return this.modeState.activeFillMode();
    }

    public void setShapeFillMode(ShapeFillMode mode) {
        this.modeState.setActiveFillMode(mode);
    }

    /** 返回 BUILD 模式的独立填充模式 */
    public ShapeFillMode getBuildShapeFillMode() {
        return this.modeState.buildFillMode();
    }

    public void setBuildShapeFillMode(ShapeFillMode mode) {
        this.modeState.setBuildFillMode(mode);
    }

    /** 返回范围破坏模式的独立填充模式 */
    public ShapeFillMode getDestroyShapeFillMode() {
        return this.modeState.destroyFillMode();
    }

    public void setDestroyShapeFillMode(ShapeFillMode mode) {
        this.modeState.setDestroyFillMode(mode);
    }

    public boolean isLineConnected() {
        return this.modeState.activeLineConnected();
    }

    public void setLineConnected(boolean connected) {
        this.modeState.setActiveLineConnected(connected);
    }

    /** 返回 BUILD 模式的独立直线连接状态 */
    public boolean isBuildLineConnected() {
        return this.modeState.buildLineConnected();
    }

    public void setBuildLineConnected(boolean connected) {
        this.modeState.setBuildLineConnected(connected);
    }

    /** 返回范围破坏模式的独立直线连接状态 */
    public boolean isDestroyLineConnected() {
        return this.modeState.destroyLineConnected();
    }

    public void setDestroyLineConnected(boolean connected) {
        this.modeState.setDestroyLineConnected(connected);
    }

    public int getShapeRotateDegrees() {
        return this.modeState.activeRotateDegrees();
    }

    /** 返回 BUILD 模式的独立旋转角度 */
    public int getBuildRotateDegrees() {
        return this.modeState.buildRotateDegrees();
    }

    /** 返回范围破坏模式的独立旋转角度 */
    public int getDestroyRotateDegrees() {
        return this.modeState.destroyRotateDegrees();
    }

    public int getShapeUndoSize() {
        return this.placementHistory.getUndoSize();
    }

    // ===== 形状会话管理 =====

    public void clearShapeBuildSession() {
        this.selectionSession.clear();
        this.worldOperations.clear();
    }

    public void onScreenRemoved() {
        this.placementHistory.clear();
    }

    public void rotateShapeByStep(int step) {
        int raw = this.modeState.activeRotateDegrees()
                + (step * SHAPE_ROTATE_STEP_DEGREES);
        this.modeState.setActiveRotateDegrees(raw);
        this.screen.persistUiState();
    }
    public void rotateToDegrees(int degrees) {
        this.modeState.setActiveRotateDegrees(degrees);
    }

    public void setBuildRotateDegrees(int degrees) {
        this.modeState.setBuildRotateDegrees(degrees);
    }

    public void setDestroyRotateDegrees(int degrees) {
        this.modeState.setDestroyRotateDegrees(degrees);
    }

    public void rotateDestroyToDegrees(int degrees) {
        this.modeState.setDestroyRotateDegrees(degrees);
    }

    public void setShapeCursorY(double cursorY) {
        this.selectionSession.setCursorY(cursorY);
    }

    public ShapeBuildTypes.Session getShapeBuildSession() {
        return this.selectionSession.current();
    }

    public void ensureFillModeForShape(BuildShape shape) {
        List<ShapeFillMode> modes = ShapeGeometryUtil.availableFillModes(shape);
        if (modes.isEmpty()) {
            this.modeState.setActiveFillMode(ShapeFillMode.FILL);
            this.screen.persistUiState();
            return;
        }
        if (!modes.contains(this.modeState.activeFillMode())) {
            this.modeState.setActiveFillMode(modes.get(0));
            this.screen.persistUiState();
        }
    }

    /** 校验范围破坏模式的填充模式是否对指定形状合法 */
    public void ensureDestroyFillModeForShape(BuildShape shape) {
        List<ShapeFillMode> modes = ShapeGeometryUtil.availableFillModes(shape);
        if (modes.isEmpty()) {
            this.modeState.setDestroyFillMode(ShapeFillMode.FILL);
            this.screen.persistUiState();
            return;
        }
        if (!modes.contains(this.modeState.destroyFillMode())) {
            this.modeState.setDestroyFillMode(modes.get(0));
            this.screen.persistUiState();
        }
    }

    public boolean cycleShapeFillModeForCurrentShape(int step) {
        BuildShape shape = this.controller.getBuildShape();
        List<ShapeFillMode> modes = ShapeGeometryUtil.availableFillModes(shape);
        if (modes.isEmpty()) {
            return false;
        }
        int currentIndex = modes.indexOf(this.modeState.activeFillMode());
        if (currentIndex < 0) {
            this.modeState.setActiveFillMode(modes.get(0));
            this.screen.persistUiState();
            return true;
        }
        int next = Math.floorMod(currentIndex + step, modes.size());
        this.modeState.setActiveFillMode(modes.get(next));
        this.screen.persistUiState();
        return true;
    }

    /** 范围破坏模式下的填充模式循环切换 */
    public boolean cycleDestroyShapeFillModeForCurrentShape(int step) {
        BuildShape shape = this.controller.getBuildShape();
        List<ShapeFillMode> modes = ShapeGeometryUtil.availableFillModes(shape);
        if (modes.isEmpty()) {
            return false;
        }
        int currentIndex = modes.indexOf(this.modeState.destroyFillMode());
        if (currentIndex < 0) {
            this.modeState.setDestroyFillMode(modes.get(0));
            this.screen.persistUiState();
            return true;
        }
        int next = Math.floorMod(currentIndex + step, modes.size());
        this.modeState.setDestroyFillMode(modes.get(next));
        this.screen.persistUiState();
        return true;
    }

    // ===== 模式切换：在 BUILD 与 DESTROY 之间搬运状态 =====

    /**
     * 从 BUILD 切换到 DESTROY：保存当前活跃状态到 BUILD 独立字段，
     * 然后将之前保存的 DESTROY 独立状态恢复到活跃字段。
     */
    public void switchToDestroy() {
        // 保存当前活跃的 BUILD 状态
        // 恢复 DESTROY 状态到活跃字段
        this.modeState.switchToDestroy();
    }

    /**
     * 从 DESTROY 切换到 BUILD：保存当前活跃状态到 DESTROY 独立字段，
     * 然后将之前保存的 BUILD 独立状态恢复到活跃字段。
     */
    public void switchToBuild() {
        // 保存当前活跃的 DESTROY 状态
        // 恢复 BUILD 状态到活跃字段
        this.modeState.switchToBuild();
    }

    /**
     * 初始化时调用：将持久化的 BUILD 独立状态直接复制到活跃字段，
     * 不覆盖独立字段中的值。
     */
    public void applyBuildStateAsActive() {
        this.modeState.applyBuildState();
    }

    /**
     * 初始化时调用：将持久化的 DESTROY 独立状态直接复制到活跃字段，
     * 不覆盖独立字段中的值。
     */
    public void applyDestroyStateAsActive() {
        this.modeState.applyDestroyState();
    }

    // ===== 形状构建流程 =====

    public void placeWithShape(RayTraceResult hit, boolean forcePlace, Vec3d rayOrigin, Vec3d rayDir, double mouseY,
            boolean fluidPlacement, InteractionTypes.PlacementReplayKind replayKind, String replayItemId, int replayToolSlot) {
        if (hit == null) {
            return;
        }
        BuildShape shape = this.controller.getBuildShape();
        if (shape == BuildShape.BLOCK) {
            clearShapeBuildSession();
            if (fluidPlacement) {
                this.controller.placeSelectedFluid(hit, forcePlace, rayOrigin, rayDir);
            } else {
                this.controller.placeSelected(hit, forcePlace, rayOrigin, rayDir);
            }
            return;
        }
        advanceShapeSession(hit, rayDir, mouseY, shape);
        if (shouldSubmitShapeAfterSelection()) {
            tryConfirmPendingShapeBuild(forcePlace);
        }
    }

    public void selectRangeDestroyShape(RayTraceResult hit, double mouseY, Vec3d rayDir) {
        if (hit == null) {
            return;
        }
        BuildShape shape = this.controller.getBuildShape();
        if (shape == BuildShape.BLOCK) {
            clearShapeBuildSession();
            List<BlockPos> breakable = ShapeDestroyTargetClassifier.breakableTargets(
                    Collections.singletonList(hit.getBlockPos().toImmutable()),
                    this::isBreakableDestroyTarget);
            if (!breakable.isEmpty()) {
                List<BlockPos> boundsFiltered = filterToBounds(breakable);
                if (!boundsFiltered.isEmpty()) {
                    rememberConfirmedRangeDestroyPreview(
                            new ShapeDestroyTargetClassifier.Selection(boundsFiltered, Collections.<BlockPos>emptyList()));
                    this.controller.confirmShapeAreaDestroy(boundsFiltered, this.screen.getSelectedToolSlot());
                }
            }
            return;
        }
        advanceShapeSession(hit, rayDir, mouseY, shape);
        if (shouldSubmitShapeAfterSelection()) {
            tryConfirmPendingRangeDestroy();
        }
    }

    private boolean shouldSubmitShapeAfterSelection() {
        return this.selectionSession.shouldSubmitAfterSelection(Config.isKeyboardBatchConfirmEnabled());
    }

    /** 将一次点击交给会话 owner；顶层只负责确认预览的生命周期。 */
    private void advanceShapeSession(RayTraceResult hit, Vec3d rayDir, double mouseY, BuildShape shape) {
        this.confirmedDestroyWorkArea.clearChain();
        this.selectionSession.advance(hit, rayDir, mouseY, shape);
    }
    public boolean tryConfirmPendingRangeDestroy() {
        if (!this.screen.isQuickBuildRangeDestroyMode() || this.controller.getBuildShape() == BuildShape.BLOCK) {
            return false;
        }
        ShapeBuildTypes.Input input = resolveCurrentShapeBuildInput(null, true);
        if (input == null) return false;
        List<BlockPos> raw = generateShapePositions(input);
        List<BlockPos> breakable =
                ShapeDestroyTargetClassifier.breakableTargets(raw, this::isBreakableDestroyTarget);
        List<BlockPos> boundedBreakable = filterToBounds(breakable);
        List<BlockPos> boundedEnvelope = filterToBounds(
                ShapeDestroyTargetClassifier.envelopeTargets(raw, boundedBreakable));
        clearShapeBuildSession();
        if (boundedBreakable.isEmpty()) {
            return true;
        }
        rememberConfirmedRangeDestroyPreview(
                new ShapeDestroyTargetClassifier.Selection(boundedBreakable, boundedEnvelope));
        this.controller.confirmShapeAreaDestroy(boundedBreakable, this.screen.getSelectedToolSlot());
        return true;
    }

    public boolean isAwaitingBatchPlaceConfirm() {
        return !this.screen.isQuickBuildRangeDestroyMode() && isAwaitingBatchConfirm();
    }

    public boolean isAwaitingBatchDestroyConfirm() {
        return this.screen.isQuickBuildRangeDestroyMode()
                && !this.screen.isQuickBuildRangeDestroyChainMode()
                && isAwaitingBatchConfirm();
    }

    public RtsCullingBox advancedRangeDestroyBox() {
        return this.selectionBox.box();
    }

    public AxisAlignedBB advancedRangeDestroyRenderAabb() {
        return shapeSelectionRenderAabb();
    }

    public AxisAlignedBB shapeSelectionRenderAabb() {
        ShapeBuildTypes.Session session = this.selectionSession.current();
        if (session == null || this.controller.getBuildShape() == BuildShape.BLOCK) {
            return null;
        }
        ShapeBuildTypes.Input input = resolveCurrentShapeBuildInput(this.screen.pickBlockHit(), false);
        if (input == null) {
            return null;
        }
        generateShapePositions(input);
        return this.selectionBox.renderAabb(this.worldOperations.generatedBounds());
    }

    public EnumFacing advancedRangeDestroyHoveredHandle() {
        return this.selectionBox.hoveredHandle();
    }

    public EnumFacing advancedRangeDestroyActiveHandle() {
        return this.selectionBox.activeHandle();
    }

    public Set<EnumFacing> advancedRangeDestroyAllowedHandleDirections() {
        return this.selectionBox.allowedDirections();
    }

    public void updateAdvancedRangeDestroyHover(Vec3d origin, Vec3d rayDirection, boolean enabled) {
        this.selectionBox.updateHover(origin, rayDirection, enabled);
    }

    public boolean clickAdvancedRangeDestroyHandle(Vec3d origin, Vec3d rayDirection) {
        return this.selectionBox.click(origin, rayDirection);
    }

    public boolean scrollAdvancedRangeDestroyHandle(double scrollY, boolean fast) {
        return this.selectionBox.scroll(scrollY, fast);
    }

    public boolean dragAdvancedRangeDestroyHandle(double dragX, double dragY, double axisX, double axisY) {
        return this.selectionBox.drag(dragX, dragY, axisX, axisY);
    }

    public boolean releaseAdvancedRangeDestroyHandleIfDragged() {
        return this.selectionBox.releaseIfDragged();
    }

    private boolean isAwaitingBatchConfirm() {
        return this.selectionSession.isAwaiting(this.controller.getBuildShape());
    }

    public boolean nudgeCurrentShapeSelection(int dx, int dy, int dz) {
        return this.selectionBox.nudge(dx, dy, dz);
    }
    public boolean tryConfirmPendingShapeBuild(boolean forcePlace) {
        if (this.controller.getBuildShape() == BuildShape.BLOCK) return false;
        boolean useFluid = this.controller.hasSelectedFluid();
        boolean usePinnedItem = this.controller.hasSelectedItem();
        if (!useFluid && !usePinnedItem && !this.screen.canUseToolSlotShapeSource()) return false;

        ShapeBuildTypes.Input input = resolveCurrentShapeBuildInput(null, true);
        if (input == null) return false;

        Minecraft mc = this.screen.getMinecraft();
        if (mc == null) return false;
        Vec3d rayOrigin = this.screen.currentRayOrigin();
        Vec3d rayDir = this.screen.computeCursorRayDirection();
        RayTraceResult templateHit = this.worldOperations.templateHit(input);

        return this.worldOperations.execute(
                input,
                (in, raw) -> filterOccupiedReadyShapeTargets(in, raw),
                bounded -> {
                    List<RayTraceResult> hits = ShapeWorldOperationPlanner.wrapPlacementHits(
                            bounded, input.placementFace());
                    if (useFluid) {
                        for (RayTraceResult shapedHit : hits) {
                            this.controller.placeSelectedFluid(shapedHit, forcePlace, rayOrigin, rayDir);
                        }
                    } else {
                        this.controller.placeSelectedBatch(hits, templateHit, forcePlace, rayOrigin, rayDir, true,
                                this.screen.isQuickBuildCreativeOverwriteEnabled());
                    }
                },
                this::clearShapeBuildSession);
    }

    // ===== 幽灵预览 =====

    public ShapeDataRecords.GhostPreview getShapeGhostPreview() {
        return this.ghostPreviews.snapshot();
    }

    @Override
    public ShapeBuildTypes.Session session() {
        return this.selectionSession.current();
    }

    @Override
    public ShapeBuildTypes.Input resolveInput(RayTraceResult cursorHit, boolean requireReady) {
        return resolveCurrentShapeBuildInput(cursorHit, requireReady);
    }

    @Override
    public List<BlockPos> generate(ShapeBuildTypes.Input input) {
        return generateShapePositions(input);
    }

    @Override
    public List<BlockPos> filterPlacementTargets(ShapeBuildTypes.Input input, List<BlockPos> targets) {
        return filterOccupiedReadyShapeTargets(input, targets);
    }

    @Override
    public boolean isBreakable(BlockPos pos) {
        return isBreakableDestroyTarget(pos);
    }

    @Override
    public ConfirmedDestroyPreviewState.Progress destroyProgress() {
        return this.confirmedDestroyWorkArea.progress();
    }

    @Override
    public boolean isLiveDestroyTarget(BlockPos pos) {
        return this.confirmedDestroyWorkArea.isLiveTarget(pos);
    }


    public void rememberConfirmedChainDestroyPreview(List<BlockPos> blocks) {
        this.confirmedDestroyWorkArea.rememberChain(blocks);
    }

    public List<ShapeDataRecords.GhostPreview> getConfirmedRangeDestroyPreviews() {
        return this.confirmedDestroyWorkArea.activeRanges();
    }

    public void removeConfirmedRangeDestroyPreviewBlocks(List<BlockPos> skippedPositions) {
        this.confirmedDestroyWorkArea.removeRangeBlocks(skippedPositions);
    }

    public boolean hasConfirmedDestroyWorkArea() {
        return this.confirmedDestroyWorkArea.hasActive();
    }


    // ===== 撤销操作 =====

    public boolean undoLastPlacementBatch() {
        return this.placementHistory.undo();
    }

    public void recordSinglePlacementForUndo(RayTraceResult hit, InteractionTypes.PlacementReplayKind replayKind, String itemId, int toolSlot) {
    }

    public void recordBreakForUndo(List<BlockPos> positions, EnumFacing face, int toolSlot) {
    }

    public void recordPendingBreakForUndo(List<BlockPos> positions, EnumFacing face, int toolSlot) {
    }

    // ===== 尺寸 / 微调偏移调整 =====

    public boolean adjustShapeDimensionNudge(int delta, boolean adjustSecondaryAxis, boolean adjustHeight) {
        return this.selectionSession.adjustDimension(delta, adjustSecondaryAxis, adjustHeight);
    }

    public boolean canAdjustCurrentShapeHeight() {
        return this.selectionSession.canAdjustHeight(this.controller.getBuildShape());
    }

    public boolean adjustShapeHeightNudge(int delta) {
        return this.selectionSession.adjustHeight(delta);
    }

    public boolean handleShapeHeightMouseScrolled(double scrollY) {
        if (scrollY == 0.0D || !canAdjustCurrentShapeHeight()) {
            return false;
        }
        int step = com.rtsforeman.legacy.building.projection.AreaBoxSelection.computeWheelStep(scrollY, isAltDown());
        return step != 0 && adjustShapeHeightNudge(step);
    }


    // ===== 标签 / 状态辅助方法 =====

    public String fillModeLabel(ShapeFillMode mode) {
        return ShapeSelectionTextPresenter.fillModeLabel(mode, this.screen::text);
    }

    public static String shapeDimensionLabel(BuildShape shape) {
        return ShapeSelectionTextPresenter.dimensionLabel(shape);
    }

    public String currentShapeSizeText() {
        BuildShape shape = this.controller.getBuildShape();
        if (shape == BuildShape.BLOCK) {
            return ShapeSelectionTextPresenter.sizeText(shape, Collections.<BlockPos>emptyList());
        }
        ShapeBuildTypes.Input input = resolveCurrentShapeBuildInput(this.screen.pickBlockHit(), false);
        if (input == null) {
            return ShapeSelectionTextPresenter.sizeText(shape, Collections.<BlockPos>emptyList());
        }
        return ShapeSelectionTextPresenter.sizeText(shape, generateShapePositions(input));
    }

    public String currentShapeCostText() {
        if (this.screen.isQuickBuildRangeDestroyChainMode()) {
            List<BlockPos> preview = this.screen.collectUltiminePreviewBlocks();
            return ShapeSelectionTextPresenter.countText(preview.size());
        }
        BuildShape shape = this.controller.getBuildShape();
        if (shape == BuildShape.BLOCK) {
            return ShapeSelectionTextPresenter.countText(1);
        }
        ShapeBuildTypes.Input input = resolveCurrentShapeBuildInput(this.screen.pickBlockHit(), false);
        if (input == null) {
            return ShapeSelectionTextPresenter.countText(0);
        }
        if (this.screen.isQuickBuildRangeDestroyMode()) {
            return ShapeSelectionTextPresenter.countText(
                    ShapeDestroyTargetClassifier.breakableTargets(
                            generateShapePositions(input),
                            this::isBreakableDestroyTarget).size());
        }
        List<BlockPos> blocks = filterOccupiedReadyShapeTargets(input, generateShapePositions(input));
        return ShapeSelectionTextPresenter.countText(blocks.size());
    }

    public String pendingShapeStatusText() {
        BuildShape currentShape = this.controller.getBuildShape();
        boolean destroyMode = this.screen.isQuickBuildRangeDestroyMode();
        ShapeSelectionTextPresenter.Status status = new ShapeSelectionTextPresenter.Status(
                this.screen.isQuickBuildOpen(),
                currentShape,
                destroyMode,
                this.screen.isQuickBuildRangeDestroyChainMode(),
                this.selectionSession.current());
        return ShapeSelectionTextPresenter.pendingStatusText(
                status,
                () -> confirmKeyLabel(destroyMode),
                this.screen::text);
    }

    private String confirmKeyLabel(boolean destroyMode) {
        if (Config.isKeyboardBatchConfirmEnabled()) {
            return (destroyMode ? ClientKeyMappings.CONFIRM_BATCH_DESTROY : ClientKeyMappings.CONFIRM_BATCH_PLACE)
                    .getKeyCode() == 0 ? "" : Keyboard.getKeyName(
                    (destroyMode ? ClientKeyMappings.CONFIRM_BATCH_DESTROY : ClientKeyMappings.CONFIRM_BATCH_PLACE).getKeyCode());
        }
        return this.screen.text(destroyMode ? "screen.rtsbuilding.input.lmb" : "screen.rtsbuilding.input.rmb");
    }

    public String shapeLabel(BuildShape shape) {
        return ShapeSelectionTextPresenter.shapeLabel(shape, this.screen::text);
    }

    // ===== 内部辅助方法 =====

    private BlockState resolvePendingGhostBlockState(BlockPos targetPos) {
        return this.worldOperations.pendingGhostState(targetPos);
    }

    private ShapeBuildTypes.Input resolveCurrentShapeBuildInput(RayTraceResult cursorHit, boolean requireReady) {
        return this.selectionSession.resolveInput(
                cursorHit,
                requireReady,
                this.controller.getBuildShape(),
                this.modeState.activeLineConnected());
    }


    private void rememberConfirmedRangeDestroyPreview(ShapeDestroyTargetClassifier.Selection preview) {
        this.confirmedDestroyWorkArea.rememberRange(preview);
    }


    private List<BlockPos> filterToBounds(List<BlockPos> blocks) {
        return this.worldOperations.filterToBounds(blocks);
    }

    private boolean isBreakableDestroyTarget(BlockPos pos) {
        return this.worldOperations.isBreakable(pos);
    }

    private List<BlockPos> generateShapePositions(ShapeBuildTypes.Input input) {
        return this.worldOperations.generate(input);
    }

    private List<BlockPos> filterOccupiedReadyShapeTargets(
            ShapeBuildTypes.Input input,
            List<BlockPos> targets) {
        return this.worldOperations.filterPlacementTargets(input, targets);
    }


    private boolean isAltDown() {
        Minecraft mc = this.screen.getMinecraft();
        if (mc == null) {
            return false;
        }
        return Keyboard.isKeyDown(Keyboard.KEY_LMENU) || Keyboard.isKeyDown(Keyboard.KEY_RMENU);
    }

}
