package com.gtnhrts.api.ui;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.lines.ProductionLine;
import com.gtnhrts.lines.ProductionLineStore;
import com.gtnhrts.world.PassiveBlacklistStore;

import java.util.Collections;
import java.util.List;

/**
 * Complete UI API for Black-Box, Passive, and Single-Machine Proxy Production Lines.
 */
public final class ProductionLineUiApi {
    private static final ProductionLineUiApi INSTANCE = new ProductionLineUiApi();

    private ProductionLineUiApi() {}

    public static ProductionLineUiApi get() {
        return INSTANCE;
    }

    public List<ProductionLine> getAllLines() {
        ProductionLineStore.get().ensureLoadedCurrent();
        return ProductionLineStore.get().getAllLines();
    }

    public List<ProductionLine> getLinesByMode(ProductionLine.Mode mode) {
        ProductionLineStore.get().ensureLoadedCurrent();
        return ProductionLineStore.get().getLinesByMode(mode);
    }

    public ProductionLine getLine(String id) {
        ProductionLineStore.get().ensureLoadedCurrent();
        return ProductionLineStore.get().getLine(id);
    }

    public String nextUniqueId(String prefix) {
        ProductionLineStore.get().ensureLoadedCurrent();
        return ProductionLineStore.get().nextUniqueId(prefix);
    }

    public static String formatModeLabel(ProductionLine.Mode mode) {
        if (mode == null) return RtsI18n.zhEn("未知模式", "Unknown Mode");
        switch (mode) {
            case PASSIVE: return RtsI18n.zhEn("被动保护", "Passive Protection");
            case BLACK_BOX: return RtsI18n.zhEn("黑箱外包", "Black-Box Outsource");
            case SINGLE_MACHINE_PROXY: return RtsI18n.zhEn("单机代理", "Single-Machine Proxy");
            default: return RtsI18n.zhEn("未知模式", "Unknown Mode");
        }
    }

    public UiActionResult putLine(ProductionLine line) {
        if (line == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("产线定义不能为空。", "Production line definition cannot be null."));
        ProductionLineStore.get().ensureLoadedCurrent();
        ProductionLineStore.get().putLine(line);
        return UiActionResult.ok(RtsI18n.zhEn("已保存产线: ", "Saved production line: ") + line.name + " (" + formatModeLabel(line.mode) + ")");
    }

    /**
     * Creates and persists a new {@link ProductionLine} strictly using the user-drawn 3D bounding box
     * {@code (corner1, corner2)} (never auto-generating a box around player feet).
     */
    public UiActionResult createLineInRegion(String name, ProductionLine.Mode mode,
                                             BlockPos3 corner1, BlockPos3 corner2) {
        if (corner1 == null || corner2 == null) {
            return UiActionResult.fail("INVALID_REGION", RtsI18n.zhEn("产线 3D 区域角点不能为空。", "Production line 3D region corners cannot be null."));
        }
        ProductionLine.Mode resolvedMode = mode != null ? mode : ProductionLine.Mode.PASSIVE;
        BlockPos3[] norm = RegionDrawDraft.normalizeBox(corner1, corner2);
        BlockPos3 min = norm[0];
        BlockPos3 max = norm[1];

        ProductionLineStore.get().ensureLoadedCurrent();
        String prefix = prefixForMode(resolvedMode);
        String id = ProductionLineStore.get().nextUniqueId(prefix);
        String cleanName = (name == null || name.trim().isEmpty())
                ? (formatModeLabel(resolvedMode) + " " + id)
                : name.trim();
        PassiveBlacklistStore.Region region = new PassiveBlacklistStore.Region(
                cleanName, min.x, min.y, min.z, max.x, max.y, max.z);

        ProductionLine line;
        if (resolvedMode == ProductionLine.Mode.BLACK_BOX) {
            line = ProductionLine.blackBox(id, cleanName, region,
                    Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
        } else if (resolvedMode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) {
            BlockPos3 anchor = new BlockPos3((min.x + max.x) / 2, min.y, (min.z + max.z) / 2);
            line = ProductionLine.singleMachineProxy(id, cleanName, anchor,
                    Collections.emptyList(), Collections.emptyList(), region);
        } else {
            line = ProductionLine.passive(id, cleanName, region,
                    Collections.emptyList(), Collections.emptyList());
        }
        ProductionLineStore.get().putLine(line);
        return UiActionResult.ok(RtsI18n.zhEn("已保存产线: ", "Saved production line: ") + line.name + " (" + formatModeLabel(line.mode)
                + ") [" + min.x + "," + min.y + "," + min.z + " -> " + max.x + "," + max.y + "," + max.z + "]");
    }

    /**
     * Updates the 3D bounding box of an existing {@link ProductionLine} while preserving its ID, mode,
     * ports, recipes, passive outputs, and enabled state.
     */
    public UiActionResult updateLineRegion(String lineId, BlockPos3 corner1, BlockPos3 corner2) {
        if (lineId == null || lineId.trim().isEmpty()) {
            return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("产线 ID 不能为空。", "Production line ID cannot be empty."));
        }
        if (corner1 == null || corner2 == null) {
            return UiActionResult.fail("INVALID_REGION", RtsI18n.zhEn("产线 3D 区域角点不能为空。", "Production line 3D region corners cannot be null."));
        }
        ProductionLineStore.get().ensureLoadedCurrent();
        ProductionLine existing = ProductionLineStore.get().getLine(lineId.trim());
        if (existing == null) {
            return UiActionResult.fail("NOT_FOUND", RtsI18n.zhEn("未找到产线: ", "Production line not found: ") + lineId);
        }
        BlockPos3[] norm = RegionDrawDraft.normalizeBox(corner1, corner2);
        BlockPos3 min = norm[0];
        BlockPos3 max = norm[1];
        PassiveBlacklistStore.Region updatedRegion = new PassiveBlacklistStore.Region(
                existing.name, min.x, min.y, min.z, max.x, max.y, max.z);
        BlockPos3 machinePos = existing.machinePos;
        if (existing.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY && machinePos == null) {
            machinePos = new BlockPos3((min.x + max.x) / 2, min.y, (min.z + max.z) / 2);
        }
        ProductionLine updated = new ProductionLine(
                existing.id,
                existing.name,
                existing.mode,
                updatedRegion,
                machinePos,
                existing.inputPorts,
                existing.outputPorts,
                existing.blackBoxRecipes,
                existing.passiveOutputs,
                existing.enabled);
        ProductionLineStore.get().putLine(updated);
        return UiActionResult.ok(RtsI18n.zhEn("已重划产线区域: ", "Updated production line region: ") + updated.name
                + " [" + min.x + "," + min.y + "," + min.z + " -> " + max.x + "," + max.y + "," + max.z + "]");
    }

    private static String prefixForMode(ProductionLine.Mode mode) {
        if (mode == ProductionLine.Mode.BLACK_BOX) return "blackbox";
        if (mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) return "proxy";
        return "passive";
    }

    public UiActionResult setLineEnabled(String id, boolean enabled) {
        ProductionLineStore.get().ensureLoadedCurrent();
        ProductionLine cur = ProductionLineStore.get().getLine(id);
        if (cur == null) return UiActionResult.fail("NOT_FOUND", RtsI18n.zhEn("未找到产线: ", "Production line not found: ") + id);
        ProductionLineStore.get().putLine(cur.withEnabled(enabled));
        return UiActionResult.ok((enabled
                ? RtsI18n.zhEn("已启用产线: ", "Enabled production line: ")
                : RtsI18n.zhEn("已停用产线: ", "Disabled production line: ")) + cur.name);
    }

    public UiActionResult toggleLineEnabled(String id) {
        ProductionLineStore.get().ensureLoadedCurrent();
        ProductionLine cur = ProductionLineStore.get().getLine(id);
        if (cur == null) return UiActionResult.fail("NOT_FOUND", RtsI18n.zhEn("未找到产线: ", "Production line not found: ") + id);
        return setLineEnabled(id, !cur.enabled);
    }

    public boolean removeLine(String id) {
        ProductionLineStore.get().ensureLoadedCurrent();
        return ProductionLineStore.get().removeLine(id);
    }
}
