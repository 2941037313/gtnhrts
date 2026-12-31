package com.gtnhrts.api.ui;

import com.gtnhrts.building.projection.AreaBoxSelection;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLine.PortBinding;
import com.gtnhrts.production.lines.ProductionLine.PortRole;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.navigation.FlightZone;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.MultiblockBinding;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.world.World;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static com.gtnhrts.client.RtsI18n.zhEn;

/**
 * 普通视角和俯视共用同一次选择。工作区指定本次动作和接收坐标的回调，
 * 只有独立的外置 IO 和多方块修正需要轮换选择步骤。
 */
public final class UnifiedBindDraft {
    public enum Context { MACHINES, STORAGE, AREAS, MULTIBLOCK }

    public enum Mode {
        SELECT("选择设备", "Select devices", 0x4BB5FF),
        REMOVE("拉黑", "Blacklist", 0xFF6B6B),
        RESTORE("解除拉黑", "Unblock", 0x37E39F),
        IO_INPUT("进料口", "Input", 0x4BB5FF),
        IO_OUTPUT("出料口", "Output", 0x37E39F),
        IO_BUFFER("缓冲箱", "Buffer", 0xEEAF55),
        MB_CONTROLLERS("1. 选控制器", "1. Controllers", 0xBC93FF),
        MB_PORTS("2. 选仓室", "2. Buses/Hatches", 0x4BB5FF);

        final String zh;
        final String en;
        public final int rgb;

        Mode(String zh, String en, int rgb) {
            this.zh = zh;
            this.en = en;
            this.rgb = rgb;
        }

        public String label() { return zhEn(zh, en); }
    }

    public record BlockEndpoint(BlockPos3 pos, BlockPos3 partner) {
        boolean overlaps(BlockPos3 other, BlockPos3 otherPartner) {
            return pos.equals(other) || (partner != null && partner.equals(other))
                    || (otherPartner != null && (pos.equals(otherPartner) || (partner != null && partner.equals(otherPartner))));
        }
    }

    private enum ActionKind { MACHINE, IO_IN, IO_OUT, STORAGE, MB_CTRL, MB_PORT }
    private record UndoEntry(ActionKind kind, BlockPos3 pos) {}

    public final String startWorldId;
    public final String existingLineId;
    public final String label;
    private final Context context;
    private final boolean machineOverlay;
    private final Selection selection;
    private boolean openOnPick;
    private final List<Mode> modes;
    private Mode mode;
    private final Deque<UndoEntry> history = new ArrayDeque<>();

    // MACHINES & External IO
    private final List<BlockPos3> machines = new ArrayList<>();
    private final List<BlockEndpoint> ioInputs = new ArrayList<>();
    private final List<BlockEndpoint> ioOutputs = new ArrayList<>();

    // STORAGE
    private final List<BlockPos3> storages = new ArrayList<>();

    // AREAS
    public final AreaBoxSelection area = new AreaBoxSelection();

    // MULTIBLOCK
    private final Map<BlockPos3, GtMachineInspector.Controller> mbControllers = new LinkedHashMap<>();
    private final Map<BlockPos3, MultiblockBinding.Port> mbPorts = new LinkedHashMap<>();
    private final Map<BlockPos3, Map<BlockPos3, MultiblockBinding.Port>> mbAssignments = new LinkedHashMap<>();

    private UnifiedBindDraft(Context context, Mode initialMode, String label, String existingLineId) {
        this(context, initialMode, label, existingLineId, null, false);
    }

    private UnifiedBindDraft(Context target, Mode initialMode, String label, String existingLineId,
                             Selection selection, boolean byArea) {
        StorageAccessConfig.get().ensureLoadedCurrent();
        this.startWorldId = StorageAccessConfig.get().worldId();
        this.context = byArea ? Context.AREAS : target;
        // A machine box uses corner picking but still needs the machine outlines in both views.
        this.machineOverlay = target == Context.MACHINES || target == Context.MULTIBLOCK;
        this.selection = selection;
        this.modes = selection != null ? List.of(initialMode)
                : context == Context.MULTIBLOCK ? List.of(Mode.MB_CONTROLLERS, Mode.MB_PORTS)
                : List.of(Mode.IO_INPUT, Mode.IO_OUTPUT);
        this.mode = initialMode;
        this.label = label == null ? "" : label.trim();
        this.existingLineId = existingLineId;
    }

    @FunctionalInterface
    public interface Selection {
        UiActionResult accept(List<BlockPos3> positions);
    }

    /** 工作区选择器只暴露本次动作，普通视角与俯视模式共用同一份草稿。 */
    public static UnifiedBindDraft select(Context context, Mode mode, String label, Selection handler) {
        return select(context, false, mode, label, handler);
    }

    public static UnifiedBindDraft select(Context target, boolean byArea, Mode mode, String label, Selection handler) {
        return new UnifiedBindDraft(target, mode, label, null, java.util.Objects.requireNonNull(handler), byArea);
    }

    public boolean selecting() { return selection != null; }

    // 禁飞区沿用地面以上的净高，其余框选高度包含底面。
    private int flightHeight;

    public static UnifiedBindDraft selectFlightZone(FlightZone existing, Selection handler) {
        var draft = select(Context.AREAS, Mode.SELECT, zhEn("禁飞区", "No-fly zone"), handler);
        draft.flightHeight = existing == null ? FlightZone.DEFAULT_HEIGHT : existing.height();
        if (existing != null) {
            draft.area.setCornerA(existing.minX(), existing.floor(), existing.minZ());
            draft.area.setCornerB(existing.maxX(), existing.floor(), existing.maxZ());
            draft.adjustFlightHeight(0);
        }
        return draft;
    }

    public boolean flightZone() { return flightHeight > 0; }

    public int previewTop(int groundA, int groundB) {
        return Math.min(255, Math.max(Math.max(groundA, groundB), Math.min(groundA, groundB) + flightHeight));
    }

    public int height() { return flightZone() ? flightHeight : area.getHeight(); }

    public boolean setHeight(String text) {
        if (!flightZone()) return area.setHeight(text);
        int height = AreaBoxSelection.parseHeight(text);
        return height > 0 && adjustFlightHeight(height - flightHeight);
    }

    public boolean scrollHeight(double scroll, boolean bottom, boolean alt) {
        if (!area.isReady()) return false;
        if (!flightZone()) return area.adjustHeightFromScroll(scroll, bottom, alt);
        int step = AreaBoxSelection.computeWheelStep(scroll, alt);
        if (!bottom) return adjustFlightHeight(step);
        area.adjustHeight(Math.min(step, flightHeight - 1), true);
        flightHeight = area.getMaxY() - area.getMinY();
        return true;
    }

    public boolean adjustFlightHeight(int delta) {
        if (!flightZone() || !area.isReady()) return false;
        int base = area.getMinY();
        int minimum = Math.max(1, Math.max(area.getCornerA().y, area.getCornerB().y) - base);
        flightHeight = Math.min(255 - base, Math.max(minimum, flightHeight + delta));
        area.adjustHeight(base + flightHeight - area.getMaxY(), false);
        return true;
    }

    /** 点选主机只打开编辑器，不提交产线。批量操作、仓室修正仍需显式确认。 */
    public static UnifiedBindDraft machinePicker(Function<BlockPos3, UiActionResult> open) {
        var draft = select(Context.MACHINES, Mode.SELECT, zhEn("点选绑定", "Pick machine"),
                points -> open.apply(points.get(0)));
        draft.openOnPick = true;
        return draft;
    }

    public boolean openOnPick() { return openOnPick; }

    public static UnifiedBindDraft externalIoForMachine(BlockPos3 machinePos, String name) {
        UnifiedBindDraft draft = new UnifiedBindDraft(Context.MACHINES, Mode.IO_INPUT, name, null);
        if (machinePos != null) {
            draft.machines.add(machinePos);
        }
        return draft;
    }

    public static UnifiedBindDraft rebindExternalIo(ProductionLine line) {
        UnifiedBindDraft draft = new UnifiedBindDraft(Context.MACHINES, Mode.IO_INPUT,
                line == null ? "" : line.name, line == null ? null : line.id);
        if (line != null && line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY && line.machinePos != null) {
            draft.machines.add(line.machinePos);
            for (PortBinding p : line.inputPorts) {
                if (!p.isAe2()) draft.ioInputs.add(new BlockEndpoint(p.pos, null));
            }
            for (PortBinding p : line.outputPorts) {
                if (!p.isAe2()) draft.ioOutputs.add(new BlockEndpoint(p.pos, null));
            }
            draft.mode = draft.ioInputs.isEmpty() ? Mode.IO_INPUT : Mode.IO_OUTPUT;
        }
        return draft;
    }

    public static UnifiedBindDraft multiblock() {
        return new UnifiedBindDraft(Context.MULTIBLOCK, Mode.MB_CONTROLLERS, "", null);
    }

    public static UnifiedBindDraft multiblockForController(World world, BlockPos3 controllerPos) {
        UnifiedBindDraft draft = multiblock();
        if (world != null && controllerPos != null) {
            UiActionResult r = draft.pickMultiblockController(world, controllerPos);
            if (r.ok) {
                MultiblockBinding existing = StorageAccessConfig.get().binding(controllerPos);
                if (existing != null) {
                    draft.mbPorts.putAll(existing.ports());
                    draft.rebuildMbAssignments();
                }
                draft.mode = Mode.MB_PORTS;
            }
        }
        return draft;
    }

    public Context context() { return context; }
    public boolean showMachineOverlay() { return machineOverlay; }
    public Mode mode() { return mode; }
    public List<BlockPos3> selectedMachines() { return Collections.unmodifiableList(machines); }
    public List<BlockEndpoint> ioInputs() { return Collections.unmodifiableList(ioInputs); }
    public List<BlockEndpoint> ioOutputs() { return Collections.unmodifiableList(ioOutputs); }
    public List<BlockPos3> storages() { return Collections.unmodifiableList(storages); }
    public Map<BlockPos3, GtMachineInspector.Controller> mbControllers() { return Collections.unmodifiableMap(mbControllers); }
    public Map<BlockPos3, MultiblockBinding.Port> mbPorts() { return Collections.unmodifiableMap(mbPorts); }

    public boolean mbControllerReady(BlockPos3 ctrl) {
        Map<BlockPos3, MultiblockBinding.Port> assigned = mbAssignments.get(ctrl);
        return assigned != null && MultiblockBinding.complete(assigned);
    }

    public boolean hasExternalIo() {
        return !ioInputs.isEmpty() || !ioOutputs.isEmpty();
    }

    public List<Mode> availableModes() { return modes; }

    public void cycleWheel(int dwheel) {
        if (dwheel == 0 || modes.size() == 1) return;
        mode = modes.get(Math.floorMod(modes.indexOf(mode) - Integer.signum(dwheel), modes.size()));
    }

    public void setMode(Mode next) {
        if (next != null && modes.contains(next)) mode = next;
    }

    public UiActionResult pick(World world, BlockPos3 pos) {
        if (pos == null) return UiActionResult.fail(zhEn("请对准一个方块", "Aim at a block"));
        if (selecting()) {
            if (openOnPick) return confirmSelection(List.of(pos));
            if (context == Context.AREAS) return pickInAreaContext(pos);
            var list = context == Context.STORAGE ? storages : machines;
            if (list.remove(pos)) {
                history.removeIf(entry -> entry.pos.equals(pos));
                return UiActionResult.ok(prompt());
            }
            list.add(pos);
            history.push(new UndoEntry(context == Context.STORAGE ? ActionKind.STORAGE : ActionKind.MACHINE, pos));
            return UiActionResult.ok(prompt());
        }
        if (context != Context.MULTIBLOCK) return pickInMachineContext(world, pos);
        return mode == Mode.MB_CONTROLLERS ? pickMultiblockController(world, pos) : pickMultiblockPort(world, pos);
    }

    /** 无头单元测试入口：直接传入已解析的方块类型和双箱伴侣。 */
    public UiActionResult pickMachineEndpointForTest(BlockPos3 pos, StationType type, BlockPos3 partner,
                                                     List<ProductionLine> lines) {
        return pickIoChest(mode == Mode.IO_INPUT, pos, type, partner, lines);
    }

    private UiActionResult pickInMachineContext(World world, BlockPos3 pos) {
        WorldStation station = world == null ? null : StationRegistry.get().inspectMachineIo(world, pos);
        StationType type = station == null ? null : station.type;
        BlockPos3 partner = world == null ? null : StationRegistry.findPairedDoubleChestPos(world, pos);
        ProductionLineStore.get().ensureLoadedCurrent();
        return pickIoChest(mode == Mode.IO_INPUT, pos, type, partner, ProductionLineStore.get().forEditing());
    }

    private UiActionResult pickIoChest(boolean isInput, BlockPos3 pos, StationType type, BlockPos3 partner,
                                       List<ProductionLine> lines) {
        if (machines.size() != 1) {
            return UiActionResult.fail(zhEn("请先选中 1 台目标机器", "Pick a single machine first"));
        }
        BlockPos3 machinePos = machines.get(0);
        if (WorldStation.isZeroWalkVirtualStorage(pos)) {
            return UiActionResult.fail(zhEn("请选择实体物品箱", "Pick a physical chest"));
        }
        if (type != StationType.STORAGE) {
            return UiActionResult.fail(zhEn("请选择物品箱或末端漏斗，跳过中途转运的漏斗", "Pick a chest or a hopper at the end of the route"));
        }
        if (pos.equals(machinePos) || (partner != null && partner.equals(machinePos))) {
            return UiActionResult.fail(zhEn("进/出料口不能与机器本身重叠", "Port cannot overlap the machine"));
        }
        if (StorageAccessConfig.get().isManuallyBlocked(pos)) {
            return UiActionResult.fail(zhEn("此容器已停用", "This container is disabled"));
        }
        // 已在同类端口中则再次左键取消
        List<BlockEndpoint> target = isInput ? ioInputs : ioOutputs;
        List<BlockEndpoint> opposite = isInput ? ioOutputs : ioInputs;
        for (int i = 0; i < target.size(); i++) {
            if (target.get(i).overlaps(pos, partner)) {
                target.remove(i);
                return UiActionResult.ok(zhEn("已移除", "Removed ") + (isInput ? zhEn("进料口 ", "input ") : zhEn("出料口 ", "output ")) + pos);
            }
        }
        for (BlockEndpoint other : opposite) {
            if (other.overlaps(pos, partner)) {
                return UiActionResult.fail(zhEn("进料口与出料口须为不同箱子（大箱子两半算同一个）",
                        "Input and output must be separate chests"));
            }
        }
        for (ProductionLine line : lines) {
            if (line.id.equals(existingLineId)) {
                if (line.isBufferChest(pos) || line.isBufferChest(partner))
                    return UiActionResult.fail(zhEn("此箱已用作内部缓冲箱", "Chest already used as a buffer"));
                continue;
            }
            if (line.conflictsWithBinding(pos, partner, !isInput)) {
                return UiActionResult.fail(zhEn("此处已被产线占用 · ", "Already used by ") + line.name);
            }
        }
        target.add(new BlockEndpoint(pos, partner));
        history.push(new UndoEntry(isInput ? ActionKind.IO_IN : ActionKind.IO_OUT, pos));
        return UiActionResult.ok(prompt());
    }

    private UiActionResult pickInAreaContext(BlockPos3 pos) {
        if (area.isIdle()) area.setCornerA(pos.x, pos.y, pos.z);
        else {
            if (flightZone() && Math.min(pos.y, area.getCornerA().y) >= 255)
                return UiActionResult.fail(zhEn("请在世界顶层以下选地面", "Select ground below the build limit"));
            area.setCornerB(pos.x, pos.y, pos.z);
            if (flightZone()) adjustFlightHeight(0);
        }
        return UiActionResult.ok(prompt());
    }

    public UiActionResult pickMultiblockController(World world, BlockPos3 pos) {
        if (mbControllers.containsKey(pos)) {
            mbControllers.remove(pos);
            history.removeIf(entry -> entry.kind() == ActionKind.MB_CTRL && entry.pos().equals(pos));
            rebuildMbAssignments();
            return UiActionResult.ok(zhEn("已移除控制器 ", "Removed controller ") + pos);
        }
        GtMachineInspector.Controller info = world == null ? null : GtMachineInspector.portChoices(world, pos);
        if (info == null) {
            return UiActionResult.fail(zhEn("请对准已加载的 GT 多方块控制器", "Aim at a loaded GT multiblock controller"));
        }
        return addMultiblockController(pos, info);
    }

    UiActionResult addMultiblockController(BlockPos3 pos, GtMachineInspector.Controller info) {
        mbControllers.put(pos, info);
        history.push(new UndoEntry(ActionKind.MB_CTRL, pos));
        rebuildMbAssignments();
        return UiActionResult.ok(prompt());
    }

    public UiActionResult pickMultiblockPort(World world, BlockPos3 pos) {
        if (mbControllers.isEmpty()) {
            return UiActionResult.fail(zhEn("请先滚轮切到「选控制器」点选至少 1 台主机", "Select at least one controller first"));
        }
        if (mbPorts.containsKey(pos)) {
            mbPorts.remove(pos);
            history.removeIf(entry -> entry.kind() == ActionKind.MB_PORT && entry.pos().equals(pos));
            rebuildMbAssignments();
            return UiActionResult.ok(zhEn("已移除仓室 ", "Removed port ") + pos);
        }
        MultiblockBinding.Port port = world == null ? null : GtMachineInspector.portAt(world, pos);
        if (port == null) {
            return UiActionResult.fail(zhEn("请对准 GT 物品总线或流体仓（支持固体、液体、气体）",
                    "Aim at a GT item bus or fluid hatch"));
        }
        var rules = StorageAccessConfig.get();
        if (mbControllers.entrySet().stream().anyMatch(c -> port.equals(c.getValue().ports().get(pos))
                && !rules.isMachinePartPermitted(pos, c.getKey()))) {
            return UiActionResult.fail(zhEn("仓室已停用、受保护或超出基地范围 · ", "Port blocked or outside work area · ") + pos);
        }
        return addMultiblockPort(pos, port);
    }

    UiActionResult addMultiblockPort(BlockPos3 pos, MultiblockBinding.Port port) {
        if (mbControllers.isEmpty()) {
            return UiActionResult.fail(zhEn("请先选控制器", "Select controllers first"));
        }
        if (mbControllers.values().stream().noneMatch(c -> port.equals(c.ports().get(pos)))) {
            return UiActionResult.fail(zhEn("仓室受限或不属于已选控制器 · ", "Port blocked or outside selected controllers · ") + pos);
        }
        mbPorts.put(pos, port);
        history.push(new UndoEntry(ActionKind.MB_PORT, pos));
        rebuildMbAssignments();
        return UiActionResult.ok(prompt());
    }

    /** 只把仓室分给结构、类型和权限均匹配的主机。移除最后一位使用者时一并取消该仓室。 */
    private void rebuildMbAssignments() {
        mbAssignments.clear();
        for (BlockPos3 c : mbControllers.keySet()) mbAssignments.put(c, new LinkedHashMap<>());
        mbPorts.entrySet().removeIf(entry -> {
            boolean used = false;
            for (var controller : mbControllers.entrySet()) {
                if (!entry.getValue().equals(controller.getValue().ports().get(entry.getKey()))) continue;
                mbAssignments.get(controller.getKey()).put(entry.getKey(), entry.getValue());
                used = true;
            }
            return !used;
        });
        history.removeIf(entry -> entry.kind() == ActionKind.MB_PORT && !mbPorts.containsKey(entry.pos()));
    }

    public Map<BlockPos3, MultiblockBinding.Port> assignedPortsFor(BlockPos3 controller) {
        Map<BlockPos3, MultiblockBinding.Port> m = mbAssignments.get(controller);
        return m == null ? Collections.emptyMap() : Collections.unmodifiableMap(m);
    }

    public void undo() {
        if (context == Context.AREAS) {
            if (area.isReady()) {
                BlockPos3 a = area.getCornerA();
                area.setCornerA(a.x, a.y, a.z);
            } else {
                area.reset();
            }
            return;
        }
        if (history.isEmpty()) return;
        UndoEntry last = history.pop();
        switch (last.kind()) {
            case MACHINE -> machines.remove(last.pos());
            case IO_IN -> ioInputs.removeIf(e -> e.pos().equals(last.pos()));
            case IO_OUT -> ioOutputs.removeIf(e -> e.pos().equals(last.pos()));
            case STORAGE -> storages.remove(last.pos());
            case MB_CTRL -> {
                mbControllers.remove(last.pos());
                rebuildMbAssignments();
            }
            case MB_PORT -> {
                mbPorts.remove(last.pos());
                rebuildMbAssignments();
            }
        }
    }

    private UiActionResult confirmSelection(List<BlockPos3> positions) {
        if (!sameWorld()) return worldChanged();
        return selection.accept(positions);
    }

    private boolean sameWorld() {
        StorageAccessConfig rules = StorageAccessConfig.get();
        rules.ensureLoadedCurrent();
        return startWorldId == null || startWorldId.isEmpty() || startWorldId.equals(rules.worldId());
    }

    private UiActionResult worldChanged() {
        return UiActionResult.fail("WORLD_CHANGED", zhEn("世界或维度已变化，请取消后重选", "World changed. Cancel and retry."));
    }

    public UiActionResult commit(World world) {
        if (selecting()) {
            if (context == Context.AREAS) {
                if (!area.isReady()) return UiActionResult.fail(zhEn("请选择两个对角点", "Select both corners"));
                return confirmSelection(List.of(area.getMinPos(), area.getMaxPos()));
            }
            var selected = context == Context.STORAGE ? storages : machines;
            if (selected.isEmpty()) return UiActionResult.fail(zhEn("请先选择设备", "Select a device"));
            return confirmSelection(List.copyOf(selected));
        }
        if (!sameWorld()) return worldChanged();
        return context == Context.MULTIBLOCK ? commitMultiblocks(world, StorageAccessConfig.get()) : commitExternalIo(world);
    }

    private UiActionResult commitExternalIo(World world) {
        if (machines.size() != 1) return UiActionResult.fail(zhEn("请先选择一台机器", "Pick one machine first"));
        if (!hasExternalIo()) return UiActionResult.fail(zhEn("请选择进料口或出料口", "Pick an input or output"));
        BlockPos3 machinePos = machines.get(0);
        ProductionLineStore store = ProductionLineStore.get();
        store.ensureLoadedCurrent();
        ProductionLine old = existingLineId != null ? store.getLine(existingLineId)
                : store.findSingleMachineProxy(machinePos);
        if (existingLineId != null && (old == null || old.mode != ProductionLine.Mode.SINGLE_MACHINE_PROXY)) {
            return UiActionResult.fail(zhEn("原绑定已变化，请重新选择", "Binding changed. Select it again."));
        }
        // 保存时重读两半，避免点选之后并箱、改绑或移除设备导致端口越权。
        var verified = new UnifiedBindDraft(Context.MACHINES, Mode.IO_INPUT, label, old == null ? null : old.id);
        verified.machines.add(machinePos);
        var lines = store.forEditing();
        for (Mode role : List.of(Mode.IO_INPUT, Mode.IO_OUTPUT)) {
            boolean input = role == Mode.IO_INPUT;
            for (BlockEndpoint port : input ? ioInputs : ioOutputs) {
                WorldStation station = StationRegistry.get().inspectMachineIo(world, port.pos());
                UiActionResult check = verified.pickIoChest(input, port.pos(),
                        station == null ? null : station.type, StationRegistry.findPairedDoubleChestPos(world, port.pos()), lines);
                if (!check.ok) return check;
            }
        }
        if (verified.ioInputs.size() != ioInputs.size() || verified.ioOutputs.size() != ioOutputs.size()) {
            return UiActionResult.fail(zhEn("箱子已合并，请重新选择端口", "Chests merged. Select ports again."));
        }
        String id = old != null ? old.id : store.nextUniqueId("proxy");
        String name = !label.isEmpty() ? label : (old != null ? old.name : zhEn("外置 IO ", "External IO ") + machinePos);
        List<PortBinding> inPorts = new ArrayList<>();
        for (BlockEndpoint e : ioInputs) inPorts.add(PortBinding.generic(e.pos(), PortRole.INPUT_PORT));
        List<PortBinding> outPorts = new ArrayList<>();
        for (BlockEndpoint e : ioOutputs) outPorts.add(PortBinding.generic(e.pos(), PortRole.OUTPUT_PORT));
        ProductionLine line = new ProductionLine(id, name, ProductionLine.Mode.SINGLE_MACHINE_PROXY,
                old == null ? null : old.region, machinePos, inPorts, outPorts,
                old == null ? Collections.emptyList() : old.blackBoxRecipes,
                old == null ? Collections.emptyList() : old.passiveOutputs,
                old == null || old.enabled, old == null ? ProductionLine.Setup.AUTO : old.setup,
                old == null ? List.of() : old.bufferChests);
        return ProductionLineUiApi.get().putLine(line);
    }

    private UiActionResult commitMultiblocks(World world, StorageAccessConfig rules) {
        if (mbControllers.isEmpty()) {
            return UiActionResult.fail(zhEn("请先点选至少 1 台多方块控制器", "Pick at least one controller first"));
        }
        int incomplete = 0;
        for (BlockPos3 c : mbControllers.keySet()) {
            if (!mbControllerReady(c)) incomplete++;
        }
        if (incomplete > 0) {
            return UiActionResult.fail(zhEn("还有 " + incomplete + " 台控制器缺少输入或输出仓室（黄框）",
                    incomplete + " controller(s) still missing input or output ports"));
        }
        var updates = new LinkedHashMap<BlockPos3, MultiblockBinding>();
        if (world == null) return UiActionResult.notInWorld();
        for (var ctrl : mbControllers.entrySet()) {
            var pos = ctrl.getKey();
            var ports = mbAssignments.get(pos);
            var live = GtMachineInspector.portChoices(world, pos);
            if (live == null)
                return UiActionResult.fail(zhEn("未读到控制器 · ", "Controller unavailable · ") + pos);
            if (live.id() != ctrl.getValue().id())
                return UiActionResult.fail(zhEn("控制器已更换 · ", "Controller replaced · ") + pos);
            for (var entry : ports.entrySet()) {
                var port = entry.getKey();
                if (entry.getValue().equals(live.ports().get(port))) continue;
                if (!rules.isMachinePartPermitted(port, pos))
                    return UiActionResult.fail(zhEn("仓室受限或超出范围 · ", "Port blocked or out of range · ") + port);
                if (!entry.getValue().equals(GtMachineInspector.portAt(world, port)))
                    return UiActionResult.fail(zhEn("仓室未加载、已拆除或已更换 · ", "Port unavailable or replaced · ") + port);
                return UiActionResult.fail(zhEn("仓室 ", "Port ") + port + zhEn(" 不属于控制器 ", " does not belong to ") + pos);
            }
            updates.put(pos, new MultiblockBinding(live.id(), ports));
        }
        if (com.gtnhrts.production.execution.TaskManager.get().hasWorkspaceOperations())
            return UiActionResult.fail(zhEn("设备仍在使用，请从产线编辑页暂存修正", "Devices busy. Stage changes in the line editor."));
        if (!rules.setBindings(updates))
            return UiActionResult.fail(zhEn("仓室受保护或绑定冲突，未修改任何控制器", "Blocked or conflicting ports. No changes saved."));
        for (var pos : updates.keySet())
            StationRegistry.get().refreshController(world, pos, RtsUiApi.world().getPlayerFeet());
        int saved = updates.size();
        return UiActionResult.ok(zhEn("已绑定多方块 ×", "Bound multiblocks ×") + saved
                + zhEn("（共 " + mbPorts.size() + " 个仓室，兼容工序可并行）",
                " (" + mbPorts.size() + " ports; compatible batches can run together)"));
    }

    public String prompt() {
        if (flightZone()) {
            if (area.isIdle()) return zhEn("点选地面的第一个角", "Pick the first corner on the ground");
            if (!area.isReady()) return zhEn("点选地面的对角", "Pick the opposite corner on the ground");
            return zhEn("滚轮调高度，Enter 保存", "Scroll to change height. Enter to save");
        }
        if (openOnPick) return zhEn("左键点选机器，直接打开产线设置", "Click a machine to open its line settings");
        if (context == Context.AREAS) {
            if (area.isIdle()) return zhEn("选择起点 A", "Pick the first corner A");
            if (!area.isReady()) return zhEn("选择对角点 B", "Pick the opposite corner B");
            return zhEn("核对选区范围", "Check the selected area");
        }
        if (selecting()) {
            boolean empty = context == Context.STORAGE ? storages.isEmpty() : machines.isEmpty();
            if (!empty) return zhEn("再次点击已选方块可取消选择", "Click a selected block again to deselect it");
            return context == Context.STORAGE ? zhEn("选择容器", "Click a container")
                    : zhEn("选择机器", "Click a machine");
        }
        return switch (mode) {
            case MB_CONTROLLERS -> zhEn("选择控制器，再用滚轮切换到仓室", "Pick controllers, then scroll to buses and hatches");
            case MB_PORTS -> zhEn("选择总线和流体仓，所有控制器就绪后保存", "Pick buses and hatches, then save when all controllers are ready");
            case IO_INPUT -> zhEn("选择一个或多个进料箱", "Pick one or more input chests");
            case IO_OUTPUT -> zhEn("选择最终收货的箱子或漏斗", "Pick the final chests or hoppers");
            default -> label;
        };
    }

    public String summaryLine() {
        if (flightZone()) {
            if (!area.isReady()) return prompt();
            return area.getWidth() + " × " + area.getDepth() + zhEn("  ·  高 ", "  ·  Height ") + flightHeight
                    + zhEn(" 格  ·  顶 Y=", "  ·  Top Y=") + area.getMaxY();
        }
        if (openOnPick) return zhEn("原版熔炉、GT 单方块或多方块控制器", "Vanilla furnace, GT machine or controller");
        return switch (context) {
            case MACHINES -> {
                if (hasExternalIo()) {
                    yield zhEn("主机 ", "Machine ") + machines.get(0)
                            + zhEn("   进料口 ×", "   In ×") + ioInputs.size()
                            + zhEn("   出料口 ×", "   Out ×") + ioOutputs.size();
                }
                yield zhEn("已选机器 ×", "Selected machines ×") + machines.size();
            }
            case STORAGE -> zhEn("已选容器 ×", "Selected containers ×") + storages.size();
            case AREAS -> {
                if (area.isReady()) yield area.getMinPos() + " → " + area.getMaxPos()
                        + "   " + area.getWidth() + "×" + area.getHeight() + "×" + area.getDepth();
                String a = area.getCornerA() == null ? "—" : area.getCornerA().toString();
                yield "A " + a + "   B —";
            }
            case MULTIBLOCK -> {
                int ready = 0;
                for (BlockPos3 c : mbControllers.keySet()) if (mbControllerReady(c)) ready++;
                int inI = 0, outI = 0, inF = 0, outF = 0;
                for (MultiblockBinding.Port p : mbPorts.values()) {
                    switch (p.kind()) {
                        case ITEM_IN -> inI++;
                        case ITEM_OUT -> outI++;
                        case FLUID_IN -> inF++;
                        case FLUID_OUT -> outF++;
                    }
                }
                yield zhEn("控制器 ", "Controllers ") + ready + "/" + mbControllers.size() + zhEn(" 就绪", " ready")
                        + zhEn("   物进×", "   I-In×") + inI + zhEn(" 物出×", " I-Out×") + outI
                        + zhEn(" 液进×", " F-In×") + inF + zhEn(" 液出×", " F-Out×") + outF;
            }
        };
    }
}
