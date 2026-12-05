package com.rtsbuilding.rtsbuilding.client.service;

import com.rtsbuilding.rtsbuilding.client.compat.RtsClientOnlyBlockGuiCompat;
import com.rtsbuilding.rtsbuilding.client.network.RtsClientPacketGateway;
import com.rtsbuilding.rtsbuilding.client.record.FluidEntry;
import com.rtsbuilding.rtsbuilding.client.record.RecentEntry;
import com.rtsbuilding.rtsbuilding.client.record.StorageEntry;
import com.rtsbuilding.rtsbuilding.client.screen.quickbuild.BuildShape;
import com.rtsbuilding.rtsbuilding.common.placement.PlacementStatePreset;
import com.rtsbuilding.rtsbuilding.network.builder.C2SRtsStoreFluidPayload;
import net.minecraft.client.Minecraft;
import com.rtsbuilding.rtsbuilding.platform.block.BlockState;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import com.rtsbuilding.rtsbuilding.platform.math.EnumFacing;
import net.minecraft.util.ResourceLocation;
import com.rtsbuilding.rtsbuilding.platform.math.BlockPos;
import com.rtsbuilding.rtsbuilding.platform.math.MathHelper;
import com.rtsbuilding.rtsbuilding.platform.math.RayTraceResult;
import com.rtsbuilding.rtsbuilding.platform.math.Vec3d;
import com.rtsbuilding.rtsbuilding.platform.registry.RtsRegistries;

import java.util.List;
import java.util.function.BooleanSupplier;

public final class BuildPlacementService {

    // =========================================================================
    //  Placement item state
    // =========================================================================

    private String selectedItemId = "";
    private String selectedItemLabel = "";
    private ItemStack selectedItemPreview = null;
    private String selectedFluidId = "";
    private String selectedFluidLabel = "";
    private ItemStack selectedFluidPreview = null;
    private boolean emptyHandSelected = false;
    private int placeRotateSteps;
    private String placementStatePreset = "";
    private String placementStateItemId = "";

    // =========================================================================
    //  Build shape
    // =========================================================================

    private BuildShape buildShape = BuildShape.BLOCK;

    // =========================================================================
    //  Item/fluid selection access
    // =========================================================================

    public String getSelectedItemId() { return this.selectedItemId; }
    public String getSelectedItemLabel() { return this.selectedItemLabel; }
    public ItemStack getSelectedItemPreview() { return this.selectedItemPreview; }
    public String getSelectedFluidId() { return this.selectedFluidId; }
    public String getSelectedFluidLabel() { return this.selectedFluidLabel; }
    public ItemStack getSelectedFluidPreview() { return this.selectedFluidPreview; }
    public boolean hasSelectedItem() { return !isBlank(this.selectedItemId); }
    public boolean hasSelectedFluid() { return !isBlank(this.selectedFluidId); }
    public boolean isEmptyHandSelected() { return this.emptyHandSelected; }
    public int getPlaceRotateDegrees() { return this.placeRotateSteps * 90; }
    public String getPlacementStatePreset() { return this.placementStatePreset; }

    // =========================================================================
    //  Build shape access
    // =========================================================================

    public BuildShape getBuildShape() { return this.buildShape; }

    public void setBuildShape(BuildShape shape) {
        this.buildShape = shape == null ? BuildShape.BLOCK : shape;
    }

    public void cycleBuildShape(int step) {
        BuildShape[] values = BuildShape.values();
        int index = this.buildShape.ordinal();
        int next = Math.floorMod(index + step, values.length);
        this.buildShape = values[next];
    }

    // =========================================================================
    //  Item selection
    // =========================================================================

    public void selectStorageEntry(int index, List<StorageEntry> entries,
                                   Runnable setModeInteract) {
        if (index < 0 || index >= entries.size()) {
            return;
        }
        StorageEntry entry = entries.get(index);
        setSelectedItem(entry.itemId(), entry.stack().getDisplayName(), entry.stack().copy());
        clearSelectedFluid();
        setModeInteract.run();
    }

    public void selectFluidEntry(int index, List<FluidEntry> entries,
                                 Runnable setModeInteract) {
        if (index < 0 || index >= entries.size()) {
            return;
        }
        FluidEntry entry = entries.get(index);
        setSelectedFluid(entry.fluidId(), entry.label(), entry.preview().copy());
        clearSelectedItemOnly();
        setModeInteract.run();
    }

    public void clearSelectedItem(Runnable setModeInteract) {
        clearSelectedItemOnly();
        clearSelectedFluid();
        this.emptyHandSelected = true;
        this.placeRotateSteps = 0;
        this.placementStatePreset = "";
        this.placementStateItemId = "";
        setModeInteract.run();
    }

    public void clearPlacementSelectionPreserveMode() {
        clearSelectedItemOnly();
        clearSelectedFluid();
        this.emptyHandSelected = true;
        this.placeRotateSteps = 0;
        this.placementStatePreset = "";
        this.placementStateItemId = "";
    }

    public void selectEmptyHand(Runnable setModeInteract) {
        clearSelectedItemOnly();
        clearSelectedFluid();
        this.emptyHandSelected = true;
        this.placeRotateSteps = 0;
        this.placementStatePreset = "";
        this.placementStateItemId = "";
        setModeInteract.run();
    }

    public void selectRecentEntry(int index, List<RecentEntry> entries,
                                  Runnable setModeInteract) {
        if (index < 0 || index >= entries.size()) {
            return;
        }
        RecentEntry entry = entries.get(index);
        if (entry.fluid()) {
            setSelectedFluid(entry.id(), entry.label(), entry.preview().copy());
            clearSelectedItemOnly();
        } else {
            setSelectedItem(entry.id(), entry.label(), entry.preview().copy());
            clearSelectedFluid();
        }
        setModeInteract.run();
    }

    public void selectQuickSlot(int index, String qsItemId, ItemStack qsPreview, String qsLabel,
                                Runnable setModeInteract) {
        if (isBlank(qsItemId)) {
            return;
        }
        ItemStack preview = qsPreview;
        if (com.rtsbuilding.rtsbuilding.platform.storage.StackCompat.isEmpty(preview)) {
            ResourceLocation id = parseResourceLocation(qsItemId);
            Item item = id == null ? null : RtsRegistries.ITEMS.getValue(id);
            if (item == null) {
                return;
            }
            preview = new ItemStack(item);
        }
        String label = qsLabel;
        if (isBlank(label)) {
            label = preview.getDisplayName();
        }
        setSelectedItem(qsItemId, label, preview.copy());
        clearSelectedFluid();
        setModeInteract.run();
    }

    public void selectItemForPlacement(String itemId, String label, ItemStack preview,
                                       Runnable setModeInteract) {
        if (isBlank(itemId) || preview == null || com.rtsbuilding.rtsbuilding.platform.storage.StackCompat.isEmpty(preview)) {
            return;
        }
        ItemStack safePreview = preview.copy();
        safePreview.stackSize = 1;
        setSelectedItem(itemId, isBlank(label) ? safePreview.getDisplayName() : label, safePreview);
        clearSelectedFluid();
        setModeInteract.run();
    }

    // =========================================================================
    //  Placement operations
    // =========================================================================

    public void placeSelected(RayTraceResult hit, boolean forcePlace, Vec3d rayOrigin, Vec3d rayDir,
                              boolean skipIfOccupied, boolean quickBuild,
                              Runnable beginRemoteMenuOpenGrace,
                              BooleanSupplier shouldAutoClearSelectedItemWhenUnavailable,
                              Runnable requestStoragePage,
                              boolean isLocalPlayerCreative, long storageTotalCount, boolean hasStoragePageSnapshot) {
        if (hit == null) return;
        // Pure-client Legit Projection Mode: always creates a persistent client-side GhostProjection
        // that the Auto-Crafting + Baritone engine builds legitimately (zero server cheat packets!).
        ItemStack proto = resolveProjectionPrototype();
        if (proto == null || !(proto.getItem() instanceof ItemBlock)) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) return;
        com.gtnhrts.baritone.api.BlockPos3 targetPos = resolveTargetBlockPos(mc.theWorld, hit);
        if (targetPos == null) return;
        net.minecraftforge.common.util.ForgeDirection facing =
                com.gtnhrts.projection.ProjectionManager.get().getPlacementFacing();
        com.gtnhrts.projection.ProjectionManager.get().addProjection(
                mc.theWorld, targetPos, proto, facing, "", true);
    }

    public void placeSelectedBatch(List<RayTraceResult> hits, RayTraceResult templateHit,
                                   boolean forcePlace, Vec3d rayOrigin, Vec3d rayDir,
                                   boolean skipIfOccupied, boolean overwriteExisting,
                                   Runnable beginRemoteMenuOpenGrace,
                                   BooleanSupplier shouldAutoClearSelectedItemWhenUnavailable,
                                   Runnable requestStoragePage,
                                   boolean isLocalPlayerCreative, long storageTotalCount,
                                   boolean hasStoragePageSnapshot) {
        if (hits == null || hits.isEmpty()) return;
        // Pure-client Legit Projection Mode: batch-create GhostProjections with bounce-in animation + undo!
        ItemStack proto = resolveProjectionPrototype();
        if (proto == null || !(proto.getItem() instanceof ItemBlock)) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) return;
        com.gtnhrts.recipe.ItemKey key = com.gtnhrts.recipe.ItemKeyAdapter.fromStack(proto);
        if (key == null) return;
        net.minecraftforge.common.util.ForgeDirection facing =
                com.gtnhrts.projection.ProjectionManager.get().getPlacementFacing();
        java.util.List<com.gtnhrts.projection.GhostProjection> batch = new java.util.ArrayList<>(hits.size());
        for (RayTraceResult h : hits) {
            if (h == null || h.getBlockPos() == null) continue;
            BlockPos bp = h.getBlockPos();
            if (bp.getY() < 0 || bp.getY() > 255) continue;
            // ShapeWorldOperationPlanner.wrapPlacementHits already passes resolved target coordinates (not clicked neighbor faces).
            // Never double-offset by sideHit here; only filter occupied non-replaceable blocks when skipIfOccupied && !overwriteExisting.
            if (skipIfOccupied && !overwriteExisting) {
                net.minecraft.block.Block existing = mc.theWorld.getBlock(bp.getX(), bp.getY(), bp.getZ());
                boolean worldSolid = existing != null
                        && !existing.isAir(mc.theWorld, bp.getX(), bp.getY(), bp.getZ())
                        && !existing.isReplaceable(mc.theWorld, bp.getX(), bp.getY(), bp.getZ());
                boolean hasGhost = com.gtnhrts.projection.ProjectionManager.get().getProjection(
                        new com.gtnhrts.baritone.api.BlockPos3(bp.getX(), bp.getY(), bp.getZ())) != null;
                if (worldSolid || hasGhost) {
                    continue;
                }
            }
            com.gtnhrts.baritone.api.BlockPos3 targetPos = new com.gtnhrts.baritone.api.BlockPos3(bp.getX(), bp.getY(), bp.getZ());
            batch.add(new com.gtnhrts.projection.GhostProjection(targetPos, key, proto, facing, ""));
        }
        com.gtnhrts.projection.ProjectionManager.get().addProjectionsBatch(mc.theWorld, batch, key.displayName);
    }

    public ItemStack resolveProjectionPrototype() {
        if (this.emptyHandSelected) {
            return null;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.currentScreen instanceof com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen) {
            com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen bs =
                    (com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen) mc.currentScreen;
            if (bs.getBuilder3dHud() != null && !bs.getBuilder3dHud().isPlacementPreviewAllowed()) {
                return null;
            }
            if (this.selectedItemPreview != null
                    && !com.rtsbuilding.rtsbuilding.platform.storage.StackCompat.isEmpty(this.selectedItemPreview)) {
                return this.selectedItemPreview;
            }
            // Explicitly on an empty RTS hotbar slot: NEVER fall back to player survival held item!
            return null;
        }
        if (this.selectedItemPreview != null
                && !com.rtsbuilding.rtsbuilding.platform.storage.StackCompat.isEmpty(this.selectedItemPreview)) {
            return this.selectedItemPreview;
        }
        if (mc != null && mc.thePlayer != null) {
            int slot = MathHelper.clamp(mc.thePlayer.inventory.currentItem, 0, 8);
            ItemStack held = mc.thePlayer.inventory.getStackInSlot(slot);
            if (held != null && !com.rtsbuilding.rtsbuilding.platform.storage.StackCompat.isEmpty(held)) {
                return held;
            }
        }
        return null;
    }

    public static com.gtnhrts.baritone.api.BlockPos3 resolveTargetBlockPos(
            net.minecraft.world.World world, RayTraceResult hit) {
        if (hit == null || hit.getBlockPos() == null) return null;
        BlockPos bp = hit.getBlockPos();
        com.gtnhrts.baritone.api.BlockPos3 hitPos3 = new com.gtnhrts.baritone.api.BlockPos3(bp.getX(), bp.getY(), bp.getZ());
        // Bug #17: Placed ghost projections count as solid anchor blocks so the next projection
        // can snap directly onto their clicked face instead of overwriting the air cell inside them!
        boolean isPlacedGhost = com.gtnhrts.projection.ProjectionManager.get().getProjection(hitPos3) != null;
        if (!isPlacedGhost) {
            net.minecraft.block.Block hitBlock = world.getBlock(bp.getX(), bp.getY(), bp.getZ());
            if (hitBlock != null && hitBlock.isReplaceable(world, bp.getX(), bp.getY(), bp.getZ())) {
                return hitPos3;
            }
        }
        EnumFacing side = hit.sideHit != null ? hit.sideHit : EnumFacing.UP;
        BlockPos placed = bp.offset(side);
        if (placed.getY() < 0 || placed.getY() > 255) return null;
        return new com.gtnhrts.baritone.api.BlockPos3(placed.getX(), placed.getY(), placed.getZ());
    }

    public void placeSelectedFluid(RayTraceResult hit, boolean forcePlace, Vec3d rayOrigin, Vec3d rayDir) {
        if (hit == null || isBlank(this.selectedFluidId)) {
            return;
        }
        RtsClientPacketGateway.sendPlaceFluid(hit, forcePlace, this.selectedFluidId, rayOrigin, rayDir);
    }

    // =========================================================================
    //  Fluid storage
    // =========================================================================

    public void storeFluidFromStorageItem(String itemId) {
        if (isBlank(itemId)) return;
        RtsClientPacketGateway.sendStoreFluid(C2SRtsStoreFluidPayload.SOURCE_STORAGE_ITEM, 0, itemId);
    }

    public void storeFluidFromPinnedItem(String itemId) {
        if (isBlank(itemId)) return;
        RtsClientPacketGateway.sendStoreFluid(C2SRtsStoreFluidPayload.SOURCE_PIN_ITEM, 0, itemId);
    }

    public void storeFluidFromToolSlot(int toolSlot) {
        RtsClientPacketGateway.sendStoreFluid(C2SRtsStoreFluidPayload.SOURCE_TOOL_SLOT, toolSlot, "");
    }

    // =========================================================================
    //  Interaction operations
    // =========================================================================

    public void interactEmpty(RayTraceResult hit, Vec3d rayOrigin, Vec3d rayDir,
                              Runnable beginRemoteMenuOpenGrace) {
        // Pure-client mode: do not send server remote-interact cheat packets.
    }

    public void interactEntityEmpty(int entityId, Vec3d hitLocation, Vec3d rayOrigin, Vec3d rayDir,
                                    Runnable beginRemoteMenuOpenGrace) {
        // Pure-client mode: do not send server remote-entity-interact cheat packets.
    }

    public void interactBlockWithToolSlot(RayTraceResult hit, int toolSlot, Vec3d rayOrigin, Vec3d rayDir,
                                          Runnable beginRemoteMenuOpenGrace) {
        if (hit == null || this.emptyHandSelected) return;
        // Pure-client Legit Projection Mode: right-clicking with a block in hotbar creates a GhostProjection,
        // NEVER when BuilderScreen is on an empty RTS hotbar slot or non-placement tool!
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.currentScreen instanceof com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen) {
            com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen bs =
                    (com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen) mc.currentScreen;
            if (bs.getBuilder3dHud() == null || !bs.getBuilder3dHud().isPlacementPreviewAllowed()) {
                return;
            }
        }
        if (mc != null && mc.thePlayer != null && mc.theWorld != null) {
            int slot = MathHelper.clamp(toolSlot, 0, 8);
            ItemStack held = mc.thePlayer.inventory.getStackInSlot(slot);
            if (held != null && held.getItem() instanceof ItemBlock) {
                com.gtnhrts.baritone.api.BlockPos3 targetPos = resolveTargetBlockPos(mc.theWorld, hit);
                if (targetPos != null) {
                    net.minecraftforge.common.util.ForgeDirection facing =
                            com.gtnhrts.projection.ProjectionManager.get().getPlacementFacing();
                    com.gtnhrts.projection.ProjectionManager.get().addProjection(
                            mc.theWorld, targetPos, held, facing, "", true);
                }
            }
        }
    }

    public void useItemInAirWithToolSlot(RayTraceResult hit, int toolSlot, Vec3d rayOrigin, Vec3d rayDir,
                                         Runnable beginRemoteMenuOpenGrace) {
        // Pure-client mode: no remote item-use server packets.
    }

    public void interactBlockWithPinnedItem(RayTraceResult hit, String itemId, Vec3d rayOrigin, Vec3d rayDir,
                                            Runnable beginRemoteMenuOpenGrace) {
        if (hit == null) return;
        ItemStack proto = resolveProjectionPrototype();
        if (proto == null || !(proto.getItem() instanceof ItemBlock)) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) return;
        com.gtnhrts.baritone.api.BlockPos3 targetPos = resolveTargetBlockPos(mc.theWorld, hit);
        if (targetPos == null) return;
        net.minecraftforge.common.util.ForgeDirection facing =
                com.gtnhrts.projection.ProjectionManager.get().getPlacementFacing();
        com.gtnhrts.projection.ProjectionManager.get().addProjection(
                mc.theWorld, targetPos, proto, facing, "", true);
    }

    public void interactEntityWithToolSlot(int entityId, Vec3d hitLocation, int toolSlot, Vec3d rayOrigin, Vec3d rayDir,
                                           Runnable beginRemoteMenuOpenGrace) {
        // Pure-client mode: no remote entity-interact server packets.
    }

    public void interactEntityWithPinnedItem(int entityId, Vec3d hitLocation, String itemId, Vec3d rayOrigin, Vec3d rayDir,
                                             Runnable beginRemoteMenuOpenGrace) {
        // Pure-client mode: no remote entity-interact server packets.
    }

    // =========================================================================
    //  Break operations
    // =========================================================================

    public void breakPlaced(BlockPos pos, EnumFacing face, boolean allowAdjacentFallback) {
        // Pure-client Legit Mode: remove GhostProjection first; otherwise queue real world block for surgical demolition.
        if (pos == null) return;
        com.gtnhrts.baritone.api.BlockPos3 pos3 = new com.gtnhrts.baritone.api.BlockPos3(pos.getX(), pos.getY(), pos.getZ());
        if (com.gtnhrts.projection.ProjectionManager.get().removeProjection(pos3) != null) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.theWorld != null) {
            com.gtnhrts.projection.DemolitionManager.get().addTarget(mc.theWorld, pos3, true);
        }
    }

    // =========================================================================
    //  Rotation
    // =========================================================================

    public void rotateBlock(BlockPos pos) {
        // Pure-client mode: rotate client-side GhostProjection at pos (zero server rotate packets).
        if (pos == null) return;
        com.gtnhrts.projection.ProjectionManager.get().rotateProjection(
                new com.gtnhrts.baritone.api.BlockPos3(pos.getX(), pos.getY(), pos.getZ()), 1, true);
    }

    public void rotateBlockStep(
            BlockPos pos,
            EnumFacing axisDirection,
            int quarterTurns) {
        if (pos != null && quarterTurns != 0) {
            com.gtnhrts.projection.ProjectionManager.get().rotateProjection(
                    new com.gtnhrts.baritone.api.BlockPos3(pos.getX(), pos.getY(), pos.getZ()), quarterTurns, true);
        }
    }

    public void rotatePlacementClockwise() {
        this.placeRotateSteps = (this.placeRotateSteps + 1) & 3;
    }

    public void rotatePlacementCounterClockwise() {
        this.placeRotateSteps = (this.placeRotateSteps + 3) & 3;
    }

    public void setPlacementStateProperty(String propertyName, String valueName) {
        this.placementStatePreset = PlacementStatePreset.withValue(
                this.placementStatePreset, propertyName, valueName);
        this.placementStateItemId = this.selectedItemId;
    }

    public void copyPlacementState(BlockState state) {
        this.placeRotateSteps = 0;
        this.placementStatePreset = PlacementStatePreset.fromBlockState(state);
        Item item = Item.getItemFromBlock(state.getBlock());
        ResourceLocation itemId = item == null ? null : RtsRegistries.ITEMS.getKey(item);
        this.placementStateItemId = itemId == null ? "" : itemId.toString();
    }

    // =========================================================================
    //  Internal helpers
    // =========================================================================

    private void clearSelectedItemOnly() {
        setSelectedItem("", "", null);
    }

    private void clearSelectedFluid() {
        setSelectedFluid("", "", null);
    }

    private void selectEmptyHandPreserveMode() {
        clearSelectedItemOnly();
        clearSelectedFluid();
        this.emptyHandSelected = true;
        this.placeRotateSteps = 0;
        this.placementStatePreset = "";
        this.placementStateItemId = "";
    }

    private long getSelectedItemCountForPlacement(String itemId, boolean isLocalPlayerCreative,
                                                  long storageTotalCount, boolean hasStoragePageSnapshot) {
        if (isBlank(itemId)) return Long.MAX_VALUE;
        if (isLocalPlayerCreative) return Long.MAX_VALUE;
        return hasStoragePageSnapshot ? storageTotalCount : Long.MAX_VALUE;
    }

    private void setSelectedItem(String itemId, String label, ItemStack preview) {
        String nextItemId = itemId == null ? "" : itemId;
        if (!nextItemId.equals(this.selectedItemId)) {
            this.placeRotateSteps = 0;
            // R 轮盘可在“手持方块”状态下先预选，再从 RTS 列表选择同一种物品。
            // 只有真正换成另一种物品时才清除预选，避免选好的上半砖在放置前悄悄丢失。
            if (!nextItemId.equals(this.placementStateItemId)) {
                this.placementStatePreset = "";
                this.placementStateItemId = "";
            }
        }
        this.selectedItemId = nextItemId;
        this.selectedItemLabel = label == null ? "" : label;
        this.selectedItemPreview = preview == null ? null : preview;
        if (!isBlank(this.selectedItemId)) {
            this.emptyHandSelected = false;
        }
    }

    private void setSelectedFluid(String fluidId, String label, ItemStack preview) {
        this.selectedFluidId = fluidId == null ? "" : fluidId;
        this.selectedFluidLabel = label == null ? "" : label;
        this.selectedFluidPreview = preview == null ? null : preview;
        if (!isBlank(this.selectedFluidId)) {
            this.emptyHandSelected = false;
        }
    }

    // =========================================================================
    //  Public helpers for controller callbacks
    // =========================================================================

    /** Refreshes the selected item preview from storage entries */
    public void syncSelectedPreviewFromStorage(List<StorageEntry> entries,
                                               boolean hasStoragePageSnapshot,
                                               long storageTotalCount) {
        if (isBlank(this.selectedItemId)) {
            return;
        }
        for (StorageEntry entry : entries) {
            if (entry != null && this.selectedItemId.equals(entry.itemId())) {
                this.selectedItemPreview = entry.stack().copy();
                this.selectedItemPreview.stackSize = 1;
                return;
            }
        }
        if (shouldAutoClearSelectedItemWhenUnavailable(hasStoragePageSnapshot, storageTotalCount)) {
            selectEmptyHandPreserveMode();
        }
    }

    private boolean shouldAutoClearSelectedItemWhenUnavailable(boolean hasStoragePageSnapshot,
                                                                long storageTotalCount) {
        // Pure-client Ghost Projection Mode: players can always project any block even when
        // server-side remote storage snapshot count is 0 (auto-crafting + AE2 fills it automatically).
        return false;
    }

    private static boolean isLocalPlayerCreative() {
        Minecraft minecraft = Minecraft.getMinecraft();
        return minecraft != null && minecraft.thePlayer != null && minecraft.thePlayer.capabilities.isCreativeMode;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static ResourceLocation parseResourceLocation(String value) {
        if (isBlank(value)) return null;
        try {
            return new ResourceLocation(value);
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
