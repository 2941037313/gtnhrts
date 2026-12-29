package com.rtsforeman.legacy.building.topdown.client.screen.blueprint;

import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.record.StorageEntry;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.ui.core.blueprint.BlueprintMaterialUiState;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.rtsforeman.legacy.building.topdown.client.screen.blueprint.BlueprintPanelUi.text;

/** 列表进度、材料详情和放置预览统一使用同一份材料清单。 */
final class BlueprintMaterialInspector {
    private BlueprintMaterialInspector() {}

    // 同一个客户端逻辑刻内，控制台、弹窗和世界预览共用一次统计。
    // 没打开蓝图时不做任何背包或仓库扫描。
    private static Stock currentStock;

    static void invalidateStock() {
        currentStock = null;
    }

    static Stock stock(ClientRtsController controller) {
        if (currentStock == null || currentStock.controller != controller) {
            currentStock = new Stock(controller);
        }
        return currentStock;
    }

    static final class Stock {
        private final ClientRtsController controller;
        private final boolean creative;
        private final Map<String, Long> counts = new HashMap<>();

        Stock(ClientRtsController controller) {
            this.controller = controller;
            EntityPlayer player = Minecraft.getMinecraft().thePlayer;
            creative = player != null && player.capabilities.isCreativeMode;
            if (creative) return;

            if (controller != null) {
                for (StorageEntry entry : controller.getStorageEntries()) {
                    add(counts, entry.stack(), entry.count());
                }
            }
            if (player != null) {
                Map<String, Long> bag = new HashMap<>();
                for (ItemStack stack : player.inventory.mainInventory) {
                    if (stack != null) add(bag, stack, stack.stackSize);
                }
                // 仓库页面可能已包含背包。取两者较大值，避免把同一个物品计入两次。
                bag.forEach((id, count) -> counts.merge(id, count, Math::max));
            }
        }

        private static void add(Map<String, Long> counts, ItemStack stack, long count) {
            if (count <= 0) return;
            String key = BlueprintMaterial.iconId(stack);
            if (!key.isEmpty()) {
                counts.merge(key, count, (a, b) -> a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b);
            }
        }

        int available(BlueprintMaterial material) {
            if (creative) return material.count();
            long count = counts.getOrDefault(material.iconId(), 0L);
            String plainId = material.singleVariantId();
            if (controller != null && plainId != null) {
                count = Math.max(count, controller.getStorageTotalCount(plainId));
            }
            return (int) Math.min(count, material.count());
        }
    }

    static String materialSummary(Stock stock, BuildStats stats) {
        if (stats.missingBlockTypes() > 0) {
            return text("screen.rtsbuilding.blueprints.missing_blocks_progress", stats.percent(), stats.buildable(), stats.total());
        }
        if (stats.percent() >= 100) {
            return text(stock.creative ? "screen.rtsbuilding.blueprints.materials_creative"
                    : "screen.rtsbuilding.blueprints.materials_ready");
        }
        return text("screen.rtsbuilding.blueprints.materials_progress", stats.percent(), stats.buildable(), stats.total());
    }

    static BlueprintMaterialUiState materialState(BlueprintEntry entry, ClientRtsController controller) {
        if (entry == null) return BlueprintMaterialUiState.EMPTY;
        List<BlueprintMaterialUiState.Row> rows = new ArrayList<>();
        BuildStats stats = evaluate(entry, stock(controller), rows);
        return new BlueprintMaterialUiState(entry.name(), stats.percent(), stats.buildable(), stats.total(),
                stats.missingTypes(), stats.unsupportedTypes(), stats.missingBlockTypes(), rows);
    }

    static boolean hasEnoughMaterials(BlueprintEntry entry, ClientRtsController controller) {
        return entry != null && evaluate(entry, stock(controller), null).percent() == 100;
    }

    /** 列表和放置预览只计算数量。打开详情时才解析显示名、生成行。 */
    static BuildStats evaluate(BlueprintEntry entry, Stock stock, List<BlueprintMaterialUiState.Row> rows) {
        int buildable = 0;
        int total = 0;
        int missingTypes = 0;
        int unsupportedTypes = 0;
        int missingBlockTypes = 0;
        for (BlueprintMaterial material : entry.materials()) {
            int required = material.count();
            total += required;
            if (!material.isPlaceable()) {
                if (material.isMissing()) missingBlockTypes++;
                else unsupportedTypes++;
                if (rows != null) {
                    rows.add(new BlueprintMaterialUiState.Row("", material.displayName(),
                            text("screen.rtsbuilding.blueprints.details_unsupported_count", required),
                            BlueprintMaterialUiState.Tone.MISSING));
                }
                continue;
            }
            int available = stock.available(material);
            buildable += available;
            if (available < required) missingTypes++;
            if (rows != null) {
                // GT 等变种只有同步到客户端的具体物品才能作为确数。
                String detail = text("screen.rtsbuilding.blueprints.details_count", available, required);
                if (!stock.creative && material.singleVariantId() == null && available < required) {
                    detail = RtsI18n.zhEn("已确认 ", "Verified ") + detail;
                }
                rows.add(new BlueprintMaterialUiState.Row(material.iconId(), material.displayName(), detail,
                        available == required ? BlueprintMaterialUiState.Tone.READY : BlueprintMaterialUiState.Tone.WARNING));
            }
        }
        int percent = total == 0 ? 0 : (int) (buildable * 100L / total);
        return new BuildStats(percent, buildable, total, missingTypes, unsupportedTypes, missingBlockTypes);
    }
}

final class BuildStats {
    private final int percent; private final int buildable; private final int total;
    private final int missingTypes; private final int unsupportedTypes; private final int missingBlockTypes;
    BuildStats(int percent, int buildable, int total, int missingTypes, int unsupportedTypes, int missingBlockTypes) {
        this.percent = percent; this.buildable = buildable; this.total = total; this.missingTypes = missingTypes;
        this.unsupportedTypes = unsupportedTypes; this.missingBlockTypes = missingBlockTypes;
    }
    int percent() { return percent; } int buildable() { return buildable; } int total() { return total; }
    int missingTypes() { return missingTypes; } int unsupportedTypes() { return unsupportedTypes; }
    int missingBlockTypes() { return missingBlockTypes; }
}
