package com.gtnhrts.projection;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.lines.ProductionLine;
import com.gtnhrts.lines.ProductionLineStore;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import com.rtsbuilding.rtsbuilding.client.rendering.util.LegacyGhostBlockRenderer;
import com.rtsbuilding.rtsbuilding.client.screen.blueprint.BlueprintPanel;
import com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen;
import com.rtsbuilding.rtsbuilding.client.service.BuildPlacementService;
import com.rtsbuilding.rtsbuilding.common.build.BuilderMode;
import com.rtsbuilding.rtsbuilding.platform.block.BlockState;
import com.rtsbuilding.rtsbuilding.platform.math.BlockPos;
import com.rtsbuilding.rtsbuilding.platform.math.RayTraceResult;
import com.rtsbuilding.rtsbuilding.platform.math.Vec3d;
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
 * Renders all active {@link GhostProjection} holograms, persistent 3D storage/blacklist/production-line
 * regions, surgical demolition targets, AND strict tool-aware RTS Builder world previews.
 *
 * <p>Visual contract:
 * <ul>
 *   <li>Cyan placement preview + yellow facing-face arrow + translucent block model render
 *       <b>exclusively</b> when {@link Builder3DHud#isPlacementPreviewAllowed()} is {@code true}.</li>
 *   <li>{@link Builder3DHud.Tool#DEMOLISH} highlights the hit solid block (or 3D {@link AreaBoxSelection} cuboid)
 *       in prominent crimson red with zero facing arrow and zero cyan box.</li>
 *   <li>{@link Builder3DHud.Tool#BLUEPRINT} capture renders a bright blue 3D selection cuboid.</li>
 *   <li>{@link Builder3DHud.Tool#CULLING} renders an amber-orange 3D selection cuboid.</li>
 *   <li>{@link Builder3DHud.Tool#REGION} renders emerald (whitelist), crimson (blacklist),
 *       orange-red (passive), or purple-blue (production line) single-block or 3D cuboid previews.</li>
 *   <li>{@link Builder3DHud.Tool#WRENCH} and {@link Builder3DHud.Tool#NAV} render lightweight gold/sky-blue
 *       block outlines on the hit solid block itself (zero cyan box, zero facing arrow).</li>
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
    private static final float[] RGB_PREV_REG_WL    = { 0.15F, 0.92F, 0.45F };
    private static final float[] RGB_PREV_REG_BL    = { 0.96F, 0.20F, 0.22F };
    private static final float[] RGB_PREV_REG_PAS   = { 0.98F, 0.42F, 0.14F };
    private static final float[] RGB_PREV_REG_LINE  = { 0.56F, 0.38F, 1.00F };
    private static final float[] RGB_PREV_WRENCH    = { 1.00F, 0.82F, 0.24F };
    private static final float[] RGB_PREV_NAV       = { 0.38F, 0.78F, 1.00F };

    private int lastLoadedLinesWorldId = 0;

    // Reusable single-render-thread scratch buffers & WeakHashMaps eliminating per-frame heap churn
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

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return;

        int worldId = System.identityHashCode(mc.theWorld);
        if (worldId != lastLoadedLinesWorldId) {
            lastLoadedLinesWorldId = worldId;
            ProductionLineStore.get().ensureLoadedCurrent();
        }

        int activeDim = ProjectionManager.dimensionOf(mc.theWorld);
        List<GhostProjection> projections = this.frameProjections;
        ProjectionManager.get().copyProjectionsTo(activeDim, projections);

        GhostProjection hoveredExisting = null;
        BlockPos3 hoverPreviewPos = null;
        ItemStack hoverPreviewProto = null;
        ForgeDirection hoverPreviewFacing = ProjectionManager.get().getPlacementFacing();

        ProjectionMath.ToolPreviewKind toolPreviewKind = ProjectionMath.ToolPreviewKind.NONE;
        boolean hasToolHoverSolid = false;
        int toolHoverX = 0, toolHoverY = 0, toolHoverZ = 0;
        boolean hasAreaBox = false;
        int areaMinX = 0, areaMinY = 0, areaMinZ = 0;
        int areaMaxX = 0, areaMaxY = 0, areaMaxZ = 0;
        boolean areaIsReady = false;
        BlockPos3 areaCornerA = null;
        MultiblockStructureExtractor.MultiblockBlueprint activeMbPreview = null;
        BlockPos3 activeMbAnchor = null;
        int activeMbRotSteps = 0;

        if (mc.currentScreen instanceof BuilderScreen) {
            BuilderScreen bs = (BuilderScreen) mc.currentScreen;
            ClientRtsController controller = ClientRtsController.get();
            Builder3DHud hud = bs.getBuilder3dHud();
            if (controller != null && controller.isEnabled() && !controller.isRotateCaptured() && hud != null) {
                Builder3DHud.Tool activeTool = hud.getActiveTool();
                boolean placementAllowed = hud.isPlacementPreviewAllowed();
                AreaBoxSelection areaBox = hud.getActiveAreaSelection();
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

                if (toolPreviewKind == ProjectionMath.ToolPreviewKind.PLACEMENT_CYAN) {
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
                } else if (isAreaPreviewTool(toolPreviewKind) && areaBox != null && !areaBox.isIdle()) {
                    // Keep active 3D AreaBoxSelection visible even when cursor moves over HUD Confirm/Cancel buttons!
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
            }
        }

        boolean hasToolOverlay = hasAreaBox
                || (toolPreviewKind != ProjectionMath.ToolPreviewKind.NONE
                && toolPreviewKind != ProjectionMath.ToolPreviewKind.PLACEMENT_CYAN
                && hasToolHoverSolid);

        java.util.Set<BlockPos3> blacklistedBlocks = com.gtnhrts.world.PassiveBlacklistStore.get().getBlockedPositions();
        java.util.List<com.gtnhrts.world.PassiveBlacklistStore.Region> blacklistedRegions =
                com.gtnhrts.world.PassiveBlacklistStore.get().getBlockedRegions();
        List<DemolitionManager.DemolitionTarget> demolitions = this.frameDemolitions;
        DemolitionManager.get().copyTargetsTo(activeDim, demolitions);
        com.gtnhrts.world.StorageAccessConfig sac = com.gtnhrts.world.StorageAccessConfig.get();
        java.util.Set<BlockPos3> wlBlocks = sac.getWhitelistPositions();
        java.util.List<com.gtnhrts.world.PassiveBlacklistStore.Region> wlRegions = sac.getWhitelistRegions();
        java.util.Set<BlockPos3> storageBlBlocks = sac.getBlacklistPositions();
        java.util.List<com.gtnhrts.world.PassiveBlacklistStore.Region> storageBlRegions = sac.getBlacklistRegions();
        List<ProductionLine> productionLines = ProductionLineStore.get().getAllLines();

        if (projections.isEmpty() && hoverPreviewPos == null && activeMbPreview == null && !hasToolOverlay
                && demolitions.isEmpty()
                && blacklistedBlocks.isEmpty() && blacklistedRegions.isEmpty()
                && wlBlocks.isEmpty() && wlRegions.isEmpty()
                && storageBlBlocks.isEmpty() && storageBlRegions.isEmpty()
                && productionLines.isEmpty()) {
            return;
        }

        double vx = RenderManager.renderPosX;
        double vy = RenderManager.renderPosY;
        double vz = RenderManager.renderPosZ;
        BlockPos3 activeTarget = ProjectionManager.get().getActiveTargetPos();
        BlockPos3 activeDemolitionTarget = DemolitionManager.get().getActiveTargetPos();

        double pulse = 0.5 + 0.5 * Math.sin(System.currentTimeMillis() / 220.0);

        // Pass 0: Real 3D translucent block models via RTS LegacyGhostBlockRenderer (strictly placement ghosts only!)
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

        // Pass 1: Translucent fills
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
        // Cyan placement hover preview or full multiblock structure hologram preview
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
        // Non-placement active tool overlay (Demolish RED / Blueprint BLUE / Culling AMBER / Region / Wrench / Nav)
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
            } else if (hasToolHoverSolid) {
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

        // Pass 1b: Passive-Production-Line (orange-red) & Storage Blacklist (crimson) blocks/regions
        for (BlockPos3 bp : blacklistedBlocks) {
            addFilledBox(tess, bp.x - 0.01, bp.y - 0.01, bp.z - 0.01,
                    bp.x + 1.01, bp.y + 1.01, bp.z + 1.01, 0.98F, 0.42F, 0.14F, 0.18F);
        }
        for (com.gtnhrts.world.PassiveBlacklistStore.Region r : blacklistedRegions) {
            addFilledBox(tess, r.minX - 0.02, r.minY - 0.02, r.minZ - 0.02,
                    r.maxX + 1.02, r.maxY + 1.02, r.maxZ + 1.02, 0.98F, 0.42F, 0.14F, 0.10F);
        }
        for (BlockPos3 bp : storageBlBlocks) {
            addFilledBox(tess, bp.x - 0.01, bp.y - 0.01, bp.z - 0.01,
                    bp.x + 1.01, bp.y + 1.01, bp.z + 1.01, 0.96F, 0.18F, 0.20F, 0.18F);
        }
        for (com.gtnhrts.world.PassiveBlacklistStore.Region r : storageBlRegions) {
            addFilledBox(tess, r.minX - 0.02, r.minY - 0.02, r.minZ - 0.02,
                    r.maxX + 1.02, r.maxY + 1.02, r.maxZ + 1.02, 0.96F, 0.18F, 0.20F, 0.10F);
        }
        // Pass 1c: Emerald translucent tint for Storage Whitelist blocks/regions
        for (BlockPos3 bp : wlBlocks) {
            addFilledBox(tess, bp.x - 0.01, bp.y - 0.01, bp.z - 0.01,
                    bp.x + 1.01, bp.y + 1.01, bp.z + 1.01, 0.15F, 0.92F, 0.45F, 0.16F);
        }
        for (com.gtnhrts.world.PassiveBlacklistStore.Region r : wlRegions) {
            addFilledBox(tess, r.minX - 0.02, r.minY - 0.02, r.minZ - 0.02,
                    r.maxX + 1.02, r.maxY + 1.02, r.maxZ + 1.02, 0.15F, 0.92F, 0.45F, 0.09F);
        }
        // Pass 1d: Production Line 3D regions (synchronized live with 2D Route 6 ProductionLineStore!)
        for (int i = 0, n = productionLines.size(); i < n; i++) {
            ProductionLine line = productionLines.get(i);
            if (line == null || !line.enabled) continue;
            float[] lrgb = productionLineColor(line.mode);
            if (line.region != null) {
                com.gtnhrts.world.PassiveBlacklistStore.Region r = line.region;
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
        // Pass 1e: Crimson/Amber tint for queued Surgical Demolition targets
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
        tess.draw();

        // Pass 2: Crisp wireframe outlines + single facing-face directional arrow (placement ONLY!)
        GL11.glLineWidth(2.4F);
        tess.startDrawing(GL11.GL_LINES);
        for (BlockPos3 bp : blacklistedBlocks) {
            addWireBox(tess, bp.x - 0.01, bp.y - 0.01, bp.z - 0.01,
                    bp.x + 1.01, bp.y + 1.01, bp.z + 1.01, 1.00F, 0.48F, 0.18F, 0.92F);
        }
        for (com.gtnhrts.world.PassiveBlacklistStore.Region r : blacklistedRegions) {
            addWireBox(tess, r.minX - 0.02, r.minY - 0.02, r.minZ - 0.02,
                    r.maxX + 1.02, r.maxY + 1.02, r.maxZ + 1.02, 1.00F, 0.48F, 0.18F, 0.88F);
        }
        for (BlockPos3 bp : storageBlBlocks) {
            addWireBox(tess, bp.x - 0.01, bp.y - 0.01, bp.z - 0.01,
                    bp.x + 1.01, bp.y + 1.01, bp.z + 1.01, 1.00F, 0.22F, 0.24F, 0.92F);
        }
        for (com.gtnhrts.world.PassiveBlacklistStore.Region r : storageBlRegions) {
            addWireBox(tess, r.minX - 0.02, r.minY - 0.02, r.minZ - 0.02,
                    r.maxX + 1.02, r.maxY + 1.02, r.maxZ + 1.02, 1.00F, 0.22F, 0.24F, 0.88F);
        }
        for (BlockPos3 bp : wlBlocks) {
            addWireBox(tess, bp.x - 0.01, bp.y - 0.01, bp.z - 0.01,
                    bp.x + 1.01, bp.y + 1.01, bp.z + 1.01, 0.22F, 1.00F, 0.55F, 0.90F);
        }
        for (com.gtnhrts.world.PassiveBlacklistStore.Region r : wlRegions) {
            addWireBox(tess, r.minX - 0.02, r.minY - 0.02, r.minZ - 0.02,
                    r.maxX + 1.02, r.maxY + 1.02, r.maxZ + 1.02, 0.22F, 1.00F, 0.55F, 0.88F);
        }
        for (int i = 0, n = productionLines.size(); i < n; i++) {
            ProductionLine line = productionLines.get(i);
            if (line == null || !line.enabled) continue;
            float[] lrgb = productionLineColor(line.mode);
            if (line.region != null) {
                com.gtnhrts.world.PassiveBlacklistStore.Region r = line.region;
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
                // Bright inner rim on top plane when READY so scroll-wheel height changes read instantaneously!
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
            } else if (hasToolHoverSolid) {
                addWireBox(tess,
                        toolHoverX - 0.012, toolHoverY - 0.012, toolHoverZ - 0.012,
                        toolHoverX + 1.012, toolHoverY + 1.012, toolHoverZ + 1.012,
                        rgb[0], rgb[1], rgb[2], 0.96F);
            }
        }
        tess.draw();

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
                || kind == ProjectionMath.ToolPreviewKind.REGION_WHITELIST_GREEN
                || kind == ProjectionMath.ToolPreviewKind.REGION_BLACKLIST_RED
                || kind == ProjectionMath.ToolPreviewKind.REGION_PASSIVE_ORANGE
                || kind == ProjectionMath.ToolPreviewKind.REGION_LINE_PURPLE;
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
            case REGION_WHITELIST_GREEN: return RGB_PREV_REG_WL;
            case REGION_BLACKLIST_RED:   return RGB_PREV_REG_BL;
            case REGION_PASSIVE_ORANGE:  return RGB_PREV_REG_PAS;
            case REGION_LINE_PURPLE:     return RGB_PREV_REG_LINE;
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

    /** Draws a subtle glowing inset panel on the block's FRONT face so machine front is unmistakable. */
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
     * Draws the single outward directional pointer centered on the block's facing face
     * (never draws a duplicate helper arrow on the top face for horizontal facings).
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

    private static void addFilledBox(Tessellator tess,
                                     double x1, double y1, double z1,
                                     double x2, double y2, double z2,
                                     float r, float g, float b, float a) {
        tess.setColorRGBA_F(r, g, b, a);
        // Bottom
        tess.addVertex(x1, y1, z1); tess.addVertex(x2, y1, z1); tess.addVertex(x2, y1, z2); tess.addVertex(x1, y1, z2);
        // Top
        tess.addVertex(x1, y2, z1); tess.addVertex(x1, y2, z2); tess.addVertex(x2, y2, z2); tess.addVertex(x2, y2, z1);
        // North (z1)
        tess.addVertex(x1, y1, z1); tess.addVertex(x1, y2, z1); tess.addVertex(x2, y2, z1); tess.addVertex(x2, y1, z1);
        // South (z2)
        tess.addVertex(x1, y1, z2); tess.addVertex(x2, y1, z2); tess.addVertex(x2, y2, z2); tess.addVertex(x1, y2, z2);
        // West (x1)
        tess.addVertex(x1, y1, z1); tess.addVertex(x1, y1, z2); tess.addVertex(x1, y2, z2); tess.addVertex(x1, y2, z1);
        // East (x2)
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
        // Bottom ring
        tess.addVertex(x1, y1, z1); tess.addVertex(x2, y1, z1);
        tess.addVertex(x2, y1, z1); tess.addVertex(x2, y1, z2);
        tess.addVertex(x2, y1, z2); tess.addVertex(x1, y1, z2);
        tess.addVertex(x1, y1, z2); tess.addVertex(x1, y1, z1);
        // Top ring
        tess.addVertex(x1, y2, z1); tess.addVertex(x2, y2, z1);
        tess.addVertex(x2, y2, z1); tess.addVertex(x2, y2, z2);
        tess.addVertex(x2, y2, z2); tess.addVertex(x1, y2, z2);
        tess.addVertex(x1, y2, z2); tess.addVertex(x1, y2, z1);
        // Verticals
        tess.addVertex(x1, y1, z1); tess.addVertex(x1, y2, z1);
        tess.addVertex(x2, y1, z1); tess.addVertex(x2, y2, z1);
        tess.addVertex(x2, y1, z2); tess.addVertex(x2, y2, z2);
        tess.addVertex(x1, y1, z2); tess.addVertex(x1, y2, z2);
    }
}
