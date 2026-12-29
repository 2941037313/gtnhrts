package com.rtsforeman.legacy.api.ui;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.lines.ProductionLine;
import com.rtsforeman.legacy.production.lines.ProductionLineStore;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.PassiveBlacklistStore;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import com.rtsforeman.legacy.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.world.World;

import java.util.Collections;
import java.util.List;

/**
 * 涵盖黑盒产线、被动产线与单机代理产线的完整 UI API。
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

    public UiActionResult pickMachineIo(BlockPos3 pos) {
        RegionDrawDraft draft = RegionDrawDraft.getActive();
        if (draft == null || draft.machineIo == null) return UiActionResult.fail("NO_DRAFT", "没有待绑定的机器");
        return pickMachineIo(draft.machineIo, draft.existingLineId, pos);
    }

    private UiActionResult pickMachineIo(MachineIoDraft io, String editingId, BlockPos3 pos) {
        World world = Minecraft.getMinecraft().theWorld;
        ProductionLineStore store = ProductionLineStore.get();
        store.ensureLoadedCurrent();
        if (world == null || store.getRevision() != io.revision) {
            return UiActionResult.fail(RtsI18n.zhEn("世界或产线已改变，请取消后重选", "World or lines changed. Reopen the binding."));
        }
        WorldStation station = StationRegistry.get().inspectMachineIo(world, pos);
        if (station == null) return UiActionResult.fail(io.prompt());
        if (StorageAccessConfig.get().isManuallyBlocked(pos)) {
            return UiActionResult.fail(RtsI18n.zhEn("此处受黑名单保护", "This block is blacklisted"));
        }
        return io.pick(new MachineIoDraft.Endpoint(pos, station.type,
                StationRegistry.findPairedDoubleChestPos(world, pos)), store.getAllLines(), editingId);
    }

    /** 玩家显式指定被动产线的输出箱和产物，不能按区域内所有箱子的内容推断。 */
    public UiActionResult bindPassiveOutput(ProductionLine line) {
        var store = ProductionLineStore.get();
        store.ensureLoadedCurrent();
        var mc = Minecraft.getMinecraft();
        if (line == null || line.mode != ProductionLine.Mode.PASSIVE || line.region == null
                || store.getLine(line.id) != line || mc == null || mc.thePlayer == null || mc.theWorld == null) {
            return UiActionResult.fail(RtsI18n.zhEn("产线已变化，请重新选择", "Line changed. Select it again."));
        }
        var held = mc.thePlayer.getCurrentEquippedItem();
        var sample = held == null ? null : com.rtsforeman.legacy.production.recipe.ItemKeyAdapter.fromStack(held);
        var hit = mc.thePlayer.rayTrace(mc.playerController.getBlockReachDistance(), 1.0F);
        if (sample == null || hit == null || hit.typeOfHit != net.minecraft.util.MovingObjectPosition.MovingObjectType.BLOCK) {
            return UiActionResult.fail(RtsI18n.zhEn("请手持产物样品，对准区内输出箱再打开产线页",
                    "Hold a product and aim at the output chest before opening Lines."));
        }
        var pos = new BlockPos3(hit.blockX, hit.blockY, hit.blockZ);
        var station = StationRegistry.get().inspectMachineIo(mc.theWorld, pos);
        var rules = StorageAccessConfig.get();
        rules.ensureLoadedCurrent();
        if (station == null || station.type != com.rtsforeman.legacy.world.StationType.STORAGE || !line.region.contains(pos)
                || rules.isManuallyBlocked(pos) || StationRegistry.findPairedDoubleChestPos(mc.theWorld, pos) != null) {
            return UiActionResult.fail(RtsI18n.zhEn("请对准产线内未受保护的独立输出箱", "Aim at an unprotected single chest inside the line."));
        }
        for (var other : store.getAllLines()) {
            if (!other.id.equals(line.id) && (other.isInsideProtectedRegion(pos)
                    || other.isInputPort(pos) || other.isOutputPort(pos))) {
                return UiActionResult.fail(RtsI18n.zhEn("输出箱属于另一条产线", "Chest belongs to another line."));
            }
        }
        if (!line.outputPorts.isEmpty() || !line.passiveOutputs.isEmpty()) {
            return UiActionResult.fail(RtsI18n.zhEn("已有输出配置，已保留", "Existing output configuration preserved."));
        }
        var port = ProductionLine.PortBinding.filtered(pos, ProductionLine.PortRole.OUTPUT_PORT,
                java.util.Set.of(sample.canonicalKey()), sample.displayName);
        store.putLine(new ProductionLine(line.id, line.name, line.mode, line.region, line.machinePos,
                line.inputPorts, List.of(port), line.blackBoxRecipes, List.of(sample), line.enabled));
        return UiActionResult.ok(RtsI18n.zhEn("已绑定被动产物 ", "Bound passive output ") + sample.displayName + " @" + pos);
    }

    UiActionResult saveMachineIo(RegionDrawDraft draft) {
        MachineIoDraft io = draft.machineIo;
        if (!io.ready()) return UiActionResult.fail(io.prompt());
        // 点选到按下保存之间，玩家可能已拆除方块或把两只箱子拼成了大箱。
        MachineIoDraft checked = new MachineIoDraft(io.revision);
        for (MachineIoDraft.Point point : MachineIoDraft.Point.values()) {
            UiActionResult result = pickMachineIo(checked, draft.existingLineId, io.pos(point));
            if (!result.ok) {
                io.select(point);
                return result;
            }
        }
        ProductionLineStore store = ProductionLineStore.get();
        ProductionLine old = draft.isRedraw() ? store.getLine(draft.existingLineId) : null;
        if (draft.isRedraw() && (old == null || old.mode != ProductionLine.Mode.SINGLE_MACHINE_PROXY)) {
            return UiActionResult.fail(RtsI18n.zhEn("产线已被删除或修改", "Line was removed or changed"));
        }
        ProductionLine line = checked.build(old == null ? store.nextUniqueId("proxy") : old.id, draft.label, old);
        store.putLine(line);
        return UiActionResult.ok(RtsI18n.zhEn("已绑定外置 IO · ", "External IO saved · ") + line.name);
    }

    /**
     * 严格使用用户绘制的三维包围盒 {@code (corner1, corner2)} 创建并持久化新的 {@link ProductionLine}
     * （绝不在玩家脚下自动凭空生成包围盒）。
     */
    public UiActionResult createLineInRegion(String name, ProductionLine.Mode mode,
                                             BlockPos3 corner1, BlockPos3 corner2) {
        if (corner1 == null || corner2 == null) {
            return UiActionResult.fail("INVALID_REGION", RtsI18n.zhEn("产线 3D 区域角点不能为空。", "Production line 3D region corners cannot be null."));
        }
        ProductionLine.Mode resolvedMode = mode != null ? mode : ProductionLine.Mode.PASSIVE;
        if (resolvedMode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) {
            return UiActionResult.fail("MISSING_PORTS", RtsI18n.zhEn("请依次点选机器、输入箱和输出箱",
                    "Select a machine, input chest and output chest"));
        }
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
        } else {
            line = ProductionLine.passive(id, cleanName, region,
                    Collections.emptyList(), Collections.emptyList());
        }
        ProductionLineStore.get().putLine(line);
        if (line.mode == ProductionLine.Mode.PASSIVE) {
            return UiActionResult.ok(RtsI18n.zhEn("已隔离产线区域。手持产物对准输出箱，在产线页点 + 绑定",
                    "Region protected. Hold a product, aim at the chest and use + on Lines to bind it."));
        }
        return UiActionResult.ok(RtsI18n.zhEn("已保存产线: ", "Saved production line: ") + line.name + " (" + formatModeLabel(line.mode)
                + ") [" + min.x + "," + min.y + "," + min.z + " -> " + max.x + "," + max.y + "," + max.z + "]");
    }

    /**
     * 更新现有 {@link ProductionLine} 的三维包围盒，同时完整保留其 ID、模式、
     * 端口、配方、被动产物及启用状态。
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
            return UiActionResult.fail("MISSING_MACHINE", RtsI18n.zhEn("请在外置 IO 中重新点选机器", "Rebind the machine in External IO"));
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
