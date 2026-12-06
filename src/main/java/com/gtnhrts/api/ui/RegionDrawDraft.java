package com.gtnhrts.api.ui;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.lines.ProductionLine;

/**
 * Pure-Java headless-safe cross-package contract bridging 2D Route 5 (Storage Whitelist / Blacklist /
 * Passive Protection) and Route 6 (Production Lines) with 3D Builder Spatial Region Selection ({@code Tool.REGION}).
 *
 * <p>Zero Minecraft rendering or LWJGL dependencies so unit tests can exercise the full lifecycle headlessly.</p>
 */
public final class RegionDrawDraft {

    public enum TargetKind {
        STORAGE_WHITELIST,
        STORAGE_BLACKLIST,
        PASSIVE_PROTECTION,
        PRODUCTION_LINE
    }

    public static final String ROUTE_STORAGE = "STORAGE";
    public static final String ROUTE_LINES = "LINES";

    private static volatile RegionDrawDraft activeDraft;

    public final TargetKind kind;
    public final String label;
    public final ProductionLine.Mode lineMode;
    /** Non-empty when redrawing an existing {@link ProductionLine}'s 3D bounding box from Route 6. */
    public final String existingLineId;
    public final String returnRouteName;

    private RegionDrawDraft(TargetKind kind,
                            String label,
                            ProductionLine.Mode lineMode,
                            String existingLineId,
                            String returnRouteName) {
        this.kind = kind != null ? kind : TargetKind.STORAGE_WHITELIST;
        this.label = (label == null || label.trim().isEmpty()) ? defaultLabelFor(this.kind, lineMode) : label.trim();
        this.lineMode = lineMode;
        this.existingLineId = (existingLineId == null || existingLineId.trim().isEmpty()) ? null : existingLineId.trim();
        this.returnRouteName = (returnRouteName == null || returnRouteName.trim().isEmpty()) ? ROUTE_STORAGE : returnRouteName;
    }

    private static String defaultLabelFor(TargetKind kind, ProductionLine.Mode mode) {
        switch (kind) {
            case STORAGE_WHITELIST:
                return RtsI18n.zhEn("白名单仓储区", "Whitelist Storage Zone");
            case STORAGE_BLACKLIST:
                return RtsI18n.zhEn("黑名单仓储区", "Blacklist Storage Zone");
            case PASSIVE_PROTECTION:
                return RtsI18n.zhEn("被动产线保护区", "Passive Line Protection Zone");
            case PRODUCTION_LINE:
                if (mode == ProductionLine.Mode.BLACK_BOX) return RtsI18n.zhEn("黑箱产线", "Black-Box Line");
                if (mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) return RtsI18n.zhEn("单机代理产线", "Single-Machine Proxy Line");
                return RtsI18n.zhEn("被动产线", "Passive Line");
            default:
                return RtsI18n.zhEn("3D 区域", "3D Region");
        }
    }

    /** Begins a 3D manual region draw requested by Route 5 (Storage Whitelist / Blacklist / Passive Protection). */
    public static synchronized RegionDrawDraft beginStorageRegion(TargetKind kind, String label) {
        TargetKind resolved = (kind == null || kind == TargetKind.PRODUCTION_LINE)
                ? TargetKind.STORAGE_WHITELIST : kind;
        RegionDrawDraft draft = new RegionDrawDraft(resolved, label, null, null, ROUTE_STORAGE);
        activeDraft = draft;
        return draft;
    }

    /** Begins a 3D manual region draw to create a new {@link ProductionLine} from Route 6. */
    public static synchronized RegionDrawDraft beginProductionLine(String name, ProductionLine.Mode mode) {
        return beginProductionLine(null, name, mode);
    }

    /**
     * Begins a 3D manual region draw for a {@link ProductionLine} from Route 6.
     * When {@code existingLineId} is non-empty, committing updates that line's 3D bounding box in-place.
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

    public static RegionDrawDraft getActive() {
        return activeDraft;
    }

    public static synchronized void clear() {
        activeDraft = null;
    }

    public boolean isRedraw() {
        return kind == TargetKind.PRODUCTION_LINE && existingLineId != null && !existingLineId.isEmpty();
    }

    /** Maps this draft's target kind to the 3D preview color identifier expected by {@code Builder3DHud}. */
    public String previewColorKind() {
        switch (kind) {
            case STORAGE_WHITELIST:
                return "whitelist";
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
     * Pure-Java bounding-box normalizer returning {@code [minCorner, maxCorner]} with
     * {@code min.x <= max.x}, {@code min.y <= max.y}, {@code min.z <= max.z}.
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
     * Normalizes {@code (corner1, corner2)}, persists the active draft to the single authoritative store
     * ({@link StorageUiApi} or {@link ProductionLineUiApi}), clears the draft, and returns the action result.
     */
    public static synchronized UiActionResult commitActive(BlockPos3 corner1, BlockPos3 corner2) {
        RegionDrawDraft draft = activeDraft;
        if (draft == null) {
            return UiActionResult.fail("NO_DRAFT", RtsI18n.zhEn("当前没有待提交的 3D 区域划定草稿。", "No active 3D region selection draft to commit."));
        }
        if (corner1 == null || corner2 == null) {
            return UiActionResult.fail("INVALID_REGION", RtsI18n.zhEn("请先在 3D 世界中确定两个角点后再确认保存。", "Please select both corners in the 3D world before confirming."));
        }

        BlockPos3[] norm = normalizeBox(corner1, corner2);
        BlockPos3 min = norm[0];
        BlockPos3 max = norm[1];
        String coords = "[" + min.x + "," + min.y + "," + min.z + " -> " + max.x + "," + max.y + "," + max.z + "]";

        UiActionResult res;
        switch (draft.kind) {
            case STORAGE_WHITELIST:
                StorageUiApi.get().addWhitelistRegion(draft.label, min, max);
                res = UiActionResult.ok(RtsI18n.zhEn("已保存白名单仓储区「" + draft.label + "」 " + coords,
                        "Saved whitelist storage zone \"" + draft.label + "\" " + coords));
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
            case PRODUCTION_LINE:
                if (draft.existingLineId != null && !draft.existingLineId.isEmpty()
                        && ProductionLineUiApi.get().getLine(draft.existingLineId) != null) {
                    res = ProductionLineUiApi.get().updateLineRegion(draft.existingLineId, min, max);
                } else {
                    res = ProductionLineUiApi.get().createLineInRegion(draft.label, draft.lineMode, min, max);
                }
                break;
            default:
                res = UiActionResult.fail("UNKNOWN_KIND", RtsI18n.zhEn("未知的区域划定类型。", "Unknown region selection kind."));
                break;
        }
        activeDraft = null;
        return res;
    }
}
