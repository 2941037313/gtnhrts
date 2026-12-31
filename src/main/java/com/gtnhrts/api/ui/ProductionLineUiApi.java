package com.gtnhrts.api.ui;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.lines.FacilityDraft;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.MultiblockBinding;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 涵盖黑盒产线、被动产线与机器加工产线的完整 UI API。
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

    public List<ProductionLine> getRemovedLines() {
        var store = ProductionLineStore.get();
        store.ensureLoadedCurrent();
        return store.getRemovedLines();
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
            case PASSIVE: return RtsI18n.zhEn("持续生产", "Continuous production");
            case BLACK_BOX: return RtsI18n.zhEn("按批加工", "Batch processing");
            case SINGLE_MACHINE_PROXY: return RtsI18n.zhEn("机器加工", "Machine processing");
            default: return RtsI18n.zhEn("未知模式", "Unknown Mode");
        }
    }

    private static boolean inFlight() {
        return com.gtnhrts.production.execution.TaskManager.get().hasWorkspaceOperations();
    }

    public UiActionResult putLine(ProductionLine line) {
        return putLine(line, Map.of());
    }

    public UiActionResult putLine(ProductionLine line, Map<BlockPos3, MultiblockBinding.Change> corrections) {
        if (line == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("请先设置产线。", "Production line definition cannot be null."));
        var store = ProductionLineStore.get();
        store.ensureLoadedCurrent();
        if (store.getRemovedLine(line.id) != null)
            return UiActionResult.fail(RtsI18n.zhEn("请先从「已删除」还原这条产线，再编辑", "Restore this line from Deleted before editing it"));
        if (store.pending(line.id))
            return UiActionResult.fail(RtsI18n.zhEn("已有更改待生效", "Changes are already pending"));
        if (!corrections.keySet().stream().allMatch(line::ownsMachine)
                || !corrections.isEmpty() && line.automaticMachine() && store.getLine(line.id) != null)
            return UiActionResult.fail(RtsI18n.zhEn("请重新确认控制器和产线", "Review the controllers and line"));
        var previous = store.getLine(line.id);
        if (line.enabled || previous == null || previous.enabled == line.enabled) {
            var placement = checkPlacement(line, previous, store.forEditing());
            if (!placement.ok) return placement;
        }
        if (inFlight()) {
            store.defer(line, corrections);
            return UiActionResult.ok(RtsI18n.zhEn("修改已暂存，当前任务结束后生效 · ", "Changes staged until this order finishes · ") + line.name);
        }
        if (!corrections.isEmpty()) {
            if (!StorageAccessConfig.get().applyCheckedBindings(corrections))
                return UiActionResult.fail(RtsI18n.zhEn("仓室已变化或受保护，请重新选择", "Ports changed or protected. Select again."));
            if (line.automaticMachine()) return UiActionResult.ok(RtsI18n.zhEn("已更新仓室", "Ports updated"));
        }
        store.putLine(line);
        return UiActionResult.ok(RtsI18n.zhEn("已保存产线 · ", "Saved line · ") + line.name);
    }

    private static UiActionResult checkPlacement(ProductionLine line, ProductionLine previous,
                                                 List<ProductionLine> others) {
        var rules = StorageAccessConfig.get();
        rules.ensureLoadedCurrent();
        var mc = Minecraft.getMinecraft();
        return FacilityDraft.checkPlacement(line, previous, others, pos -> {
            var pair = mc == null || mc.theWorld == null ? null : StationRegistry.findPairedDoubleChestPos(mc.theWorld, pos);
            return pair != null ? pair : rules.chestPartner(pos);
        }, port -> rules.isAvailableForPort(port.pos, port.role == ProductionLine.PortRole.INPUT_PORT));
    }

    public UiActionResult pickMachineIo(BlockPos3 pos) {
        RegionDrawDraft draft = RegionDrawDraft.getActive();
        if (draft == null || draft.machineIo == null) return UiActionResult.fail("NO_DRAFT", "请先选择机器");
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
            return UiActionResult.fail(RtsI18n.zhEn("这个位置已被排除", "This block is excluded"));
        }
        return io.pick(new MachineIoDraft.Endpoint(pos, station.type,
                StationRegistry.findPairedDoubleChestPos(world, pos)), store.forEditing(), editingId);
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
        var sample = held == null ? null : com.gtnhrts.production.recipe.ItemKeyAdapter.fromStack(held);
        var hit = mc.thePlayer.rayTrace(mc.playerController.getBlockReachDistance(), 1.0F);
        if (sample == null || hit == null || hit.typeOfHit != net.minecraft.util.MovingObjectPosition.MovingObjectType.BLOCK) {
            return UiActionResult.fail(RtsI18n.zhEn("请手持产物样品，对准区内输出箱再打开产线页",
                    "Hold a product and aim at the output chest before opening Lines."));
        }
        var pos = new BlockPos3(hit.blockX, hit.blockY, hit.blockZ);
        var station = StationRegistry.get().inspectMachineIo(mc.theWorld, pos);
        var rules = StorageAccessConfig.get();
        rules.ensureLoadedCurrent();
        if (station == null || station.type != com.gtnhrts.world.StationType.STORAGE || !line.region.contains(pos)
                || rules.isManuallyBlocked(pos) || StationRegistry.findPairedDoubleChestPos(mc.theWorld, pos) != null) {
            return UiActionResult.fail(RtsI18n.zhEn("请对准产线内未受保护的独立输出箱", "Aim at an unprotected single chest inside the line."));
        }
        for (var other : store.getAllLines()) {
            if (!other.id.equals(line.id) && (other.isInsideProtectedRegion(pos)
                    || other.isInputPort(pos) || other.isOutputPort(pos) || other.isBufferChest(pos))) {
                return UiActionResult.fail(RtsI18n.zhEn("输出箱属于另一条产线", "Chest belongs to another line."));
            }
        }
        if (!line.outputPorts.isEmpty() || !line.passiveOutputs.isEmpty()) {
            return UiActionResult.fail(RtsI18n.zhEn("已有输出配置，已保留", "Existing output configuration preserved."));
        }
        var port = ProductionLine.PortBinding.filtered(pos, ProductionLine.PortRole.OUTPUT_PORT,
                java.util.Set.of(sample.canonicalKey()), sample.displayName);
        return putLine(new ProductionLine(line.id, line.name, line.mode, line.region, line.machinePos,
                line.inputPorts, List.of(port), line.blackBoxRecipes, List.of(sample), line.enabled, line.setup, line.bufferChests));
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
        return putLine(line);
    }

    /**
     * 严格使用用户绘制的三维包围盒 {@code (corner1, corner2)} 创建并持久化新的 {@link ProductionLine}
     * （绝不在玩家脚下自动凭空生成包围盒）。
     */
    public UiActionResult createLineInRegion(String name, ProductionLine.Mode mode,
                                             BlockPos3 corner1, BlockPos3 corner2) {
        if (corner1 == null || corner2 == null) {
            return UiActionResult.fail("INVALID_REGION", RtsI18n.zhEn("请选择区域的两个对角。", "Production line 3D region corners cannot be null."));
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
        var result = putLine(line);
        if (!result.ok || ProductionLineStore.get().pending(id)) return result;
        return UiActionResult.ok(RtsI18n.zhEn("区域已保护，打开工作区的产线页编辑进出料",
                "Area protected. Edit its ports from Work area → Lines."));
    }

    /**
     * 更新现有 {@link ProductionLine} 的三维包围盒，同时完整保留其 ID、模式、
     * 端口、配方、被动产物及启用状态。
     */
    public UiActionResult updateLineRegion(String lineId, BlockPos3 corner1, BlockPos3 corner2) {
        if (lineId == null || lineId.trim().isEmpty()) {
            return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("请先选择产线。", "Production line ID cannot be empty."));
        }
        if (corner1 == null || corner2 == null) {
            return UiActionResult.fail("INVALID_REGION", RtsI18n.zhEn("请选择区域的两个对角。", "Production line 3D region corners cannot be null."));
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
            return UiActionResult.fail("MISSING_MACHINE", RtsI18n.zhEn("请在产线设置中重新选择机器", "Rebind the machine in External IO"));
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
                existing.enabled, existing.setup, existing.bufferChests);
        return putLine(updated);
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
        var result = putLine(cur.withEnabled(enabled));
        if (!result.ok || ProductionLineStore.get().pending(id)) return result;
        return UiActionResult.ok((enabled ? RtsI18n.zhEn("已恢复产线 · ", "Resumed line · ")
                : RtsI18n.zhEn("已暂停产线 · ", "Paused line · ")) + cur.name);
    }

    public UiActionResult toggleLineEnabled(String id) {
        ProductionLineStore.get().ensureLoadedCurrent();
        ProductionLine cur = ProductionLineStore.get().getLine(id);
        if (cur == null) return UiActionResult.fail("NOT_FOUND", RtsI18n.zhEn("未找到产线: ", "Production line not found: ") + id);
        return setLineEnabled(id, !cur.enabled);
    }

    /** 保留原配置与启停状态。恢复时按当前世界重新核对端口，不能抢占其他产线。 */
    public UiActionResult setLinesRemoved(Collection<ProductionLine> selected, boolean removed) {
        var store = ProductionLineStore.get();
        store.ensureLoadedCurrent();
        if (inFlight()) return UiActionResult.fail(RtsI18n.zhEn("请等当前任务结束后再操作产线",
                "Wait for the current task to finish"));
        var revision = store.getRevision();
        var candidates = new LinkedHashMap<String, ProductionLine>();
        if (selected != null) for (var line : selected)
            if (line != null) candidates.putIfAbsent(line.id, line);
        if (candidates.isEmpty()) return UiActionResult.fail(RtsI18n.zhEn("请先选择产线", "Select lines first"));
        var others = new ArrayList<>(store.forEditing());
        var accepted = new ArrayList<ProductionLine>();
        String reason = "";
        for (var line : candidates.values()) {
            var current = removed ? store.getLine(line.id) : store.getRemovedLine(line.id);
            if (current != line || store.pending(line.id)) {
                reason = RtsI18n.zhEn("产线已变化或有待生效的编辑", "Line changed or has pending edits");
                continue;
            }
            if (!removed) {
                var rules = StorageAccessConfig.get();
                rules.ensureLoadedCurrent();
                if ((line.machinePos != null && !rules.isStationPermitted(line.machinePos, null))
                        || line.setup.peers().stream().anyMatch(pos -> !rules.isStationPermitted(pos, null))
                        || (line.setup.waste() != null && !rules.isAvailableForLine(line.setup.waste().destination()))) {
                    reason = RtsI18n.zhEn("设备不可用或不在可用区域", "Device unavailable or out of range");
                    continue;
                }
                var placement = checkPlacement(line, null, others);
                if (!placement.ok) {
                    reason = placement.message;
                    continue;
                }
                others.add(line);
            }
            accepted.add(line);
        }
        if (!accepted.isEmpty() && (inFlight() || !store.setLinesRemoved(accepted, removed, revision)))
            return UiActionResult.fail(RtsI18n.zhEn("未能保存，产线未更改，请刷新后重试",
                    "No lines changed. Refresh and retry."));
        int skipped = candidates.size() - accepted.size();
        String message = (removed ? RtsI18n.zhEn("已删除产线", "Lines deleted") : RtsI18n.zhEn("已还原产线", "Lines restored"))
                + " × " + accepted.size();
        if (skipped > 0) message += RtsI18n.zhEn(" · 跳过 ", " · Skipped ") + skipped + " · " + reason;
        return accepted.isEmpty() ? UiActionResult.fail(message) : UiActionResult.ok(message);
    }

    public boolean removeLine(String id) {
        ProductionLineStore.get().ensureLoadedCurrent();
        return !inFlight() && !ProductionLineStore.get().pending(id) && ProductionLineStore.get().removeLine(id);
    }
}
