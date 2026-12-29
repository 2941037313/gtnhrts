package com.rtsforeman.legacy.api.ui;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.features.crops.CropsFarmZone;
import com.rtsforeman.legacy.features.crops.CropsFarmZoneStore;
import com.rtsforeman.legacy.production.lines.ProductionLine;
import com.rtsforeman.legacy.production.lines.ProductionLineStore;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import com.rtsforeman.legacy.world.StorageAccessConfig.AreaScope;
import com.rtsforeman.legacy.world.StorageAccessConfig.MachineRule;

/**
 * 保存普通视角点选和 3D 框选共用的工作区、名单、产线或农田草稿。
 *
 * <p>零 Minecraft 渲染或 LWJGL 依赖，便于单元测试在无头模式下完整验证整个生命周期。</p>
 */
public final class RegionDrawDraft {

    public enum TargetKind {
        MACHINE_WHITELIST,
        MACHINE_BLACKLIST,
        STORAGE_WHITELIST,
        STORAGE_BLACKLIST,
        PASSIVE_PROTECTION,
        PRODUCTION_LINE,
        CROP_FARM,
        WORK_AREA
    }

    public static final String ROUTE_STORAGE = "STORAGE";
    public static final String ROUTE_LINES = "LINES";

    public static final String ROUTE_CROPS = "SPECIAL";
    private static volatile RegionDrawDraft activeDraft;
    private final String farmId;
    private final String farmWorld;
    private final String accessWorld;
    public final AreaScope areaScope;

    public final TargetKind kind;
    public final String label;
    public final ProductionLine.Mode lineMode;
    /** 当从路由 6 重新框选现有 {@link ProductionLine} 的三维包围盒时非空。 */
    public final String existingLineId;
    public final MachineIoDraft machineIo;
    public final String returnRouteName;

    private RegionDrawDraft(TargetKind kind,
                            String label,
                            ProductionLine.Mode lineMode,
                            String existingLineId,
                            String returnRouteName) {
        this(kind, label, lineMode, existingLineId, returnRouteName, null);
    }

    private RegionDrawDraft(TargetKind kind, String label, ProductionLine.Mode lineMode,
                            String existingLineId, String returnRouteName, AreaScope areaScope) {
        this.areaScope = areaScope;
        this.accessWorld = ROUTE_STORAGE.equals(returnRouteName) ? StorageAccessConfig.get().worldId() : null;
        this.kind = kind != null ? kind : TargetKind.STORAGE_WHITELIST;
        this.farmId = this.kind == TargetKind.CROP_FARM ? existingLineId : null;
        this.farmWorld = this.kind == TargetKind.CROP_FARM
                ? CropsFarmZoneStore.get().worldId() : null;
        this.label = (label == null || label.trim().isEmpty()) ? defaultLabelFor(this.kind, lineMode) : label.trim();
        this.lineMode = lineMode;
        if (this.kind == TargetKind.PRODUCTION_LINE && lineMode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) {
            ProductionLineStore.get().ensureLoadedCurrent();
            machineIo = new MachineIoDraft(ProductionLineStore.get().getRevision());
            machineIo.preview(ProductionLineStore.get().getLine(existingLineId));
        } else {
            machineIo = null;
        }
        this.existingLineId = (this.kind != TargetKind.PRODUCTION_LINE || existingLineId == null || existingLineId.trim().isEmpty()) ? null : existingLineId.trim();
        this.returnRouteName = (returnRouteName == null || returnRouteName.trim().isEmpty()) ? ROUTE_STORAGE : returnRouteName;
    }

    private static String defaultLabelFor(TargetKind kind, ProductionLine.Mode mode) {
        switch (kind) {
            case WORK_AREA:
                return RtsI18n.zhEn("工作区域", "Work area");
            case MACHINE_WHITELIST:
                return RtsI18n.zhEn("机器白名单", "Allowed machines");
            case MACHINE_BLACKLIST:
                return RtsI18n.zhEn("机器黑名单", "Blocked machines");
            case STORAGE_WHITELIST:
                return RtsI18n.zhEn("白名单仓储区", "Whitelist Storage Zone");
            case STORAGE_BLACKLIST:
                return RtsI18n.zhEn("黑名单仓储区", "Blacklist Storage Zone");
            case PASSIVE_PROTECTION:
                return RtsI18n.zhEn("被动产线保护区", "Passive Line Protection Zone");
            case CROP_FARM:
                return RtsI18n.zhEn("杂交农田", "Breeding plot");
            case PRODUCTION_LINE:
                if (mode == ProductionLine.Mode.BLACK_BOX) return RtsI18n.zhEn("黑箱产线", "Black-Box Line");
                if (mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) return RtsI18n.zhEn("外置 IO", "External IO");
                return RtsI18n.zhEn("被动产线", "Passive Line");
            default:
                return RtsI18n.zhEn("3D 区域", "3D Region");
        }
    }

    /** 记录开始框选时的世界和维度，切换后不把旧角点写入新世界。 */
    public static synchronized RegionDrawDraft beginWorkArea(String label, AreaScope scope) {
        StorageAccessConfig.get().ensureLoadedCurrent();
        activeDraft = new RegionDrawDraft(TargetKind.WORK_AREA, label, null, null, ROUTE_STORAGE,
                scope == null ? AreaScope.BOTH : scope);
        return activeDraft;
    }

    /** 开始一次由路由 5（机器和仓储名单 / 被动产线保护）发起的 3D 手动区域框选。 */
    public static synchronized RegionDrawDraft beginStorageRegion(TargetKind kind, String label) {
        if (kind == TargetKind.WORK_AREA) return beginWorkArea(label, AreaScope.BOTH);
        StorageAccessConfig.get().ensureLoadedCurrent();
        TargetKind resolved = (kind == null || kind == TargetKind.PRODUCTION_LINE || kind == TargetKind.CROP_FARM)
                ? TargetKind.STORAGE_WHITELIST : kind;
        RegionDrawDraft draft = new RegionDrawDraft(resolved, label, null, null, ROUTE_STORAGE);
        activeDraft = draft;
        return draft;
    }

    /** 开始一次由路由 6 发起、用于新建 {@link ProductionLine} 的 3D 手动区域框选。 */
    public static synchronized RegionDrawDraft beginProductionLine(String name, ProductionLine.Mode mode) {
        return beginProductionLine(null, name, mode);
    }

    /**
     * 开始一次由路由 6 发起的 {@link ProductionLine} 3D 手动区域框选。
     * 当 {@code existingLineId} 非空时，提交选区将原地更新该产线的三维包围盒。
     */
    public static synchronized RegionDrawDraft beginProductionLine(String existingLineId,
                                                                   String name,
                                                                   ProductionLine.Mode mode) {
        ProductionLine.Mode resolvedMode = mode != null ? mode : ProductionLine.Mode.PASSIVE;
        RegionDrawDraft draft = new RegionDrawDraft(
                TargetKind.PRODUCTION_LINE, name, resolvedMode, existingLineId, ROUTE_LINES);
        activeDraft = draft;
        return draft;
    }

    public static synchronized RegionDrawDraft beginFarm(String name, String existingFarmId) {
        activeDraft = new RegionDrawDraft(TargetKind.CROP_FARM, name, null, existingFarmId, ROUTE_CROPS);
        return activeDraft;
    }

    public static boolean drawingFarm() {
        RegionDrawDraft d = activeDraft;
        return d != null && d.kind == TargetKind.CROP_FARM;
    }

    /** 鼠标命中地面方块，作物架在它上面一格。 */
    public static int farmCropY(BlockPos3 a, BlockPos3 b) {
        if (a == null || b == null || a.y != b.y || a.y < 2 || a.y > 249
                || Math.abs((long)a.x - b.x) < 2 || Math.abs((long)a.z - b.z) < 2) return -1;
        return a.y + 1;
    }

    public static RegionDrawDraft getActive() {
        return activeDraft;
    }

    public static MachineIoDraft machineIo() {
        RegionDrawDraft draft = activeDraft;
        return draft == null ? null : draft.machineIo;
    }

    public static synchronized void clear() {
        activeDraft = null;
    }

    public boolean isRedraw() {
        return farmId != null || (kind == TargetKind.PRODUCTION_LINE && existingLineId != null && !existingLineId.isEmpty());
    }

    /** 将当前草稿的目标类型映射为 {@code Builder3DHud} 所需的 3D 预览颜色标识。 */
    public String previewColorKind() {
        switch (kind) {
            case WORK_AREA:
                return "workArea";
            case MACHINE_WHITELIST:
            case STORAGE_WHITELIST:
                return "whitelist";
            case MACHINE_BLACKLIST:
            case STORAGE_BLACKLIST:
                return "blacklist";
            case PASSIVE_PROTECTION:
                return "passive";
            case PRODUCTION_LINE:
                return "line";
            default:
                return "whitelist";
        }
    }

    /**
     * 纯 Java 包围盒归一化辅助方法，返回满足 {@code min.x <= max.x}、{@code min.y <= max.y}、
     * {@code min.z <= max.z} 的 {@code [minCorner, maxCorner]}。
     */
    public static BlockPos3[] normalizeBox(BlockPos3 corner1, BlockPos3 corner2) {
        if (corner1 == null || corner2 == null) {
            throw new IllegalArgumentException("Region corners must not be null");
        }
        BlockPos3 min = new BlockPos3(
                Math.min(corner1.x, corner2.x),
                Math.min(corner1.y, corner2.y),
                Math.min(corner1.z, corner2.z));
        BlockPos3 max = new BlockPos3(
                Math.max(corner1.x, corner2.x),
                Math.max(corner1.y, corner2.y),
                Math.max(corner1.z, corner2.z));
        return new BlockPos3[] { min, max };
    }

    /**
     * 归一化两个角点，按草稿类型保存。工作区或农田校验失败时保留草稿供重选。
     */
    public static synchronized UiActionResult commitActive(BlockPos3 corner1, BlockPos3 corner2) {
        RegionDrawDraft draft = activeDraft;
        if (draft == null) {
            return UiActionResult.fail("NO_DRAFT", RtsI18n.zhEn("当前没有待保存的选区。", "No active region selection."));
        }
        if (draft.machineIo != null) {
            UiActionResult result = ProductionLineUiApi.get().saveMachineIo(draft);
            if (result.ok) clear();
            return result;
        }
        if (corner1 == null || corner2 == null) {
            return UiActionResult.fail("INVALID_REGION", RtsI18n.zhEn("请先选择两个角点。", "Select both corners before saving."));
        }

        BlockPos3[] norm = normalizeBox(corner1, corner2);
        BlockPos3 min = norm[0];
        BlockPos3 max = norm[1];
        String coords = "[" + min.x + "," + min.y + "," + min.z + " -> " + max.x + "," + max.y + "," + max.z + "]";

        StorageAccessConfig config = StorageAccessConfig.get();
        if (draft.accessWorld != null) {
            config.ensureLoadedCurrent();
            if (draft.accessWorld.isEmpty() || !draft.accessWorld.equals(config.worldId())) {
                return UiActionResult.fail("WORLD_CHANGED", RtsI18n.zhEn(
                        "当前世界或维度已改变，请取消后重选", "World or dimension changed. Cancel and start again."));
            }
        }
        UiActionResult res;
        switch (draft.kind) {
            case MACHINE_WHITELIST:
            case MACHINE_BLACKLIST:
                config.addMachineRegion(draft.kind == TargetKind.MACHINE_WHITELIST
                        ? MachineRule.WHITELIST : MachineRule.BLACKLIST, draft.label, min, max);
                res = UiActionResult.ok(RtsI18n.zhEn("已保存机器区域「" + draft.label + "」 " + coords,
                        "Saved machine area " + draft.label + " " + coords));
                break;
            case WORK_AREA: {
                if (!config.addWorkArea(draft.label, draft.areaScope, min, max)) {
                    return UiActionResult.fail("INVALID_WORK_AREA", RtsI18n.zhEn(
                            "工作区重复或坐标无效，请重新框选", "Duplicate or invalid work area. Select a different box."));
                }
                res = UiActionResult.ok(RtsI18n.zhEn("已保存工作区「" + draft.label + "」 " + coords,
                        "Saved work area " + draft.label + " " + coords));
                break;
            }
            case STORAGE_WHITELIST:
                StorageUiApi.get().addWhitelistRegion(draft.label, min, max);
                String tip = config.getFilterMode() == StorageAccessConfig.StorageFilterMode.WHITELIST
                        ? RtsI18n.zhEn(" · 可在终端巡查仓库", " · Scan storage in Terminal")
                        : RtsI18n.zhEn(" · 仅限白名单需在工作区切换仓储模式", " · Choose whitelist mode to exclude unlisted storage");
                res = UiActionResult.ok(RtsI18n.zhEn("已保存白名单仓储区「" + draft.label + "」",
                        "Saved whitelist storage zone \"" + draft.label + "\"") + tip);
                break;
            case STORAGE_BLACKLIST:
                StorageUiApi.get().addBlacklistRegion(draft.label, min, max);
                res = UiActionResult.ok(RtsI18n.zhEn("已保存黑名单仓储区「" + draft.label + "」 " + coords,
                        "Saved blacklist storage zone \"" + draft.label + "\" " + coords));
                break;
            case PASSIVE_PROTECTION:
                StorageUiApi.get().addPassiveRegion(draft.label, min, max);
                res = UiActionResult.ok(RtsI18n.zhEn("已保存被动保护区「" + draft.label + "」 " + coords,
                        "Saved passive protection zone \"" + draft.label + "\" " + coords));
                break;
            case CROP_FARM: {
                int y = farmCropY(min,max);
                if (y < 0) return UiActionResult.fail("INVALID_FARM", "请在同一高度点选两块地面，农田至少 3×3，地面 Y 为 2–249");
                CropsFarmZoneStore store = CropsFarmZoneStore.get();
                if (draft.farmWorld.isEmpty() || !draft.farmWorld.equals(store.worldId()))
                    return UiActionResult.fail("WORLD_CHANGED", "当前世界或维度已改变，请取消后重选");
                CropsFarmZone old = store.getZone(draft.farmId);
                if (draft.farmId != null && old == null) return UiActionResult.fail("MISSING_FARM", "农田已删除，请重新选择");
                if (old != null && CropsUiApi.get().getStatus().active)
                    return UiActionResult.fail("BUSY", "请停止育种后再重划农田");
                res = CropsUiApi.get().createAndSaveZone(draft.farmId,draft.label,min.x,min.z,max.x,max.z,y,
                        old == null ? null : old.underSoilBlock);
                if (!res.ok) return res;
                break;
            }
            case PRODUCTION_LINE:
                if (draft.isRedraw()) {
                    res = ProductionLineUiApi.get().updateLineRegion(draft.existingLineId, min, max);
                } else {
                    res = ProductionLineUiApi.get().createLineInRegion(draft.label, draft.lineMode, min, max);
                }
                break;
            default:
                res = UiActionResult.fail("UNKNOWN_KIND", RtsI18n.zhEn("未知的区域划定类型。", "Unknown region selection kind."));
                break;
        }
        if (res.ok) clear();
        return res;
    }
}
