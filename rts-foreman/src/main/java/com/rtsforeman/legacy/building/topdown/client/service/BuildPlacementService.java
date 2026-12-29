package com.rtsforeman.legacy.building.topdown.client.service;

import com.rtsforeman.legacy.building.topdown.client.compat.RtsClientOnlyBlockGuiCompat;
import com.rtsforeman.legacy.building.topdown.client.network.RtsClientPacketGateway;
import com.rtsforeman.legacy.building.topdown.client.record.FluidEntry;
import com.rtsforeman.legacy.building.topdown.client.record.RecentEntry;
import com.rtsforeman.legacy.building.topdown.client.record.StorageEntry;
import com.rtsforeman.legacy.building.topdown.client.screen.quickbuild.BuildShape;
import com.rtsforeman.legacy.building.topdown.common.placement.PlacementStatePreset;
import com.rtsforeman.legacy.building.topdown.network.builder.C2SRtsStoreFluidPayload;
import net.minecraft.client.Minecraft;
import com.rtsforeman.legacy.building.topdown.platform.block.BlockState;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import com.rtsforeman.legacy.building.topdown.platform.math.EnumFacing;
import net.minecraft.util.ResourceLocation;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import com.rtsforeman.legacy.building.topdown.platform.math.MathHelper;
import com.rtsforeman.legacy.building.topdown.platform.math.RayTraceResult;
import com.rtsforeman.legacy.building.topdown.platform.math.Vec3d;
import com.rtsforeman.legacy.building.topdown.platform.registry.RtsRegistries;

import java.util.List;
import java.util.function.BooleanSupplier;

public final class BuildPlacementService {

    // =========================================================================
    //  放置物品状态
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
    //  建造形状
    // =========================================================================

    private BuildShape buildShape = BuildShape.BLOCK;

    // =========================================================================
    //  物品/流体选中状态访问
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
    //  建造形状访问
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
    //  物品选择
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
        if (com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(preview)) {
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
        if (isBlank(itemId) || preview == null || com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(preview)) {
            return;
        }
        ItemStack safePreview = preview.copy();
        safePreview.stackSize = 1;
        setSelectedItem(itemId, isBlank(label) ? safePreview.getDisplayName() : label, safePreview);
        clearSelectedFluid();
        setModeInteract.run();
    }

    // =========================================================================
    //  放置操作
    // =========================================================================

    public void placeSelected(RayTraceResult hit, boolean forcePlace, Vec3d rayOrigin, Vec3d rayDir,
                              boolean skipIfOccupied, boolean quickBuild,
                              Runnable beginRemoteMenuOpenGrace,
                              BooleanSupplier shouldAutoClearSelectedItemWhenUnavailable,
                              Runnable requestStoragePage,
                              boolean isLocalPlayerCreative, long storageTotalCount, boolean hasStoragePageSnapshot) {
        if (hit == null || !com.rtsforeman.legacy.building.projection.ProjectionManager.get().isProjectionModeEnabled()) return;
        // 纯客户端合规投影模式：始终创建持久化的客户端 GhostProjection，
        // 由自动合成 + 导航引擎按原版合规流程建造（零服务端作弊数据包！）。
        ItemStack proto = resolveProjectionPrototype();
        if (proto == null || !(proto.getItem() instanceof ItemBlock)) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) return;
        com.rtsforeman.legacy.world.BlockPos3 targetPos = resolveTargetBlockPos(mc.theWorld, hit);
        if (targetPos == null) return;
        net.minecraftforge.common.util.ForgeDirection facing =
                com.rtsforeman.legacy.building.projection.ProjectionManager.get().getPlacementFacing();
        com.rtsforeman.legacy.building.projection.ProjectionManager.get().addProjection(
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
        if (hits == null || hits.isEmpty() || !com.rtsforeman.legacy.building.projection.ProjectionManager.get().isProjectionModeEnabled()) return;
        // 纯客户端合规投影模式：批量创建带弹入动画与撤销记录的 GhostProjection！
        ItemStack proto = resolveProjectionPrototype();
        if (proto == null || !(proto.getItem() instanceof ItemBlock)) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) return;
        com.rtsforeman.legacy.production.recipe.ItemKey key = com.rtsforeman.legacy.production.recipe.ItemKeyAdapter.fromStack(proto);
        if (key == null) return;
        net.minecraftforge.common.util.ForgeDirection facing =
                com.rtsforeman.legacy.building.projection.ProjectionManager.get().getPlacementFacing();
        java.util.List<com.rtsforeman.legacy.building.projection.GhostProjection> batch = new java.util.ArrayList<>(hits.size());
        for (RayTraceResult h : hits) {
            if (h == null || h.getBlockPos() == null) continue;
            BlockPos bp = h.getBlockPos();
            if (bp.getY() < 0 || bp.getY() > 255) continue;
            // ShapeWorldOperationPlanner.wrapPlacementHits 已传入解析后的最终目标坐标（而非被点击的相邻方块面）。
            // 此处绝不能再按 sideHit 二次偏移；仅在 skipIfOccupied && !overwriteExisting 时跳过已占用的不可替换方块。
            if (skipIfOccupied && !overwriteExisting) {
                net.minecraft.block.Block existing = mc.theWorld.getBlock(bp.getX(), bp.getY(), bp.getZ());
                boolean worldSolid = existing != null
                        && !existing.isAir(mc.theWorld, bp.getX(), bp.getY(), bp.getZ())
                        && !existing.isReplaceable(mc.theWorld, bp.getX(), bp.getY(), bp.getZ());
                boolean hasGhost = com.rtsforeman.legacy.building.projection.ProjectionManager.get().getProjection(
                        new com.rtsforeman.legacy.world.BlockPos3(bp.getX(), bp.getY(), bp.getZ())) != null;
                if (worldSolid || hasGhost) {
                    continue;
                }
            }
            com.rtsforeman.legacy.world.BlockPos3 targetPos = new com.rtsforeman.legacy.world.BlockPos3(bp.getX(), bp.getY(), bp.getZ());
            batch.add(new com.rtsforeman.legacy.building.projection.GhostProjection(targetPos, key, proto, facing, ""));
        }
        com.rtsforeman.legacy.building.projection.ProjectionManager.get().addProjectionsBatch(mc.theWorld, batch, key.displayName);
    }

    public ItemStack resolveProjectionPrototype() {
        if (this.emptyHandSelected) {
            return null;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.currentScreen instanceof com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen) {
            com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen bs =
                    (com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen) mc.currentScreen;
            if (bs.getBuilder3dHud() != null && !bs.getBuilder3dHud().isPlacementPreviewAllowed()) {
                return null;
            }
            if (this.selectedItemPreview != null
                    && !com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(this.selectedItemPreview)) {
                return this.selectedItemPreview;
            }
            // 明确处于空的 RTS 快捷栏槽位时：绝不回退使用玩家生存模式主手持握物品！
            return null;
        }
        if (this.selectedItemPreview != null
                && !com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(this.selectedItemPreview)) {
            return this.selectedItemPreview;
        }
        if (mc != null && mc.thePlayer != null) {
            int slot = MathHelper.clamp(mc.thePlayer.inventory.currentItem, 0, 8);
            ItemStack held = mc.thePlayer.inventory.getStackInSlot(slot);
            if (held != null && !com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(held)) {
                return held;
            }
        }
        return null;
    }

    public static com.rtsforeman.legacy.world.BlockPos3 resolveTargetBlockPos(
            net.minecraft.world.World world, RayTraceResult hit) {
        if (hit == null || hit.getBlockPos() == null) return null;
        BlockPos bp = hit.getBlockPos();
        com.rtsforeman.legacy.world.BlockPos3 hitPos3 = new com.rtsforeman.legacy.world.BlockPos3(bp.getX(), bp.getY(), bp.getZ());
        // Bug #17：已放置的幽灵投影应视为实体锚点方块，使后续投影能够直接吸附在
        // 其被点击面上，而不会覆盖投影内部的空气格！
        boolean isPlacedGhost = com.rtsforeman.legacy.building.projection.ProjectionManager.get().getProjection(hitPos3) != null;
        if (!isPlacedGhost) {
            net.minecraft.block.Block hitBlock = world.getBlock(bp.getX(), bp.getY(), bp.getZ());
            if (hitBlock != null && hitBlock.isReplaceable(world, bp.getX(), bp.getY(), bp.getZ())) {
                return hitPos3;
            }
        }
        EnumFacing side = hit.sideHit != null ? hit.sideHit : EnumFacing.UP;
        BlockPos placed = bp.offset(side);
        if (placed.getY() < 0 || placed.getY() > 255) return null;
        return new com.rtsforeman.legacy.world.BlockPos3(placed.getX(), placed.getY(), placed.getZ());
    }

    public void placeSelectedFluid(RayTraceResult hit, boolean forcePlace, Vec3d rayOrigin, Vec3d rayDir) {
        if (hit == null || isBlank(this.selectedFluidId)) {
            return;
        }
        RtsClientPacketGateway.sendPlaceFluid(hit, forcePlace, this.selectedFluidId, rayOrigin, rayDir);
    }

    // =========================================================================
    //  流体存储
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
    //  交互操作
    // =========================================================================

    public void interactEmpty(RayTraceResult hit, Vec3d rayOrigin, Vec3d rayDir,
                              Runnable beginRemoteMenuOpenGrace) {
        // 纯客户端模式：不发送服务端远程方块交互作弊数据包。
    }

    public void interactEntityEmpty(int entityId, Vec3d hitLocation, Vec3d rayOrigin, Vec3d rayDir,
                                    Runnable beginRemoteMenuOpenGrace) {
        // 纯客户端模式：不发送服务端远程实体交互作弊数据包。
    }

    public void interactBlockWithToolSlot(RayTraceResult hit, int toolSlot, Vec3d rayOrigin, Vec3d rayDir,
                                          Runnable beginRemoteMenuOpenGrace) {
        if (hit == null || this.emptyHandSelected || !com.rtsforeman.legacy.building.projection.ProjectionManager.get().isProjectionModeEnabled()) return;
        // 纯客户端合规投影模式：快捷栏选中方块时右键点击将创建 GhostProjection；
        // 当 BuilderScreen 处于空的 RTS 快捷栏槽位或非放置类工具时绝不触发！
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.currentScreen instanceof com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen) {
            com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen bs =
                    (com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen) mc.currentScreen;
            if (bs.getBuilder3dHud() == null || !bs.getBuilder3dHud().isPlacementPreviewAllowed()) {
                return;
            }
        }
        if (mc != null && mc.thePlayer != null && mc.theWorld != null) {
            int slot = MathHelper.clamp(toolSlot, 0, 8);
            ItemStack held = mc.thePlayer.inventory.getStackInSlot(slot);
            if (held != null && held.getItem() instanceof ItemBlock) {
                com.rtsforeman.legacy.world.BlockPos3 targetPos = resolveTargetBlockPos(mc.theWorld, hit);
                if (targetPos != null) {
                    net.minecraftforge.common.util.ForgeDirection facing =
                            com.rtsforeman.legacy.building.projection.ProjectionManager.get().getPlacementFacing();
                    com.rtsforeman.legacy.building.projection.ProjectionManager.get().addProjection(
                            mc.theWorld, targetPos, held, facing, "", true);
                }
            }
        }
    }

    public void useItemInAirWithToolSlot(RayTraceResult hit, int toolSlot, Vec3d rayOrigin, Vec3d rayDir,
                                         Runnable beginRemoteMenuOpenGrace) {
        // 纯客户端模式：不发送远程使用物品的服务端数据包。
    }

    public void interactBlockWithPinnedItem(RayTraceResult hit, String itemId, Vec3d rayOrigin, Vec3d rayDir,
                                            Runnable beginRemoteMenuOpenGrace) {
        if (hit == null || !com.rtsforeman.legacy.building.projection.ProjectionManager.get().isProjectionModeEnabled()) return;
        ItemStack proto = resolveProjectionPrototype();
        if (proto == null || !(proto.getItem() instanceof ItemBlock)) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) return;
        com.rtsforeman.legacy.world.BlockPos3 targetPos = resolveTargetBlockPos(mc.theWorld, hit);
        if (targetPos == null) return;
        net.minecraftforge.common.util.ForgeDirection facing =
                com.rtsforeman.legacy.building.projection.ProjectionManager.get().getPlacementFacing();
        com.rtsforeman.legacy.building.projection.ProjectionManager.get().addProjection(
                mc.theWorld, targetPos, proto, facing, "", true);
    }

    public void interactEntityWithToolSlot(int entityId, Vec3d hitLocation, int toolSlot, Vec3d rayOrigin, Vec3d rayDir,
                                           Runnable beginRemoteMenuOpenGrace) {
        // 纯客户端模式：不发送远程实体交互的服务端数据包。
    }

    public void interactEntityWithPinnedItem(int entityId, Vec3d hitLocation, String itemId, Vec3d rayOrigin, Vec3d rayDir,
                                             Runnable beginRemoteMenuOpenGrace) {
        // 纯客户端模式：不发送远程实体交互的服务端数据包。
    }

    // =========================================================================
    //  破坏操作
    // =========================================================================

    public void breakPlaced(BlockPos pos, EnumFacing face, boolean allowAdjacentFallback) {
        // 纯客户端合规模式：优先移除 GhostProjection；否则将真实世界方块加入精准拆除队列。
        if (pos == null) return;
        com.rtsforeman.legacy.world.BlockPos3 pos3 = new com.rtsforeman.legacy.world.BlockPos3(pos.getX(), pos.getY(), pos.getZ());
        if (com.rtsforeman.legacy.building.projection.ProjectionManager.get().removeProjection(pos3) != null) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.theWorld != null) {
            com.rtsforeman.legacy.building.projection.DemolitionManager.get().addTarget(mc.theWorld, pos3, true);
        }
    }

    // =========================================================================
    //  旋转操作
    // =========================================================================

    public void rotateBlock(BlockPos pos) {
        // 纯客户端模式：旋转客户端本地 pos 处的 GhostProjection（零服务端旋转数据包）。
        if (pos == null) return;
        com.rtsforeman.legacy.building.projection.ProjectionManager.get().rotateProjection(
                new com.rtsforeman.legacy.world.BlockPos3(pos.getX(), pos.getY(), pos.getZ()), 1, true);
    }

    public void rotateBlockStep(
            BlockPos pos,
            EnumFacing axisDirection,
            int quarterTurns) {
        if (pos != null && quarterTurns != 0) {
            com.rtsforeman.legacy.building.projection.ProjectionManager.get().rotateProjection(
                    new com.rtsforeman.legacy.world.BlockPos3(pos.getX(), pos.getY(), pos.getZ()), quarterTurns, true);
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
    //  内部辅助方法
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
    //  供控制器回调使用的公开辅助方法
    // =========================================================================

    /** 根据存储条目刷新当前选中物品的预览状态 */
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
        // 纯客户端幽灵投影模式：即便服务端远程存储快照数量为 0，玩家也始终可以投射任意方块
        // （后续会由自动合成 + AE2 自动补齐所需材料）。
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
