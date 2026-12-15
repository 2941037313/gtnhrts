package com.gtnhrts.building.topdown.client.screen.blueprint;

import com.gtnhrts.building.topdown.Config;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.common.blueprint.transform.BlueprintTransform;
import com.gtnhrts.building.projection.GhostProjection;
import com.gtnhrts.building.projection.BlueprintSetup;
import com.gtnhrts.building.projection.ProjectionManager;
import com.gtnhrts.building.topdown.common.blueprint.model.RtsBlueprintBlock;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.building.topdown.network.blueprint.S2CBlueprintStatusPayload;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import com.gtnhrts.building.topdown.platform.math.EnumFacing;
import com.gtnhrts.building.topdown.platform.math.BlockPos;
import com.gtnhrts.building.topdown.platform.math.MathHelper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import static com.gtnhrts.building.topdown.client.screen.blueprint.BlueprintMaterialInspector.hasEnoughMaterials;

/**
 * 蓝图放置会话的唯一 owner：负责旋转、固定锚点、虚影生成、微调与投影队列提交。
 *
 * <p>它不扫描蓝图库、不处理捕获区，也不绘制任何控件。蓝图条目由仓储 owner 注入，
 * 这样切换条目时旋转默认值和固定虚影只存在一条状态路径。</p>
 */
final class BlueprintPlacementSession {
    private final Supplier<BlueprintEntry> selectedEntry;
    private final BlueprintLibraryRepository.StatusSink status;
    private int yRotationSteps;
    private int xRotationSteps;
    private int zRotationSteps;
    private BlockPos pinnedAnchor;
    private BlockPos anchorOffset;
    private BlueprintGhostPreview lastPreview;
    private BlockPos lastAnchor;
    private int lastYRotation;

    BlueprintPlacementSession(Supplier<BlueprintEntry> selectedEntry,
            BlueprintLibraryRepository.StatusSink status) {
        this.selectedEntry = selectedEntry;
        this.status = status;
    }

    private void invalidateGeometry() {
        anchorOffset = null;
        lastPreview = null;
        lastAnchor = null;
    }

    void onSelectionChanged(BlueprintEntry entry) {
        invalidateGeometry();
        pinnedAnchor = null;
        RotationPreset preset = entry == null
                ? null
                : BlueprintRotationDefaults.rotationFor(entry.fileName());
        yRotationSteps = preset == null ? 0 : BlueprintTransform.normalizeSteps(preset.y());
        xRotationSteps = preset == null ? 0 : BlueprintTransform.normalizeSteps(preset.x());
        zRotationSteps = preset == null ? 0 : BlueprintTransform.normalizeSteps(preset.z());
    }

    boolean hasSelection() {
        BlueprintEntry entry = selectedEntry.get();
        return entry != null && entry.blockCount() > 0 && entry.error().trim().isEmpty();
    }

    int yRotationSteps() {
        return yRotationSteps;
    }

    int xRotationSteps() {
        return xRotationSteps;
    }

    int zRotationSteps() {
        return zRotationSteps;
    }

    BlockPos pinnedAnchor() {
        return pinnedAnchor;
    }

    boolean hasPinnedPreview() {
        return pinnedAnchor != null && hasSelection();
    }

    boolean pin(BlockPos anchor) {
        if (!Config.areBlueprintsEnabled()) {
            status.set(S2CBlueprintStatusPayload.ERROR,
                    "screen.rtsbuilding.blueprints.status.disabled", "");
            return false;
        }
        if (!hasSelection() || anchor == null) {
            status.set(S2CBlueprintStatusPayload.ERROR,
                    "screen.rtsbuilding.blueprints.status.no_selection", "");
            return false;
        }
        pinnedAnchor = anchor.toImmutable();
        status.set(S2CBlueprintStatusPayload.INFO,
                "screen.rtsbuilding.blueprints.status.preview_pinned", shortPos(pinnedAnchor));
        return true;
    }

    BlockPos anchorForCursorTarget(BlockPos cursorTarget) {
        if (cursorTarget == null) return null;
        // 同一张蓝图旋转之前，底部中心到锚点的距离不变。移动鼠标无需重新遍历全图。
        if (anchorOffset == null) {
            anchorOffset = BlueprintPlacementPreviewFactory.anchorForCursorTarget(
                    selectedEntry.get(), BlockPos.ORIGIN, yRotationSteps, xRotationSteps, zRotationSteps);
        }
        return cursorTarget.add(anchorOffset);
    }

    BlueprintGhostPreview createGhostPreview(BlockPos anchor, int requestedYRotation,
            ClientRtsController controller) {
        BlueprintEntry entry = selectedEntry.get();
        if (!Config.areBlueprintsEnabled() || anchor == null
                || entry == null || !entry.error().trim().isEmpty()) {
            return BlueprintGhostPreview.EMPTY;
        }
        boolean ready = hasEnoughMaterials(entry, controller);
        if (lastPreview == null || !anchor.equals(lastAnchor) || lastYRotation != requestedYRotation
                || lastPreview.materialsReady() != ready
                || lastPreview.blocks().size() != Math.min(entry.blockCount(), Config.maxBlueprintBlocks())) {
            lastPreview = BlueprintPlacementPreviewFactory.create(entry, anchor, requestedYRotation,
                    xRotationSteps, zRotationSteps, Config.maxBlueprintBlocks(), ready);
            lastAnchor = anchor.toImmutable();
            lastYRotation = requestedYRotation;
        }
        return lastPreview;
    }

    private boolean reject(String reason, String detail) {
        status.set(S2CBlueprintStatusPayload.ERROR, "screen.rtsbuilding.blueprints.status." + reason, detail);
        return false;
    }

    boolean place(BlockPos anchor, int yRotation, int xRotation, int zRotation) {
        if (!Config.areBlueprintsEnabled()) return reject("disabled", "");
        if (!requireSelection()) return false;
        Minecraft mc = Minecraft.getMinecraft();
        World world = mc == null ? null : mc.theWorld;
        if (anchor == null || world == null) return reject("no_preview", "");
        BlueprintEntry entry = selectedEntry.get();
        int limit = Config.maxBlueprintBlocks();
        if (entry.blockCount() > limit) return reject("block_limit", String.valueOf(limit));
        BlueprintGhostPreview preview = BlueprintPlacementPreviewFactory.create(
                entry, anchor, yRotation, xRotation, zRotation, limit, true);
        if (preview.truncated() || preview.blocks().size() != entry.blockCount()) {
            return reject("block_limit", String.valueOf(limit));
        }

        // 预览与原始方块按相同顺序排列。先检查整份蓝图，任何冲突都不能留下半份队列。
        ProjectionManager manager = ProjectionManager.get();
        int dimension = ProjectionManager.dimensionOf(world);
        List<GhostProjection> batch = new ArrayList<>(entry.blockCount());
        java.util.Map<BlockPos3, GhostProjection> targets = new java.util.HashMap<>();
        Set<BlockPos3> positions = new HashSet<>();
        for (int i = 0; i < preview.blocks().size(); i++) {
            BlueprintGhostBlock ghost = preview.blocks().get(i);
            BlockPos p = ghost.pos();
            if (p.getY() < 0 || p.getY() >= world.getHeight()) return reject("out_of_bounds", shortPos(p));
            BlockPos3 pos = new BlockPos3(p.getX(), p.getY(), p.getZ());
            if (!positions.add(pos)) return reject("conflict", shortPos(p));

            RtsBlueprintBlock original = entry.blueprint().blocks().get(i);
            ItemStack stack = BlueprintMaterial.resolveStack(original, ghost.state());
            GhostProjection existing = manager.getProjection(dimension, pos);
            if (stack == null) {
                // 已手动放好的水源等可以保留，但未知机器绝不能按相同的底座判定为已放好。
                if (existing == null && !ghost.missing() && ghost.state() != null
                        && !"gregtech:gt.blockmachines".equals(net.minecraft.block.Block.blockRegistry
                                .getNameForObject(ghost.state().getBlock()))
                        && world.getBlock(pos.x, pos.y, pos.z) == ghost.state().getBlock()
                        && world.getBlockMetadata(pos.x, pos.y, pos.z) == ghost.state().getMetadata()) continue;
                return reject("unresolved", shortPos(p));
            }
            ItemKey key = ItemKeyAdapter.fromStack(stack);
            if (key == null) return reject("unresolved", shortPos(p));
            BlueprintSetup setup = null;
            ForgeDirection facing = manager.getPlacementFacing();
            if ("gregtech:gt.blockmachines".equals(key.registryId)) {
                NBTTagCompound tag = original.blockEntityTag();
                facing = machineFacing(tag, facing, yRotation, xRotation, zRotation);
                if (tag != null && tag.getBoolean("rtsConfig")) {
                    if (xRotation != 0 || zRotation != 0) return reject("conflict", shortPos(p));
                    if (tag.hasKey("mConnections", 99)) {
                        int mask = tag.getInteger("mConnections");
                        if (mask < 1 || mask > 63) return reject("unresolved", shortPos(p));
                        List<ForgeDirection> sides = new ArrayList<>();
                        for (ForgeDirection dir : ForgeDirection.VALID_DIRECTIONS) {
                            if ((mask & dir.flag) != 0) sides.add(rotateFace(dir, dir, yRotation, 0, 0));
                        }
                        facing = ForgeDirection.UNKNOWN;
                        setup = new BlueprintSetup(sides);
                    } else {
                        int circuit = tag.getInteger("rtsCircuit");
                        int main = tag.getInteger("mMainFacing");
                        if (!tag.hasKey("rtsCircuit", 99) || circuit < 0 || circuit > 24 || main < 2 || main > 5
                                || !tag.hasKey("mFluidTransfer", 99) || !tag.hasKey("mItemTransfer", 99)
                                || !tag.hasKey("mFacing", 99) || tag.getInteger("mFacing") != (main ^ 1)) {
                            return reject("unresolved", shortPos(p));
                        }
                        facing = rotateFace(ForgeDirection.getOrientation(main), facing, yRotation, 0, 0);
                        setup = new BlueprintSetup(circuit == 0 ? -1 : circuit,
                                tag.getBoolean("mFluidTransfer"), tag.getBoolean("mItemTransfer"));
                    }
                }
            }
            if (existing != null) {
                if (!key.equals(existing.itemKey) || ("gregtech:gt.blockmachines".equals(key.registryId)
                        && existing.getDesiredFacing() != facing)) return reject("conflict", shortPos(p));
                targets.put(pos, existing);
                continue;
            }
            GhostProjection projection = new GhostProjection(pos, key, stack, facing, entry.name(), dimension);
            projection.setup = setup;
            targets.put(pos, projection);
            batch.add(projection);
        }
        for (GhostProjection projection : batch) {
            if (projection.setup != null && !projection.setup.bind(projection.pos, targets)) {
                return reject("conflict", projection.pos.toString());
            }
        }
        int added = manager.addProjectionsBatch(world, batch, entry.name());
        if (added == 0) {
            status.set(S2CBlueprintStatusPayload.INFO, "screen.rtsbuilding.blueprints.status.already_placed", "");
            return false;
        }
        pinnedAnchor = null;
        status.set(S2CBlueprintStatusPayload.SUCCESS, "screen.rtsbuilding.blueprints.status.projected", String.valueOf(added));
        return true;
    }

    /** 朝向是一个方向向量，沿用方块坐标的旋转次序，不加锚点位移。 */
    static ForgeDirection machineFacing(NBTTagCompound tag, ForgeDirection fallback, int y, int x, int z) {
        if (tag == null || !tag.hasKey("mFacing", 99)) return fallback;
        int side = tag.getInteger("mFacing");
        if (side < 0 || side >= ForgeDirection.VALID_DIRECTIONS.length) return fallback;
        return rotateFace(ForgeDirection.getOrientation(side), fallback, y, x, z);
    }

    private static ForgeDirection rotateFace(ForgeDirection face, ForgeDirection fallback, int y, int x, int z) {
        BlockPos rotated = BlueprintTransform.rotate(new BlockPos(face.offsetX, face.offsetY, face.offsetZ), y, x, z);
        for (ForgeDirection dir : ForgeDirection.VALID_DIRECTIONS) {
            if (dir.offsetX == rotated.getX() && dir.offsetY == rotated.getY()
                    && dir.offsetZ == rotated.getZ()) return dir;
        }
        return fallback;
    }

    boolean confirmPinnedPreview() {
        if (pinnedAnchor == null) return reject("no_preview", "");
        return place(pinnedAnchor, yRotationSteps, xRotationSteps, zRotationSteps);
    }

    boolean rotateY(int step) {
        if (!requireSelection()) return false;
        yRotationSteps = BlueprintTransform.normalizeSteps(yRotationSteps + step);
        return rememberRotation();
    }

    boolean rotateX(int step) {
        if (!requireSelection()) return false;
        xRotationSteps = BlueprintTransform.normalizeSteps(xRotationSteps + step);
        return rememberRotation();
    }

    boolean rotateZ(int step) {
        if (!requireSelection()) return false;
        zRotationSteps = BlueprintTransform.normalizeSteps(zRotationSteps + step);
        return rememberRotation();
    }

    void resetRotation() {
        if (!requireSelection()) return;
        yRotationSteps = 0;
        xRotationSteps = 0;
        zRotationSteps = 0;
        rememberRotation();
    }

    boolean nudge(int dx, int dy, int dz, ClientRtsController controller) {
        if (pinnedAnchor == null) {
            status.set(S2CBlueprintStatusPayload.ERROR,
                    "screen.rtsbuilding.blueprints.status.no_preview", "");
            return true;
        }
        BlockPos next = clampAnchor(pinnedAnchor.add(dx, dy, dz), controller);
        if (next.equals(pinnedAnchor)) {
            status.set(S2CBlueprintStatusPayload.INFO,
                    "screen.rtsbuilding.blueprints.status.nudge_blocked", "");
            return true;
        }
        pinnedAnchor = next.toImmutable();
        status.set(S2CBlueprintStatusPayload.INFO,
                "screen.rtsbuilding.blueprints.status.nudged", shortPos(pinnedAnchor));
        return true;
    }

    boolean setPinnedAnchor(BlockPos anchor, ClientRtsController controller) {
        if (anchor == null) {
            status.set(S2CBlueprintStatusPayload.ERROR,
                    "screen.rtsbuilding.blueprints.status.no_preview", "");
            return true;
        }
        pinnedAnchor = clampAnchor(anchor, controller).toImmutable();
        status.set(S2CBlueprintStatusPayload.INFO,
                "screen.rtsbuilding.blueprints.status.nudged", shortPos(pinnedAnchor));
        return true;
    }

    boolean nudgeRelative(int rightSteps, int forwardSteps, int upSteps,
            ClientRtsController controller) {
        EnumFacing forward = currentHorizontalFacingDirection();
        EnumFacing right = rightOf(forward);
        int dx = forward.getXOffset() * forwardSteps + right.getXOffset() * rightSteps;
        int dz = forward.getZOffset() * forwardSteps + right.getZOffset() * rightSteps;
        return nudge(dx, upSteps, dz, controller);
    }

    void clear() {
        invalidateGeometry();
        pinnedAnchor = null;
        yRotationSteps = 0;
        xRotationSteps = 0;
        zRotationSteps = 0;
    }

    void clearPinnedAnchor() {
        pinnedAnchor = null;
    }

    private boolean requireSelection() {
        if (hasSelection()) return true;
        status.set(S2CBlueprintStatusPayload.ERROR,
                "screen.rtsbuilding.blueprints.status.no_selection", "");
        return false;
    }

    private boolean rememberRotation() {
        invalidateGeometry();
        BlueprintEntry entry = selectedEntry.get();
        if (entry == null || !entry.error().trim().isEmpty()) return false;
        IOException error = BlueprintRotationDefaults.remember(
                entry.fileName(), yRotationSteps, xRotationSteps, zRotationSteps);
        if (error != null) {
            status.set(S2CBlueprintStatusPayload.ERROR,
                    "screen.rtsbuilding.blueprints.status.save_failed", error.getMessage());
            return false;
        }
        status.set(S2CBlueprintStatusPayload.INFO,
                "screen.rtsbuilding.blueprints.status.rotated", "");
        return true;
    }

    private static EnumFacing currentHorizontalFacingDirection() {
        Minecraft minecraft = Minecraft.getMinecraft();
        Entity camera = minecraft == null ? null : minecraft.renderViewEntity;
        if (camera != null) return EnumFacing.fromAngle(camera.rotationYaw);
        if (minecraft != null && minecraft.thePlayer != null) return EnumFacing.fromAngle(minecraft.thePlayer.rotationYaw);
        return EnumFacing.SOUTH;
    }

    private static EnumFacing rightOf(EnumFacing forward) {
        return forward.getAxis().isHorizontal() ? forward.rotateY() : EnumFacing.WEST;
    }

    private static BlockPos clampAnchor(BlockPos pos, ClientRtsController controller) {
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        y = MathHelper.clamp(y, 0, 255);
        if (controller != null && controller.hasBounds()) {
            double halfExtent = controller.getMaxRadius() + 8.0D;
            int minX = MathHelper.ceil(controller.getAnchorX() - halfExtent - 0.5D);
            int maxX = MathHelper.floor(controller.getAnchorX() + halfExtent - 0.5D);
            int minZ = MathHelper.ceil(controller.getAnchorZ() - halfExtent - 0.5D);
            int maxZ = MathHelper.floor(controller.getAnchorZ() + halfExtent - 0.5D);
            if (minX <= maxX) x = MathHelper.clamp(x, minX, maxX);
            if (minZ <= maxZ) z = MathHelper.clamp(z, minZ, maxZ);
        }
        return new BlockPos(x, y, z);
    }

    private static String shortPos(BlockPos pos) {
        return pos == null ? "-" : pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
    }
}
