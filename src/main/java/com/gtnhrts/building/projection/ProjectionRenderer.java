package com.gtnhrts.building.projection;

import com.gtnhrts.api.ui.MachineIoDraft;
import com.gtnhrts.api.ui.RegionDrawDraft;
import com.gtnhrts.api.ui.UnifiedBindDraft;
import com.gtnhrts.world.MultiblockBinding;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.client.rendering.util.LegacyGhostBlockRenderer;
import com.gtnhrts.building.topdown.client.screen.blueprint.BlueprintPanel;
import com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen;
import com.gtnhrts.building.topdown.client.service.BuildPlacementService;
import com.gtnhrts.building.topdown.common.build.BuilderMode;
import com.gtnhrts.building.topdown.platform.block.BlockState;
import com.gtnhrts.building.topdown.platform.math.BlockPos;
import com.gtnhrts.building.topdown.platform.math.RayTraceResult;
import com.gtnhrts.building.topdown.platform.math.Vec3d;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.ui.screen.WorldBinding;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.MachineRule;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.common.util.ForgeDirection;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 渲染所有活动的 {@link GhostProjection} 全息投影、持久化 3D 仓储/黑名单/产线区域、
 * 精准拆除目标，以及严格感知当前工具类型的 RTS 建造世界预览。
 *
 * <p>视觉规范：
 * <ul>
 *   <li>青色放置预览框 + 黄色朝向箭头 + 半透明方块模型<b>仅</b>在
 *       {@link Builder3DHud#isPlacementPreviewAllowed()} 为 {@code true} 时渲染。</li>
 *   <li>{@link Builder3DHud.Tool#DEMOLISH} 以醒目的深红色高亮命中的实心方块（或 3D {@link AreaBoxSelection} 选区），
 *       绝不绘制朝向箭头或青色放置框。</li>
 *   <li>{@link Builder3DHud.Tool#BLUEPRINT} 蓝图采样渲染亮蓝色 3D 选区长方体。</li>
 *   <li>{@link Builder3DHud.Tool#CULLING} 剖切工具渲染琥珀橙色 3D 选区长方体。</li>
 *   <li>{@link Builder3DHud.Tool#REGION} 区域工具分别以翠绿色（白名单）、深红色（黑名单）、
 *       橙红色（被动产线）或蓝紫色（产线区）渲染单格或 3D 选区预览。</li>
 *   <li>{@link Builder3DHud.Tool#WRENCH} 与 {@link Builder3DHud.Tool#NAV} 在命中的实心方块上渲染轻量化金色/天蓝色线框
 *       （无青色放置框，无朝向箭头）。</li>
 * </ul></p>
 */
public final class ProjectionRenderer {

    private static final float[] RGB_STATUS_AMBER   = { 1.00F, 0.78F, 0.15F };
    private static final float[] RGB_STATUS_EMERALD = { 0.20F, 1.00F, 0.45F };
    private static final float[] RGB_STATUS_CRIMSON = { 1.00F, 0.25F, 0.25F };
    private static final float[] RGB_STATUS_DONE    = { 0.45F, 1.00F, 0.65F };
    private static final float[] RGB_STATUS_CYAN    = { 0.18F, 0.82F, 1.00F };
    private static final float[] RGB_HOVERED_WIRE   = { 1.00F, 0.96F, 0.55F };

    private static final float[] RGB_LINE_PASSIVE   = { 0.98F, 0.42F, 0.14F };
    private static final float[] RGB_LINE_PROXY     = { 0.34F, 0.72F, 1.00F };
    private static final float[] RGB_LINE_BLACKBOX  = { 0.56F, 0.38F, 1.00F };

    private static final float[] RGB_PREV_NONE      = { 0.00F, 0.00F, 0.00F };
    private static final float[] RGB_PREV_CYAN      = { 0.35F, 0.92F, 1.00F };
    private static final float[] RGB_PREV_DEMOLISH  = { 0.98F, 0.18F, 0.18F };
    private static final float[] RGB_PREV_BLUEPRINT = { 0.18F, 0.72F, 1.00F };
    private static final float[] RGB_PREV_CULLING   = { 1.00F, 0.62F, 0.14F };
    private static final float[] RGB_PREV_RESTORE    = { 0.15F, 0.92F, 0.45F };
    private static final float[] RGB_PREV_REMOVE    = { 0.96F, 0.20F, 0.22F };
    private static final float[] RGB_PREV_REG_PAS   = { 0.98F, 0.42F, 0.14F };
    private static final float[] RGB_PREV_REG_LINE  = { 0.56F, 0.38F, 1.00F };
    private static final float[] RGB_WORK_MACHINES = { 0.98F, 0.79F, 0.23F };
    private static final float[] RGB_WORK_STORAGE  = { 0.12F, 0.89F, 0.82F };
    private static final float[] RGB_WORK_BOTH     = { 0.27F, 0.61F, 1.00F };
    private static final float[] RGB_PREV_WRENCH    = { 1.00F, 0.82F, 0.24F };
    private static final float[] RGB_PREV_NAV       = { 0.38F, 0.78F, 1.00F };

    private int lastLoadedLinesWorldId = 0;
    private int accessRevision = Integer.MIN_VALUE;
    private boolean machineOverlay;
    private AccessOverlayMesh allowedOverlay = AccessOverlayMesh.EMPTY;
    private AccessOverlayMesh deniedOverlay = AccessOverlayMesh.EMPTY;
    private AccessOverlayMesh passiveOverlay = AccessOverlayMesh.EMPTY;
    private List<StorageAccessConfig.WorkArea> activeWorkAreas = List.of();

    // 单渲染线程复用的临时缓冲与 WeakHashMap，彻底消除每帧堆内存分配抖动
    private final List<GhostProjection> frameProjections = new ArrayList<>();
    private final List<DemolitionManager.DemolitionTarget> frameDemolitions = new ArrayList<>();
    private final double[] arrowSegsBuf = new double[18];
    private final Map<GhostProjection, BlockPos> ghostBlockPosCache = new WeakHashMap<>();
    private final Map<GhostProjection, BlockState> ghostBlockStateCache = new WeakHashMap<>();

    private int cachedHoverPosX = Integer.MIN_VALUE;
    private int cachedHoverPosY = Integer.MIN_VALUE;
    private int cachedHoverPosZ = Integer.MIN_VALUE;
    private BlockPos cachedHoverBlockPos;
    private net.minecraft.item.Item cachedHoverItem;
    private int cachedHoverDamage = Integer.MIN_VALUE;
    private BlockState cachedHoverBlockState;

    private record LocatedMark(int worldId, int dimension, String key, PassiveBlacklistStore.Region bounds,
                               boolean allowed, long until) {}
    private static LocatedMark located;

    public static boolean isLocated(Minecraft mc, String key) {
        return located != null && mc.theWorld != null && located.worldId == System.identityHashCode(mc.theWorld)
                && located.dimension == ProjectionManager.dimensionOf(mc.theWorld)
                && Minecraft.getSystemTime() < located.until && located.key.equals(key);
    }

    public static void clearLocatedMark() {
        located = null;
    }

    public static void locate(Minecraft mc, String key, PassiveBlacklistStore.Region bounds, boolean allowed) {
        if (mc.theWorld == null || mc.thePlayer == null) return;
        located = new LocatedMark(System.identityHashCode(mc.theWorld), ProjectionManager.dimensionOf(mc.theWorld),
                key, bounds, allowed, Minecraft.getSystemTime() + 20000L);
        var player = mc.thePlayer;
        var aim = com.gtnhrts.navigation.api.Rotation.lookAt(player.posX, player.posY + player.getEyeHeight(),
                player.posZ, (bounds.minX + bounds.maxX + 1) * .5, (bounds.minY + bounds.maxY + 1) * .5,
                (bounds.minZ + bounds.maxZ + 1) * .5);
        player.rotationYaw = player.prevRotationYaw = aim.yaw;
        player.rotationPitch = player.prevRotationPitch = aim.pitch;
    }

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return;

        int worldId = System.identityHashCode(mc.theWorld);
        if (worldId != lastLoadedLinesWorldId) {
            lastLoadedLinesWorldId = worldId;
            ProductionLineStore.get().ensureLoadedCurrent();
            StorageAccessConfig.get().ensureLoadedCurrent();
            accessRevision = Integer.MIN_VALUE;
        }

        int activeDim = ProjectionManager.dimensionOf(mc.theWorld);
        List<GhostProjection> projections = this.frameProjections;
        boolean showProjections = ProjectionManager.get().isProjectionModeEnabled();
        if (showProjections) ProjectionManager.get().copyProjectionsTo(activeDim, projections);
        else projections.clear();

        GhostProjection hoveredExisting = null;
        BlockPos3 hoverPreviewPos = null;
        ItemStack hoverPreviewProto = null;
        ForgeDirection hoverPreviewFacing = ProjectionManager.get().getPlacementFacing();

        ProjectionMath.ToolPreviewKind toolPreviewKind = ProjectionMath.ToolPreviewKind.NONE;
        boolean hasToolHoverSolid = false;
        boolean storageCursor = false;
        int toolHoverX = 0, toolHoverY = 0, toolHoverZ = 0;
        boolean hasAreaBox = false;
        int areaMinX = 0, areaMinY = 0, areaMinZ = 0;
        int areaMaxX = 0, areaMaxY = 0, areaMaxZ = 0;
        boolean areaIsReady = false;
        BlockPos3 areaCornerA = null;
        MultiblockStructureExtractor.MultiblockBlueprint activeMbPreview = null;
        BlockPos3 activeMbAnchor = null;
        int activeMbRotSteps = 0;
        MachineIoDraft machineIo = null;
        boolean machines = false;
        AreaBoxSelection areaBox = null;
        WorldBinding.Preview binding = WorldBinding.get().preview(mc);
        WorldBinding.UnifiedPreview unified = WorldBinding.get().unifiedPreview(mc);

        if (unified == null && mc.currentScreen instanceof BuilderScreen) {
            BuilderScreen bs = (BuilderScreen) mc.currentScreen;
            ClientRtsController controller = ClientRtsController.get();
            Builder3DHud hud = bs.getBuilder3dHud();
            if (controller != null && controller.isEnabled() && !controller.isRotateCaptured() && hud != null) {
                Builder3DHud.Tool activeTool = hud.getActiveTool();
                if (activeTool == Builder3DHud.Tool.REGION) {
                    machineIo = RegionDrawDraft.machineIo();
                    machines = hud.isDrawingMachineRules();
                }
                boolean placementAllowed = hud.isPlacementPreviewAllowed();
                areaBox = hud.getActiveAreaSelection();
                boolean bpCapture = hud.isBlueprintCaptureBoxMode()
                        || BlueprintPanel.isCaptureModeActive()
                        || (activeTool == Builder3DHud.Tool.BLUEPRINT
                        && areaBox != null && !areaBox.isIdle()
                        && !BlueprintPanel.hasSelectedBlueprint());
                String regionKind = hud.getRegionPreviewColorKind();
                toolPreviewKind = ProjectionMath.resolveToolPreviewKind(
                        activeTool != null ? activeTool.name() : "",
                        placementAllowed,
                        bpCapture,
                        regionKind);
                // 仓储单格只画中性光标，避免刚清除的方块仍然染色，或让相反的两种颜色混在一起。
                storageCursor = !hud.isRegionBoxMode()
                        && (toolPreviewKind == ProjectionMath.ToolPreviewKind.REGION_RESTORE_GREEN
                        || toolPreviewKind == ProjectionMath.ToolPreviewKind.REGION_REMOVE_RED);

                boolean inWorld = bs.isWorldArea(bs.currentMouseX(), bs.currentMouseY());
                RayTraceResult blockHit = null;
                Vec3d origin = null;
                Vec3d dir = null;
                if (inWorld) {
                    origin = bs.currentRayOrigin();
                    dir = bs.computeCursorRayDirection();
                    if (origin != null && dir != null && !projections.isEmpty()) {
                        hoveredExisting = ProjectionManager.get().raycastProjection(
                                activeDim, origin.x, origin.y, origin.z, dir.x, dir.y, dir.z, 192.0D);
                    }
                    blockHit = bs.pickBlockHit();
                    if (blockHit != null && blockHit.typeOfHit == RayTraceResult.Type.BLOCK
                            && blockHit.getBlockPos() != null) {
                        BlockPos bp = blockHit.getBlockPos();
                        hasToolHoverSolid = true;
                        toolHoverX = bp.getX();
                        toolHoverY = bp.getY();
                        toolHoverZ = bp.getZ();
                    }
                }

                if (showProjections && toolPreviewKind == ProjectionMath.ToolPreviewKind.PLACEMENT_CYAN) {
                    if (hud.isMultiblockExpandEnabled()) {
                        if (hud.hasPinnedMultiblock()) {
                            activeMbPreview = hud.getPinnedMultiblockBlueprint();
                            activeMbAnchor = hud.getPinnedMultiblockAnchor();
                            activeMbRotSteps = hud.getMultiblockRotSteps();
                        } else if (inWorld
                                && ProjectionManager.get().isProjectionModeEnabled()
                                && controller.getMode() != BuilderMode.ROTATE
                                && controller.getMode() != BuilderMode.LINK_STORAGE
                                && !bs.hasActiveShapeSession()) {
                            ItemStack proto = controller.resolveProjectionPrototype();
                            MultiblockStructureExtractor.MultiblockBlueprint mb =
                                    proto != null ? hud.getMultiblockBlueprintFor(proto, mc.theWorld) : null;
                            if (mb != null && blockHit != null && blockHit.typeOfHit == RayTraceResult.Type.BLOCK) {
                                activeMbPreview = mb;
                                activeMbAnchor = BuildPlacementService.resolveTargetBlockPos(mc.theWorld, blockHit);
                                activeMbRotSteps = hud.getMultiblockRotSteps();
                            }
                        }
                    }
                    if (activeMbPreview == null && inWorld
                            && ProjectionManager.get().isProjectionModeEnabled()
                            && controller.getMode() != BuilderMode.ROTATE
                            && controller.getMode() != BuilderMode.LINK_STORAGE
                            && !bs.hasActiveShapeSession()) {
                        ItemStack proto = controller.resolveProjectionPrototype();
                        if (proto != null && proto.getItem() instanceof ItemBlock) {
                            if (blockHit != null && blockHit.typeOfHit == RayTraceResult.Type.BLOCK) {
                                hoverPreviewPos = BuildPlacementService.resolveTargetBlockPos(mc.theWorld, blockHit);
                                hoverPreviewProto = proto;
                            } else if (hoveredExisting != null && origin != null && dir != null) {
                                ProjectionManager.ProjectionRayHit ghostHit = ProjectionManager.get()
                                        .raycastProjectionWithFace(activeDim, origin.x, origin.y, origin.z,
                                                dir.x, dir.y, dir.z, 192.0D);
                                if (ghostHit != null && ghostHit.hitFace != null) {
                                    BlockPos3 adj = ghostHit.projection.pos.offset(
                                            ghostHit.hitFace.offsetX, ghostHit.hitFace.offsetY, ghostHit.hitFace.offsetZ);
                                    if (ProjectionManager.get().getProjection(activeDim, adj) == null) {
                                        hoverPreviewPos = adj;
                                        hoverPreviewProto = proto;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else if (binding != null) {
            RegionDrawDraft draft = binding.draft();
            machineIo = draft.machineIo;
            areaBox = binding.area();
            toolPreviewKind = ProjectionMath.resolveToolPreviewKind("REGION", false, false, draft.previewColorKind());
            BlockPos3 hover = binding.hover();
            if (hover != null) {
                hasToolHoverSolid = true;
                toolHoverX = hover.x;
                toolHoverY = hover.y;
                toolHoverZ = hover.z;
            }
        } else if (unified != null) {
            machines = unified.draft().showMachineOverlay();
        }

        // 两种视角共用半透明填充、角点描边和确认前的高亮顶框。
        if (isAreaPreviewTool(toolPreviewKind) && areaBox != null && !areaBox.isIdle()) {
            hasAreaBox = true;
            areaCornerA = areaBox.getCornerA();
            if (areaBox.isReady()) {
                areaIsReady = true;
                areaMinX = areaBox.getMinX();
                areaMinY = areaBox.getMinY();
                areaMinZ = areaBox.getMinZ();
                areaMaxX = areaBox.getMaxX();
                areaMaxY = areaBox.getMaxY();
                areaMaxZ = areaBox.getMaxZ();
            } else if (areaCornerA != null) {
                int liveBx = hasToolHoverSolid ? toolHoverX : areaCornerA.x;
                int liveBy = hasToolHoverSolid ? toolHoverY : areaCornerA.y;
                int liveBz = hasToolHoverSolid ? toolHoverZ : areaCornerA.z;
                areaMinX = Math.min(areaCornerA.x, liveBx);
                areaMinY = Math.min(areaCornerA.y, liveBy);
                areaMinZ = Math.min(areaCornerA.z, liveBz);
                areaMaxX = Math.max(areaCornerA.x, liveBx);
                areaMaxY = Math.max(areaCornerA.y, liveBy);
                areaMaxZ = Math.max(areaCornerA.z, liveBz);
            }
        }

        boolean hasToolOverlay = hasAreaBox
                || (toolPreviewKind != ProjectionMath.ToolPreviewKind.NONE
                && toolPreviewKind != ProjectionMath.ToolPreviewKind.PLACEMENT_CYAN
                && hasToolHoverSolid);

        if (located != null && (located.worldId != worldId || located.dimension != activeDim
                || Minecraft.getSystemTime() >= located.until)) located = null;
        boolean showAccess = located == null && com.gtnhrts.RtsConfig.showAccessOverlay;
        List<DemolitionManager.DemolitionTarget> demolitions = this.frameDemolitions;
        DemolitionManager.get().copyTargetsTo(activeDim, demolitions);
        if (showAccess) refreshAccessOverlay(machines);
        List<ProductionLine> productionLines = ProductionLineStore.get().getAllLines();
        List<StorageAccessConfig.WorkArea> workAreas =
                showAccess && (mc.currentScreen instanceof BuilderScreen || binding != null || unified != null)
                        ? activeWorkAreas : List.of();

        if (projections.isEmpty() && hoverPreviewPos == null && activeMbPreview == null && !hasToolOverlay
                && demolitions.isEmpty() && located == null
                && (!showAccess || (passiveOverlay.isEmpty() && deniedOverlay.isEmpty() && allowedOverlay.isEmpty()))
                && workAreas.isEmpty() && productionLines.isEmpty() && machineIo == null && unified == null) {
            return;
        }

        double vx = RenderManager.renderPosX;
        double vy = RenderManager.renderPosY;
        double vz = RenderManager.renderPosZ;
        BlockPos3 activeTarget = ProjectionManager.get().getActiveTargetPos();
        BlockPos3 activeDemolitionTarget = DemolitionManager.get().getActiveTargetPos();

        double pulse = 0.5 + 0.5 * Math.sin(System.currentTimeMillis() / 220.0);

        // 第 0 遍（Pass 0）：通过 RTS LegacyGhostBlockRenderer 渲染真实 3D 半透明方块模型（严格仅限放置类虚影！）
        for (int i = 0, n = projections.size(); i < n; i++) {
            GhostProjection p = projections.get(i);
            boolean isActive = p.pos.equals(activeTarget)
                    || p.getStatus() == GhostProjection.Status.CRAFTING
                    || p.getStatus() == GhostProjection.Status.FETCHING
                    || p.getStatus() == GhostProjection.Status.PLACING;
            float modelScale = isActive ? (float) (0.91 + 0.04 * pulse) : 0.92F;
            float modelAlpha = isActive ? 0.52F : 0.38F;
            BlockState animState = getCachedGhostState(p);
            BlockPos renderPos = getCachedGhostPos(p);
            LegacyGhostBlockRenderer.renderAt(mc, animState, renderPos, modelAlpha, modelScale);
        }
        if (toolPreviewKind == ProjectionMath.ToolPreviewKind.PLACEMENT_CYAN
                && hoverPreviewPos != null && hoverPreviewProto != null) {
            BlockState previewState = getCachedHoverState(hoverPreviewProto);
            BlockPos previewPos = getCachedHoverPos(hoverPreviewPos.x, hoverPreviewPos.y, hoverPreviewPos.z);
            LegacyGhostBlockRenderer.renderAt(mc, previewState, previewPos,
                    (float) (0.36 + 0.12 * pulse), 0.94F);
        }

        GL11.glPushMatrix();
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_LINE_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glTranslated(-vx, -vy, -vz);

        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDepthMask(false);

        // 第 1 遍（Pass 1）：渲染半透明色块填充面
        Tessellator tess = Tessellator.instance;
        tess.startDrawingQuads();
        for (int i = 0, n = projections.size(); i < n; i++) {
            GhostProjection p = projections.get(i);
            boolean isActive = p.pos.equals(activeTarget);
            boolean isHovered = hoveredExisting != null && p.pos.equals(hoveredExisting.pos);
            float[] rgb = colorFor(p.getStatus());
            float alpha = isHovered
                    ? (float) (0.30 + 0.12 * pulse)
                    : (isActive ? (float) (0.28 + 0.16 * pulse) : 0.22F);
            double pad = 0.015;
            addFilledBox(tess,
                    p.pos.x + pad, p.pos.y + pad, p.pos.z + pad,
                    p.pos.x + 1.0 - pad, p.pos.y + 1.0 - pad, p.pos.z + 1.0 - pad,
                    rgb[0], rgb[1], rgb[2], alpha);

            ForgeDirection facing = p.getDesiredFacing();
            if (isValidFacing(facing)) {
                addFrontFacePanel(tess, p.pos.x, p.pos.y, p.pos.z, facing,
                        1.00F, 0.94F, 0.45F, isHovered ? 0.56F : 0.40F);
            }
        }
        // 青色单格放置悬停预览，或完整多方块结构全息预览
        if (toolPreviewKind == ProjectionMath.ToolPreviewKind.PLACEMENT_CYAN
                && activeMbPreview != null && activeMbAnchor != null) {
            int liftY = activeMbPreview.recommendedLiftY();
            int faceOrd = MultiblockStructureExtractor.PureMath.rotateFacing(
                    ForgeDirection.NORTH.ordinal(), activeMbRotSteps);
            ForgeDirection mbFacing = (faceOrd >= 0 && faceOrd < ForgeDirection.VALID_DIRECTIONS.length)
                    ? ForgeDirection.VALID_DIRECTIONS[faceOrd] : ForgeDirection.NORTH;
            List<MultiblockStructureExtractor.BlockSpec> mbBlocks = activeMbPreview.blocks;
            for (int i = 0, n = mbBlocks.size(); i < n; i++) {
                MultiblockStructureExtractor.BlockSpec sp = mbBlocks.get(i);
                int bpx = activeMbAnchor.x + ProjectionMath.rotateOffsetX(sp.dx, sp.dz, activeMbRotSteps);
                int bpy = activeMbAnchor.y + liftY + sp.dy;
                int bpz = activeMbAnchor.z + ProjectionMath.rotateOffsetZ(sp.dx, sp.dz, activeMbRotSteps);
                double pad = 0.02;
                float r = sp.isController ? 1.00F : (sp.isOptionalHatch ? 1.00F : 0.30F);
                float g = sp.isController ? 0.85F : (sp.isOptionalHatch ? 0.65F : 0.88F);
                float b = sp.isController ? 0.25F : (sp.isOptionalHatch ? 0.20F : 1.00F);
                float a = sp.isController ? (float) (0.34 + 0.14 * pulse) : (float) (0.18 + 0.08 * pulse);
                addFilledBox(tess, bpx + pad, bpy + pad, bpz + pad,
                        bpx + 1.0 - pad, bpy + 1.0 - pad, bpz + 1.0 - pad, r, g, b, a);
                if (sp.isController && isValidFacing(mbFacing)) {
                    addFrontFacePanel(tess, bpx, bpy, bpz, mbFacing, 1.00F, 0.90F, 0.28F, (float) (0.45 + 0.15 * pulse));
                }
            }
        } else if (toolPreviewKind == ProjectionMath.ToolPreviewKind.PLACEMENT_CYAN && hoverPreviewPos != null) {
            float previewAlpha = (float) (0.16 + 0.10 * pulse);
            double pad = 0.02;
            addFilledBox(tess,
                    hoverPreviewPos.x + pad, hoverPreviewPos.y + pad, hoverPreviewPos.z + pad,
                    hoverPreviewPos.x + 1.0 - pad, hoverPreviewPos.y + 1.0 - pad, hoverPreviewPos.z + 1.0 - pad,
                    0.35F, 0.92F, 1.00F, previewAlpha);
            if (ProjectionMath.shouldRenderFacingArrow(toolPreviewKind) && isValidFacing(hoverPreviewFacing)) {
                addFrontFacePanel(tess, hoverPreviewPos.x, hoverPreviewPos.y, hoverPreviewPos.z, hoverPreviewFacing,
                        1.00F, 0.88F, 0.28F, (float) (0.42 + 0.14 * pulse));
            }
        }
        // 非放置类活动工具叠加层（拆除红 / 蓝图蓝 / 剖切琥珀橙 / 区域 / 扳手 / 导航）
        if (hasToolOverlay) {
            float[] rgb = previewColorFor(toolPreviewKind);
            if (hasAreaBox) {
                float fillAlpha = areaIsReady ? (float) (0.18 + 0.08 * pulse) : 0.14F;
                addFilledBox(tess,
                        areaMinX - 0.015, areaMinY - 0.015, areaMinZ - 0.015,
                        areaMaxX + 1.015, areaMaxY + 1.015, areaMaxZ + 1.015,
                        rgb[0], rgb[1], rgb[2], fillAlpha);
                if (!areaIsReady && areaCornerA != null) {
                    addFilledBox(tess,
                            areaCornerA.x - 0.02, areaCornerA.y - 0.02, areaCornerA.z - 0.02,
                            areaCornerA.x + 1.02, areaCornerA.y + 1.02, areaCornerA.z + 1.02,
                            rgb[0], rgb[1], rgb[2], 0.30F);
                }
            } else if (hasToolHoverSolid && !storageCursor) {
                boolean isLightweight = toolPreviewKind == ProjectionMath.ToolPreviewKind.WRENCH_GOLD
                        || toolPreviewKind == ProjectionMath.ToolPreviewKind.NAV_BLUE;
                float fillAlpha = isLightweight
                        ? 0.09F
                        : (toolPreviewKind == ProjectionMath.ToolPreviewKind.DEMOLISH_RED
                                ? (float) (0.24 + 0.12 * pulse)
                                : (float) (0.18 + 0.08 * pulse));
                addFilledBox(tess,
                        toolHoverX - 0.012, toolHoverY - 0.012, toolHoverZ - 0.012,
                        toolHoverX + 1.012, toolHoverY + 1.012, toolHoverZ + 1.012,
                        rgb[0], rgb[1], rgb[2], fillAlpha);
            }
        }

        if (showAccess) {
            addAccessFill(tess, passiveOverlay, 0.98F, 0.42F, 0.14F);
            addAccessFill(tess, deniedOverlay, 0.96F, 0.18F, 0.20F);
            addAccessFill(tess, allowedOverlay, 0.15F, 0.92F, 0.45F);
        }
        for (int i = 0; i < workAreas.size(); i++) {
            StorageAccessConfig.WorkArea area = workAreas.get(i);
            PassiveBlacklistStore.Region r = area.region();
            float[] rgb = workAreaColor(area.scope());
            addFilledBox(tess, r.minX - 0.03, r.minY - 0.03, r.minZ - 0.03,
                    r.maxX + 1.03, r.maxY + 1.03, r.maxZ + 1.03, rgb[0], rgb[1], rgb[2], 0.045F);
        }
        // 第 1d 遍：产线 3D 锁定区域（与 2D 路由 6 的 ProductionLineStore 实时同步！）
        for (int i = 0, n = productionLines.size(); i < n; i++) {
            ProductionLine line = productionLines.get(i);
            if (line == null || !line.enabled) continue;
            float[] lrgb = productionLineColor(line.mode);
            if (line.region != null) {
                PassiveBlacklistStore.Region r = line.region;
                addFilledBox(tess, r.minX - 0.025, r.minY - 0.025, r.minZ - 0.025,
                        r.maxX + 1.025, r.maxY + 1.025, r.maxZ + 1.025,
                        lrgb[0], lrgb[1], lrgb[2], 0.10F);
            }
            if (line.machinePos != null) {
                BlockPos3 mp = line.machinePos;
                addFilledBox(tess, mp.x - 0.012, mp.y - 0.012, mp.z - 0.012,
                        mp.x + 1.012, mp.y + 1.012, mp.z + 1.012,
                        lrgb[0], lrgb[1], lrgb[2], 0.18F);
            }
        }
        // 第 1e 遍：待执行精准拆除目标的深红/琥珀色高亮填充
        for (int i = 0, n = demolitions.size(); i < n; i++) {
            DemolitionManager.DemolitionTarget dt = demolitions.get(i);
            boolean isActiveDem = dt.pos.equals(activeDemolitionTarget);
            float r = isActiveDem ? 1.00F : 0.96F;
            float g = isActiveDem ? 0.56F : 0.20F;
            float b = isActiveDem ? 0.12F : 0.22F;
            float a = isActiveDem ? (float) (0.28 + 0.14 * pulse) : 0.22F;
            addFilledBox(tess, dt.pos.x - 0.008, dt.pos.y - 0.008, dt.pos.z - 0.008,
                    dt.pos.x + 1.008, dt.pos.y + 1.008, dt.pos.z + 1.008, r, g, b, a);
        }
        // 第 1f 遍：统一世界点选（机器 / 外置 IO / 仓储 / 区域与保护 / 多方块）半透明填充
        if (unified != null) {
            renderUnifiedFill(tess, unified, pulse);
        }
        tess.draw();
        GL11.glLineWidth(2.4F);
        tess.startDrawing(GL11.GL_LINES);
        for (int i = 0; i < workAreas.size(); i++) {
            StorageAccessConfig.WorkArea area = workAreas.get(i);
            PassiveBlacklistStore.Region r = area.region();
            float[] rgb = workAreaColor(area.scope());
            addWireBox(tess, r.minX - 0.03, r.minY - 0.03, r.minZ - 0.03,
                    r.maxX + 1.03, r.maxY + 1.03, r.maxZ + 1.03, rgb[0], rgb[1], rgb[2], 0.90F);
        }
        if (showAccess) {
            addAccessOutline(tess, passiveOverlay, 1.00F, 0.48F, 0.18F);
            addAccessOutline(tess, deniedOverlay, 1.00F, 0.22F, 0.24F);
            addAccessOutline(tess, allowedOverlay, 0.22F, 1.00F, 0.55F);
        }
        for (int i = 0, n = productionLines.size(); i < n; i++) {
            ProductionLine line = productionLines.get(i);
            if (line == null || !line.enabled) continue;
            float[] lrgb = productionLineColor(line.mode);
            if (line.region != null) {
                PassiveBlacklistStore.Region r = line.region;
                addWireBox(tess, r.minX - 0.025, r.minY - 0.025, r.minZ - 0.025,
                        r.maxX + 1.025, r.maxY + 1.025, r.maxZ + 1.025,
                        lrgb[0], lrgb[1], lrgb[2], 0.90F);
            }
            if (line.machinePos != null) {
                BlockPos3 mp = line.machinePos;
                addWireBox(tess, mp.x - 0.012, mp.y - 0.012, mp.z - 0.012,
                        mp.x + 1.012, mp.y + 1.012, mp.z + 1.012,
                        lrgb[0], lrgb[1], lrgb[2], 0.95F);
            }
            if (line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY && machineIo == null) {
                for (ProductionLine.PortBinding input : line.inputPorts) {
                    if (!input.isAe2()) drawIoPoint(tess, input.pos, MachineIoDraft.Point.INPUT);
                }
                for (ProductionLine.PortBinding output : line.outputPorts) {
                    if (!output.isAe2()) drawIoPoint(tess, output.pos, MachineIoDraft.Point.OUTPUT);
                }
            }
        }
        if (machineIo != null) {
            for (MachineIoDraft.Point point : MachineIoDraft.Point.values()) {
                drawIoPoint(tess, machineIo.pos(point), point);
            }
        }
        if (unified != null) {
            renderUnifiedWire(tess, unified);
        }
        for (int i = 0, n = demolitions.size(); i < n; i++) {
            DemolitionManager.DemolitionTarget dt = demolitions.get(i);
            boolean isActiveDem = dt.pos.equals(activeDemolitionTarget);
            float r = 1.00F;
            float g = isActiveDem ? 0.72F : 0.22F;
            float b = isActiveDem ? 0.22F : 0.22F;
            if (isActiveDem) b = 0.15F;
            addWireBox(tess, dt.pos.x - 0.008, dt.pos.y - 0.008, dt.pos.z - 0.008,
                    dt.pos.x + 1.008, dt.pos.y + 1.008, dt.pos.z + 1.008, r, g, b, isActiveDem ? 1.00F : 0.88F);
        }
        for (int i = 0, n = projections.size(); i < n; i++) {
            GhostProjection p = projections.get(i);
            boolean isActive = p.pos.equals(activeTarget);
            boolean isHovered = hoveredExisting != null && p.pos.equals(hoveredExisting.pos);
            float[] rgb = isHovered ? RGB_HOVERED_WIRE : colorFor(p.getStatus());
            float alpha = (isHovered || isActive) ? 0.98F : 0.82F;
            double pad = isHovered ? 0.002 : 0.008;
            addWireBox(tess,
                    p.pos.x + pad, p.pos.y + pad, p.pos.z + pad,
                    p.pos.x + 1.0 - pad, p.pos.y + 1.0 - pad, p.pos.z + 1.0 - pad,
                    rgb[0], rgb[1], rgb[2], alpha);
            if (isHovered || isActive) {
                addAccentCornerBrackets3D(tess, p.pos.x, p.pos.y, p.pos.z, p.pos.x + 1.0, p.pos.y + 1.0, p.pos.z + 1.0);
            }

            ForgeDirection facing = p.getDesiredFacing();
            if (isValidFacing(facing)) {
                addFrontFacePointer(tess, p.pos.x, p.pos.y, p.pos.z, facing, 1.0F, 0.92F, 0.35F, 0.95F);
            }
        }
        if (toolPreviewKind == ProjectionMath.ToolPreviewKind.PLACEMENT_CYAN
                && activeMbPreview != null && activeMbAnchor != null) {
            int liftY = activeMbPreview.recommendedLiftY();
            int faceOrd = MultiblockStructureExtractor.PureMath.rotateFacing(
                    ForgeDirection.NORTH.ordinal(), activeMbRotSteps);
            ForgeDirection mbFacing = (faceOrd >= 0 && faceOrd < ForgeDirection.VALID_DIRECTIONS.length)
                    ? ForgeDirection.VALID_DIRECTIONS[faceOrd] : ForgeDirection.NORTH;
            List<MultiblockStructureExtractor.BlockSpec> mbBlocks = activeMbPreview.blocks;
            for (int i = 0, n = mbBlocks.size(); i < n; i++) {
                MultiblockStructureExtractor.BlockSpec sp = mbBlocks.get(i);
                int bpx = activeMbAnchor.x + ProjectionMath.rotateOffsetX(sp.dx, sp.dz, activeMbRotSteps);
                int bpy = activeMbAnchor.y + liftY + sp.dy;
                int bpz = activeMbAnchor.z + ProjectionMath.rotateOffsetZ(sp.dx, sp.dz, activeMbRotSteps);
                double pad = 0.008;
                float r = sp.isController ? 1.00F : (sp.isOptionalHatch ? 1.00F : 0.60F);
                float g = sp.isController ? 0.90F : (sp.isOptionalHatch ? 0.72F : 0.96F);
                float b = sp.isController ? 0.30F : (sp.isOptionalHatch ? 0.24F : 1.00F);
                addWireBox(tess, bpx + pad, bpy + pad, bpz + pad,
                        bpx + 1.0 - pad, bpy + 1.0 - pad, bpz + 1.0 - pad,
                        r, g, b, sp.isController ? 1.0F : 0.84F);
                if (sp.isController && isValidFacing(mbFacing)) {
                    addFrontFacePointer(tess, bpx, bpy, bpz, mbFacing, 1.0F, 0.92F, 0.25F, 1.0F);
                }
            }
        } else if (toolPreviewKind == ProjectionMath.ToolPreviewKind.PLACEMENT_CYAN && hoverPreviewPos != null) {
            double pad = 0.005;
            addWireBox(tess,
                    hoverPreviewPos.x + pad, hoverPreviewPos.y + pad, hoverPreviewPos.z + pad,
                    hoverPreviewPos.x + 1.0 - pad, hoverPreviewPos.y + 1.0 - pad, hoverPreviewPos.z + 1.0 - pad,
                    0.75F, 0.98F, 1.00F, 0.95F);
            addAccentCornerBrackets3D(tess, hoverPreviewPos.x, hoverPreviewPos.y, hoverPreviewPos.z,
                    hoverPreviewPos.x + 1.0, hoverPreviewPos.y + 1.0, hoverPreviewPos.z + 1.0);
            if (ProjectionMath.shouldRenderFacingArrow(toolPreviewKind) && isValidFacing(hoverPreviewFacing)) {
                addFrontFacePointer(tess, hoverPreviewPos.x, hoverPreviewPos.y, hoverPreviewPos.z,
                        hoverPreviewFacing, 1.0F, 0.90F, 0.25F, 1.0F);
            }
        }
        if (hasToolOverlay) {
            float[] rgb = previewColorFor(toolPreviewKind);
            if (hasAreaBox) {
                addWireBox(tess,
                        areaMinX - 0.015, areaMinY - 0.015, areaMinZ - 0.015,
                        areaMaxX + 1.015, areaMaxY + 1.015, areaMaxZ + 1.015,
                        rgb[0], rgb[1], rgb[2], 0.98F);
                addBoxEdgeTicks(tess,
                        areaMinX - 0.015, areaMinY - 0.015, areaMinZ - 0.015,
                        areaMaxX + 1.015, areaMaxY + 1.015, areaMaxZ + 1.015,
                        rgb[0], rgb[1], rgb[2], 0.95F);
                // 当选区处于 READY 就绪态时在顶面绘制高亮内边框，使滚轮调节高度的视觉反馈一目了然！
                if (areaIsReady) {
                    double ty = areaMaxY + 1.022;
                    addHorizontalRing(tess, areaMinX - 0.02, areaMinZ - 0.02,
                            areaMaxX + 1.02, areaMaxZ + 1.02, ty,
                            Math.min(1.0F, rgb[0] + 0.18F),
                            Math.min(1.0F, rgb[1] + 0.18F),
                            Math.min(1.0F, rgb[2] + 0.18F), 1.0F);
                } else if (areaCornerA != null) {
                    addWireBox(tess,
                            areaCornerA.x - 0.02, areaCornerA.y - 0.02, areaCornerA.z - 0.02,
                            areaCornerA.x + 1.02, areaCornerA.y + 1.02, areaCornerA.z + 1.02,
                            1.0F, 1.0F, 1.0F, 0.92F);
                }
            } else if (hasToolHoverSolid && storageCursor) {
                addWireBox(tess,
                        toolHoverX - 0.03, toolHoverY - 0.03, toolHoverZ - 0.03,
                        toolHoverX + 1.03, toolHoverY + 1.03, toolHoverZ + 1.03,
                        1.0F, 1.0F, 1.0F, 0.96F);
                addAccentCornerBrackets3D(tess, toolHoverX, toolHoverY, toolHoverZ,
                        toolHoverX + 1.0, toolHoverY + 1.0, toolHoverZ + 1.0);
            } else if (hasToolHoverSolid) {
                addWireBox(tess,
                        toolHoverX - 0.012, toolHoverY - 0.012, toolHoverZ - 0.012,
                        toolHoverX + 1.012, toolHoverY + 1.012, toolHoverZ + 1.012,
                        rgb[0], rgb[1], rgb[2], 0.96F);
                if (toolPreviewKind != ProjectionMath.ToolPreviewKind.DEMOLISH_RED
                        && toolPreviewKind != ProjectionMath.ToolPreviewKind.REGION_REMOVE_RED) {
                    addAccentCornerBrackets3D(tess, toolHoverX, toolHoverY, toolHoverZ,
                            toolHoverX + 1.0, toolHoverY + 1.0, toolHoverZ + 1.0);
                }
            }
        }
        tess.draw();

        if (located != null) {
            PassiveBlacklistStore.Region r = located.bounds;
            float red = located.allowed ? 0.15F : 1F, green = located.allowed ? 1F : 0.18F;
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            tess.startDrawingQuads();
            addFilledBox(tess, r.minX - .04, r.minY - .04, r.minZ - .04,
                    r.maxX + 1.04, r.maxY + 1.04, r.maxZ + 1.04, red, green, .32F, (float) (.08 + .08 * pulse));
            tess.draw();
            GL11.glLineWidth(3F);
            tess.startDrawing(GL11.GL_LINES);
            addWireBox(tess, r.minX - .04, r.minY - .04, r.minZ - .04,
                    r.maxX + 1.04, r.maxY + 1.04, r.maxZ + 1.04, red, green, .32F, 1F);
            tess.draw();
        }
        GL11.glDepthMask(true);
        GL11.glPopAttrib();
        GL11.glPopMatrix();
    }

    private BlockPos getCachedGhostPos(GhostProjection p) {
        BlockPos pos = ghostBlockPosCache.get(p);
        if (pos == null) {
            pos = new BlockPos(p.pos.x, p.pos.y, p.pos.z);
            ghostBlockPosCache.put(p, pos);
        }
        return pos;
    }

    private BlockState getCachedGhostState(GhostProjection p) {
        BlockState st = ghostBlockStateCache.get(p);
        if (st == null) {
            st = ProjectionManager.blockStateForAnimation(p.prototype);
            ghostBlockStateCache.put(p, st);
        }
        return st;
    }

    private BlockPos getCachedHoverPos(int x, int y, int z) {
        if (cachedHoverBlockPos == null || x != cachedHoverPosX || y != cachedHoverPosY || z != cachedHoverPosZ) {
            cachedHoverPosX = x;
            cachedHoverPosY = y;
            cachedHoverPosZ = z;
            cachedHoverBlockPos = new BlockPos(x, y, z);
        }
        return cachedHoverBlockPos;
    }

    private BlockState getCachedHoverState(ItemStack proto) {
        net.minecraft.item.Item item = proto.getItem();
        int dmg = proto.getItemDamage();
        if (cachedHoverBlockState == null || item != cachedHoverItem || dmg != cachedHoverDamage) {
            cachedHoverItem = item;
            cachedHoverDamage = dmg;
            cachedHoverBlockState = ProjectionManager.blockStateForAnimation(proto);
        }
        return cachedHoverBlockState;
    }

    private static boolean isAreaPreviewTool(ProjectionMath.ToolPreviewKind kind) {
        return kind == ProjectionMath.ToolPreviewKind.DEMOLISH_RED
                || kind == ProjectionMath.ToolPreviewKind.BLUEPRINT_CAPTURE_BLUE
                || kind == ProjectionMath.ToolPreviewKind.CULLING_AMBER
                || kind == ProjectionMath.ToolPreviewKind.REGION_RESTORE_GREEN
                || kind == ProjectionMath.ToolPreviewKind.REGION_REMOVE_RED
                || kind == ProjectionMath.ToolPreviewKind.REGION_PASSIVE_ORANGE
                || kind == ProjectionMath.ToolPreviewKind.REGION_LINE_PURPLE
                || kind == ProjectionMath.ToolPreviewKind.REGION_WORK_AREA;
    }

    private static float[] workAreaColor(StorageAccessConfig.AreaScope scope) {
        if (scope == StorageAccessConfig.AreaScope.MACHINES) return RGB_WORK_MACHINES;
        if (scope == StorageAccessConfig.AreaScope.STORAGE) return RGB_WORK_STORAGE;
        return RGB_WORK_BOTH;
    }

    private static void drawIoPoint(Tessellator tess, BlockPos3 pos, MachineIoDraft.Point point) {
        if (pos == null) return;
        int rgb = switch (point) {
            case MACHINE -> 0xBC93FF;
            case INPUT -> 0x4BB5FF;
            case OUTPUT -> 0x37E39F;
        };
        addWireBox(tess, pos.x - 0.035, pos.y - 0.035, pos.z - 0.035,
                pos.x + 1.035, pos.y + 1.035, pos.z + 1.035,
                (rgb >> 16) / 255F, ((rgb >> 8) & 255) / 255F, (rgb & 255) / 255F, 1F);
    }

    private static void renderUnifiedFill(Tessellator tess, WorldBinding.UnifiedPreview preview, double pulse) {
        UnifiedBindDraft draft = preview.draft();
        BlockPos3 hover = preview.hover();
        int modeRgb = draft.flightZone() ? 0xFFAC38 : draft.mode().rgb;
        float mr = ((modeRgb >> 16) & 255) / 255F;
        float mg = ((modeRgb >> 8) & 255) / 255F;
        float mb = (modeRgb & 255) / 255F;
        switch (draft.context()) {
            case MACHINES -> {
                int machineColor = draft.hasExternalIo() ? 0xBC93FF : modeRgb;
                for (BlockPos3 p : draft.selectedMachines()) addBlockFill(tess, p, machineColor, 0.24F);
                for (UnifiedBindDraft.BlockEndpoint e : draft.ioInputs()) addBlockFill(tess, e.pos(), 0x4BB5FF, 0.26F);
                for (UnifiedBindDraft.BlockEndpoint e : draft.ioOutputs()) addBlockFill(tess, e.pos(), 0x37E39F, 0.26F);
                if (hover != null) addBlockFill(tess, hover, modeRgb, (float) (0.16 + 0.08 * pulse));
            }
            case STORAGE -> {
                for (BlockPos3 p : draft.storages()) addBlockFill(tess, p, modeRgb, 0.24F);
                if (hover != null) addBlockFill(tess, hover, modeRgb, (float) (0.14 + 0.08 * pulse));
            }
            case AREAS -> {
                AreaBoxSelection area = draft.area;
                if (area.isReady()) {
                    addFilledBox(tess, area.getMinX() - 0.015, area.getMinY() - 0.015, area.getMinZ() - 0.015,
                            area.getMaxX() + 1.015, area.getMaxY() + 1.015, area.getMaxZ() + 1.015,
                            mr, mg, mb, (float) (0.16 + 0.08 * pulse));
                    if (draft.flightZone()) {
                        // 顶面与底面单独着色。即使从正上方看也能分辨地面投影和正在移动的顶面。
                        double y = area.getMaxY() + 1.025;
                        addFilledBox(tess, area.getMinX(), y, area.getMinZ(), area.getMaxX() + 1, y + .015,
                                area.getMaxZ() + 1, 1f, .68f, .16f, .20f);
                        double floor = area.getMinY() + 1.025;
                        addFilledBox(tess, area.getMinX(), floor, area.getMinZ(), area.getMaxX() + 1, floor + .015,
                                area.getMaxZ() + 1, .16f, .77f, 1f, .20f);
                    }
                } else if (area.getCornerA() != null) {
                    BlockPos3 a = area.getCornerA();
                    BlockPos3 b = hover != null ? hover : a;
                    addFilledBox(tess, Math.min(a.x, b.x) - 0.015, Math.min(a.y, b.y) - 0.015, Math.min(a.z, b.z) - 0.015,
                            Math.max(a.x, b.x) + 1.015, draft.previewTop(a.y, b.y) + 1.015, Math.max(a.z, b.z) + 1.015,
                            mr, mg, mb, 0.14F);
                    addBlockFill(tess, a, modeRgb, 0.30F);
                } else if (hover != null) {
                    addBlockFill(tess, hover, modeRgb, (float) (0.16 + 0.08 * pulse));
                }
            }
            case MULTIBLOCK -> {
                for (BlockPos3 c : draft.mbControllers().keySet()) {
                    addBlockFill(tess, c, draft.mbControllerReady(c) ? 0x37E39F : 0xFFC84A, 0.28F);
                }
                for (Map.Entry<BlockPos3, MultiblockBinding.Port> e : draft.mbPorts().entrySet()) {
                    addBlockFill(tess, e.getKey(), portColor(e.getValue().kind()), 0.26F);
                }
                if (hover != null) addBlockFill(tess, hover, modeRgb, (float) (0.16 + 0.08 * pulse));
            }
        }
    }

    private static void renderUnifiedWire(Tessellator tess, WorldBinding.UnifiedPreview preview) {
        UnifiedBindDraft draft = preview.draft();
        BlockPos3 hover = preview.hover();
        int modeRgb = draft.flightZone() ? 0xFFAC38 : draft.mode().rgb;
        switch (draft.context()) {
            case MACHINES -> {
                int machineColor = draft.hasExternalIo() ? 0xBC93FF : modeRgb;
                for (BlockPos3 p : draft.selectedMachines()) addBlockWire(tess, p, machineColor, 0.032, 0.98F);
                for (UnifiedBindDraft.BlockEndpoint e : draft.ioInputs()) addBlockWire(tess, e.pos(), 0x4BB5FF, 0.036, 1.0F);
                for (UnifiedBindDraft.BlockEndpoint e : draft.ioOutputs()) addBlockWire(tess, e.pos(), 0x37E39F, 0.036, 1.0F);
                if (hover != null) addBlockWire(tess, hover, modeRgb, 0.02, 0.95F);
            }
            case STORAGE -> {
                for (BlockPos3 p : draft.storages()) addBlockWire(tess, p, modeRgb, 0.032, 0.98F);
                if (hover != null) addBlockWire(tess, hover, modeRgb, 0.02, 0.95F);
            }
            case AREAS -> {
                AreaBoxSelection area = draft.area;
                float mr = ((modeRgb >> 16) & 255) / 255F;
                float mg = ((modeRgb >> 8) & 255) / 255F;
                float mb = (modeRgb & 255) / 255F;
                if (area.isReady()) {
                    addWireBox(tess, area.getMinX() - 0.015, area.getMinY() - 0.015, area.getMinZ() - 0.015,
                            area.getMaxX() + 1.015, area.getMaxY() + 1.015, area.getMaxZ() + 1.015, mr, mg, mb, 0.98F);
                    addBoxEdgeTicks(tess, area.getMinX() - 0.015, area.getMinY() - 0.015, area.getMinZ() - 0.015,
                            area.getMaxX() + 1.015, area.getMaxY() + 1.015, area.getMaxZ() + 1.015, mr, mg, mb, 0.95F);
                    if (draft.flightZone()) {
                        double floorY = area.getMinY() + 1.028;
                        addWireBox(tess, area.getMinX(), floorY, area.getMinZ(), area.getMaxX() + 1, floorY + .025,
                                area.getMaxZ() + 1, .2f, .86f, 1f, 1f);
                    }
                } else if (area.getCornerA() != null) {
                    BlockPos3 a = area.getCornerA();
                    BlockPos3 b = hover != null ? hover : a;
                    double minX = Math.min(a.x, b.x) - 0.015, minY = Math.min(a.y, b.y) - 0.015, minZ = Math.min(a.z, b.z) - 0.015;
                    double maxX = Math.max(a.x, b.x) + 1.015, maxY = draft.previewTop(a.y, b.y) + 1.015, maxZ = Math.max(a.z, b.z) + 1.015;
                    addWireBox(tess, minX, minY, minZ, maxX, maxY, maxZ, mr, mg, mb, 0.96F);
                    addBoxEdgeTicks(tess, minX, minY, minZ, maxX, maxY, maxZ, mr, mg, mb, 0.92F);
                    addBlockWire(tess, a, 0xFFFFFF, 0.024, 0.95F);
                } else if (hover != null) {
                    addBlockWire(tess, hover, modeRgb, 0.02, 0.95F);
                }
            }
            case MULTIBLOCK -> {
                for (BlockPos3 c : draft.mbControllers().keySet()) {
                    addBlockWire(tess, c, draft.mbControllerReady(c) ? 0x37E39F : 0xFFC84A, 0.036, 1.0F);
                }
                for (Map.Entry<BlockPos3, MultiblockBinding.Port> e : draft.mbPorts().entrySet()) {
                    addBlockWire(tess, e.getKey(), portColor(e.getValue().kind()), 0.032, 0.98F);
                }
                if (hover != null) addBlockWire(tess, hover, modeRgb, 0.02, 0.95F);
            }
        }
    }

    private static int portColor(MultiblockBinding.Kind kind) {
        return switch (kind) {
            case ITEM_IN -> 0x4BB5FF;
            case ITEM_OUT -> 0x37E39F;
            case FLUID_IN -> 0x5CE1E6;
            case FLUID_OUT -> 0xFFA94D;
        };
    }

    private static void addBlockFill(Tessellator tess, BlockPos3 pos, int rgb, float alpha) {
        addFilledBox(tess, pos.x - 0.016, pos.y - 0.016, pos.z - 0.016,
                pos.x + 1.016, pos.y + 1.016, pos.z + 1.016,
                ((rgb >> 16) & 255) / 255F, ((rgb >> 8) & 255) / 255F, (rgb & 255) / 255F, alpha);
    }

    private static void addBlockWire(Tessellator tess, BlockPos3 pos, int rgb, double pad, float alpha) {
        addWireBox(tess, pos.x - pad, pos.y - pad, pos.z - pad,
                pos.x + 1.0 + pad, pos.y + 1.0 + pad, pos.z + 1.0 + pad,
                ((rgb >> 16) & 255) / 255F, ((rgb >> 8) & 255) / 255F, (rgb & 255) / 255F, alpha);
        addAccentCornerBrackets3D(tess, pos.x, pos.y, pos.z, pos.x + 1.0, pos.y + 1.0, pos.z + 1.0);
    }

    /** 3D 取景角：选中方块八角每条棱两端各画一段强调色短臂。 */
    private static void addAccentCornerBrackets3D(Tessellator tess,
                                                  double x1, double y1, double z1,
                                                  double x2, double y2, double z2) {
        int acc = CommanderSkin.palette().accent;
        float r = ((acc >> 16) & 255) / 255F;
        float g = ((acc >> 8) & 255) / 255F;
        float b = (acc & 255) / 255F;
        double pad = 0.028;
        double ax1 = x1 - pad, ay1 = y1 - pad, az1 = z1 - pad;
        double ax2 = x2 + pad, ay2 = y2 + pad, az2 = z2 + pad;
        double armX = Math.min(0.24, (ax2 - ax1) * 0.25);
        double armY = Math.min(0.24, (ay2 - ay1) * 0.25);
        double armZ = Math.min(0.24, (az2 - az1) * 0.25);
        tess.setColorRGBA_F(r, g, b, 1.0F);
        double[] xs = { ax1, ax2 };
        double[] ys = { ay1, ay2 };
        double[] zs = { az1, az2 };
        for (int ix = 0; ix < 2; ix++) {
            double cx = xs[ix], dx = ix == 0 ? armX : -armX;
            for (int iy = 0; iy < 2; iy++) {
                double cy = ys[iy], dy = iy == 0 ? armY : -armY;
                for (int iz = 0; iz < 2; iz++) {
                    double cz = zs[iz], dz = iz == 0 ? armZ : -armZ;
                    tess.addVertex(cx, cy, cz); tess.addVertex(cx + dx, cy, cz);
                    tess.addVertex(cx, cy, cz); tess.addVertex(cx, cy + dy, cz);
                    tess.addVertex(cx, cy, cz); tess.addVertex(cx, cy, cz + dz);
                }
            }
        }
    }

    /** 选区盒棱上每 1 格画一个短刻度点（超大选区自动抽稀以保持帧率）。 */
    private static void addBoxEdgeTicks(Tessellator tess,
                                        double x1, double y1, double z1,
                                        double x2, double y2, double z2,
                                        float r, float g, float b, float a) {
        int nx = (int) Math.round(x2 - x1);
        int ny = (int) Math.round(y2 - y1);
        int nz = (int) Math.round(z2 - z1);
        int stepX = nx > 96 ? Math.max(1, nx / 64) : 1;
        int stepY = ny > 96 ? Math.max(1, ny / 64) : 1;
        int stepZ = nz > 96 ? Math.max(1, nz / 64) : 1;
        double tk = 0.08;
        tess.setColorRGBA_F(Math.min(1.0F, r + 0.15F), Math.min(1.0F, g + 0.15F), Math.min(1.0F, b + 0.15F), a);
        for (int i = stepX; i < nx; i += stepX) {
            double x = Math.floor(x1 + 0.5) + i;
            tess.addVertex(x, y1, z1); tess.addVertex(x, y1 + tk, z1);
            tess.addVertex(x, y1, z2); tess.addVertex(x, y1 + tk, z2);
            tess.addVertex(x, y2, z1); tess.addVertex(x, y2 - tk, z1);
            tess.addVertex(x, y2, z2); tess.addVertex(x, y2 - tk, z2);
        }
        for (int i = stepZ; i < nz; i += stepZ) {
            double z = Math.floor(z1 + 0.5) + i;
            tess.addVertex(x1, y1, z); tess.addVertex(x1, y1 + tk, z);
            tess.addVertex(x2, y1, z); tess.addVertex(x2, y1 + tk, z);
            tess.addVertex(x1, y2, z); tess.addVertex(x1, y2 - tk, z);
            tess.addVertex(x2, y2, z); tess.addVertex(x2, y2 - tk, z);
        }
        for (int i = stepY; i < ny; i += stepY) {
            double y = Math.floor(y1 + 0.5) + i;
            tess.addVertex(x1, y, z1); tess.addVertex(x1 + tk, y, z1);
            tess.addVertex(x2, y, z1); tess.addVertex(x2 - tk, y, z1);
            tess.addVertex(x1, y, z2); tess.addVertex(x1 + tk, y, z2);
            tess.addVertex(x2, y, z2); tess.addVertex(x2 - tk, y, z2);
        }
    }

    private static float[] productionLineColor(ProductionLine.Mode mode) {
        if (mode == ProductionLine.Mode.PASSIVE) {
            return RGB_LINE_PASSIVE;
        }
        if (mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) {
            return RGB_LINE_PROXY;
        }
        return RGB_LINE_BLACKBOX;
    }

    private static float[] previewColorFor(ProjectionMath.ToolPreviewKind kind) {
        if (kind == null) return RGB_PREV_CYAN;
        switch (kind) {
            case PLACEMENT_CYAN:         return RGB_PREV_CYAN;
            case DEMOLISH_RED:           return RGB_PREV_DEMOLISH;
            case BLUEPRINT_CAPTURE_BLUE: return RGB_PREV_BLUEPRINT;
            case CULLING_AMBER:          return RGB_PREV_CULLING;
            case REGION_RESTORE_GREEN: return RGB_PREV_RESTORE;
            case REGION_REMOVE_RED:   return RGB_PREV_REMOVE;
            case REGION_PASSIVE_ORANGE:  return RGB_PREV_REG_PAS;
            case REGION_LINE_PURPLE:     return RGB_PREV_REG_LINE;
            case REGION_WORK_AREA:
                RegionDrawDraft draft = RegionDrawDraft.getActive();
                return draft == null ? RGB_WORK_BOTH : workAreaColor(draft.areaScope);
            case WRENCH_GOLD:            return RGB_PREV_WRENCH;
            case NAV_BLUE:               return RGB_PREV_NAV;
            case NONE:
            default:                     return RGB_PREV_NONE;
        }
    }

    private static boolean isValidFacing(ForgeDirection dir) {
        return dir != null && dir != ForgeDirection.UNKNOWN;
    }

    private static float[] colorFor(GhostProjection.Status status) {
        switch (status) {
            case CRAFTING:
            case FETCHING:
                return RGB_STATUS_AMBER;
            case PLACING:
                return RGB_STATUS_EMERALD;
            case FAILED:
                return RGB_STATUS_CRIMSON;
            case DONE:
                return RGB_STATUS_DONE;
            case PENDING:
            default:
                return RGB_STATUS_CYAN;
        }
    }

    /** 在方块的正面（FRONT）绘制柔和发光的内嵌面板，使机器正面朝向一目了然。 */
    private static void addFrontFacePanel(Tessellator tess, int px, int py, int pz, ForgeDirection dir,
                                          float r, float g, float b, float a) {
        double inset = 0.14;
        double out = 0.006;
        double x1 = px + inset, x2 = px + 1.0 - inset;
        double y1 = py + inset, y2 = py + 1.0 - inset;
        double z1 = pz + inset, z2 = pz + 1.0 - inset;
        tess.setColorRGBA_F(r, g, b, a);
        switch (dir) {
            case NORTH: {
                double z = pz - out;
                tess.addVertex(x1, y1, z); tess.addVertex(x1, y2, z);
                tess.addVertex(x2, y2, z); tess.addVertex(x2, y1, z);
                break;
            }
            case SOUTH: {
                double z = pz + 1.0 + out;
                tess.addVertex(x1, y1, z); tess.addVertex(x2, y1, z);
                tess.addVertex(x2, y2, z); tess.addVertex(x1, y2, z);
                break;
            }
            case WEST: {
                double x = px - out;
                tess.addVertex(x, y1, z1); tess.addVertex(x, y1, z2);
                tess.addVertex(x, y2, z2); tess.addVertex(x, y2, z1);
                break;
            }
            case EAST: {
                double x = px + 1.0 + out;
                tess.addVertex(x, y1, z1); tess.addVertex(x, y2, z1);
                tess.addVertex(x, y2, z2); tess.addVertex(x, y1, z2);
                break;
            }
            case UP: {
                double y = py + 1.0 + out;
                tess.addVertex(x1, y, z1); tess.addVertex(x1, y, z2);
                tess.addVertex(x2, y, z2); tess.addVertex(x2, y, z1);
                break;
            }
            case DOWN: {
                double y = py - out;
                tess.addVertex(x1, y, z1); tess.addVertex(x2, y, z1);
                tess.addVertex(x2, y, z2); tess.addVertex(x1, y, z2);
                break;
            }
            default:
                break;
        }
    }

    /**
     * 在方块的朝向面正中央绘制唯一向外指出的方向指示箭头
     * （水平朝向时绝不在顶面额外绘制重复的辅助箭头）。
     */
    private void addFrontFacePointer(Tessellator tess, int px, int py, int pz, ForgeDirection dir,
                                     float r, float g, float b, float a) {
        int count = ProjectionMath.computeFacingFaceArrowSegments(
                px, py, pz, dir.offsetX, dir.offsetY, dir.offsetZ, arrowSegsBuf);
        if (count == 0) {
            return;
        }
        tess.setColorRGBA_F(r, g, b, a);
        for (int i = 0; i < count; i += 6) {
            tess.addVertex(arrowSegsBuf[i], arrowSegsBuf[i + 1], arrowSegsBuf[i + 2]);
            tess.addVertex(arrowSegsBuf[i + 3], arrowSegsBuf[i + 4], arrowSegsBuf[i + 5]);
        }
    }

    /** 按设备类型显示存档中的限制和保护。切换工具、世界或修改标记时才重算。 */
    private void refreshAccessOverlay(boolean machines) {
        StorageAccessConfig config = StorageAccessConfig.get();
        int revision = config.getRevision();
        if (accessRevision == revision && machineOverlay == machines) return;

        PassiveBlacklistStore passive = PassiveBlacklistStore.get();
        passiveOverlay = AccessOverlayMesh.build(passive.getBlockedPositions(), passive.getBlockedRegions());
        var removed = new java.util.LinkedHashSet<>(config.removedPositions(!machines));
        removed.addAll(machines ? config.machineMarks(MachineRule.BLACKLIST) : config.getBlacklistPositions());
        var regions = new java.util.ArrayList<PassiveBlacklistStore.Region>();
        for (var area : config.removedAreaRules()) {
            if (area.enabled() && (machines ? !area.storage() : !area.allowFetch() || !area.allowDeposit()))
                regions.add(area.region());
        }
        regions.addAll(machines ? config.machineRegions(MachineRule.BLACKLIST) : config.getBlacklistRegions());
        AccessOverlayMesh.Pair overlay = machines
                ? AccessOverlayMesh.buildPair(config.machineMarks(MachineRule.WHITELIST),
                        config.machineRegions(MachineRule.WHITELIST), removed, regions)
                : AccessOverlayMesh.buildPair(config.getWhitelistPositions(), config.getWhitelistRegions(), removed, regions);
        allowedOverlay = overlay.allowed();
        deniedOverlay = overlay.denied();
        activeWorkAreas = config.getWorkAreas().stream().filter(StorageAccessConfig.WorkArea::enabled).toList();
        accessRevision = revision;
        machineOverlay = machines;
    }

    private static void addAccessFill(Tessellator tess, AccessOverlayMesh mesh, float red, float green, float blue) {
        if (mesh.isEmpty()) return;
        tess.setColorRGBA_F(red, green, blue, 0.045F);
        for (int i = 0; i < mesh.faces().size(); i++) {
            AccessOverlayMesh.Face face = mesh.faces().get(i);
            addAccessVertex(tess, face, face.u0(), face.v0());
            addAccessVertex(tess, face, face.u1(), face.v0());
            addAccessVertex(tess, face, face.u1(), face.v1());
            addAccessVertex(tess, face, face.u0(), face.v1());
        }
    }

    private static void addAccessOutline(Tessellator tess, AccessOverlayMesh mesh, float red, float green, float blue) {
        if (mesh.isEmpty()) return;
        tess.setColorRGBA_F(red, green, blue, 0.42F);
        for (int i = 0; i < mesh.faces().size(); i++) {
            AccessOverlayMesh.Face face = mesh.faces().get(i);
            if (face.bottomEdge()) {
                addAccessVertex(tess, face, face.u0(), face.v0());
                addAccessVertex(tess, face, face.u1(), face.v0());
            }
            if (face.topEdge()) {
                addAccessVertex(tess, face, face.u0(), face.v1());
                addAccessVertex(tess, face, face.u1(), face.v1());
            }
        }
    }

    private static void addAccessVertex(Tessellator tess, AccessOverlayMesh.Face face, double u, double v) {
        switch (face.normal()) {
            case X -> tess.addVertex(face.plane(), u, v);
            case Y -> tess.addVertex(v, face.plane(), u);
            case Z -> tess.addVertex(u, v, face.plane());
        }
    }

    private static void addFilledBox(Tessellator tess,
                                     double x1, double y1, double z1,
                                     double x2, double y2, double z2,
                                     float r, float g, float b, float a) {
        tess.setColorRGBA_F(r, g, b, a);
        // 底面
        tess.addVertex(x1, y1, z1); tess.addVertex(x2, y1, z1); tess.addVertex(x2, y1, z2); tess.addVertex(x1, y1, z2);
        // Top
        tess.addVertex(x1, y2, z1); tess.addVertex(x1, y2, z2); tess.addVertex(x2, y2, z2); tess.addVertex(x2, y2, z1);
        // 北侧面 (z1)
        tess.addVertex(x1, y1, z1); tess.addVertex(x1, y2, z1); tess.addVertex(x2, y2, z1); tess.addVertex(x2, y1, z1);
        // 南侧面 (z2)
        tess.addVertex(x1, y1, z2); tess.addVertex(x2, y1, z2); tess.addVertex(x2, y2, z2); tess.addVertex(x1, y2, z2);
        // 西侧面 (x1)
        tess.addVertex(x1, y1, z1); tess.addVertex(x1, y1, z2); tess.addVertex(x1, y2, z2); tess.addVertex(x1, y2, z1);
        // 东侧面 (x2)
        tess.addVertex(x2, y1, z1); tess.addVertex(x2, y2, z1); tess.addVertex(x2, y2, z2); tess.addVertex(x2, y1, z2);
    }

    private static void addHorizontalRing(Tessellator tess,
                                          double x1, double z1, double x2, double z2, double y,
                                          float r, float g, float b, float a) {
        tess.setColorRGBA_F(r, g, b, a);
        tess.addVertex(x1, y, z1); tess.addVertex(x2, y, z1);
        tess.addVertex(x2, y, z1); tess.addVertex(x2, y, z2);
        tess.addVertex(x2, y, z2); tess.addVertex(x1, y, z2);
        tess.addVertex(x1, y, z2); tess.addVertex(x1, y, z1);
    }

    private static void addWireBox(Tessellator tess,
                                   double x1, double y1, double z1,
                                   double x2, double y2, double z2,
                                   float r, float g, float b, float a) {
        tess.setColorRGBA_F(r, g, b, a);
        // 底部线框环
        tess.addVertex(x1, y1, z1); tess.addVertex(x2, y1, z1);
        tess.addVertex(x2, y1, z1); tess.addVertex(x2, y1, z2);
        tess.addVertex(x2, y1, z2); tess.addVertex(x1, y1, z2);
        tess.addVertex(x1, y1, z2); tess.addVertex(x1, y1, z1);
        // 顶部线框环
        tess.addVertex(x1, y2, z1); tess.addVertex(x2, y2, z1);
        tess.addVertex(x2, y2, z1); tess.addVertex(x2, y2, z2);
        tess.addVertex(x2, y2, z2); tess.addVertex(x1, y2, z2);
        tess.addVertex(x1, y2, z2); tess.addVertex(x1, y2, z1);
        // 四角垂直棱线
        tess.addVertex(x1, y1, z1); tess.addVertex(x1, y2, z1);
        tess.addVertex(x2, y1, z1); tess.addVertex(x2, y2, z1);
        tess.addVertex(x2, y1, z2); tess.addVertex(x2, y2, z2);
        tess.addVertex(x1, y1, z2); tess.addVertex(x1, y2, z2);
    }
}
