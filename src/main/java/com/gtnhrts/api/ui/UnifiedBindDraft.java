package com.gtnhrts.api.ui;

import com.gtnhrts.building.projection.AreaBoxSelection;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLine.PortBinding;
import com.gtnhrts.production.lines.ProductionLine.PortRole;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.MultiblockBinding;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.AreaScope;
import com.gtnhrts.world.StorageAccessConfig.MachineRule;
import com.gtnhrts.world.StorageAccessConfig.TransferMode;
import com.gtnhrts.world.WorldStation;
import net.minecraft.world.World;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.client.RtsI18n.zhEn;

/**
 * 统一的世界内点选绑定草稿：支持左键点选、右键逐级撤销、滚轮切换模式、Enter 批量保存、Esc 取消。
 * <ul>
 *   <li>{@link Context#MACHINES}：多选机器白/黑名单；单台机器时滚轮解锁外置 IO（支持单边与多进/多出料口，自动加白）；</li>
 *   <li>{@link Context#STORAGE}：多选仓储白/黑名单及只取/只存/禁存取方向；</li>
 *   <li>{@link Context#AREAS}：两点成框划定工作区、被动保护、黑箱产线或区域名单；</li>
 *   <li>{@link Context#MULTIBLOCK}：多联多方块点选（先连点控制器，再点选固体总线/流体仓按包络自动归属共墙主机）。</li>
 * </ul>
 */
public final class UnifiedBindDraft {
    public enum Context { MACHINES, STORAGE, AREAS, MULTIBLOCK }

    public enum Mode {
        SELECT("选择设备", "Select devices", 0x4BB5FF),
        REMOVE("移除", "Remove", 0xFF6B6B),
        RESTORE("恢复", "Restore", 0x37E39F),
        // 机器上下文
        MACHINE_WHITELIST("白名单", "Allow", 0x37E39F),
        MACHINE_BLACKLIST("黑名单", "Deny", 0xFF6B6B),
        IO_INPUT("+ 进料口", "+ Input", 0x4BB5FF),
        IO_OUTPUT("+ 出料口", "+ Output", 0x37E39F),
        // 仓储上下文
        STORAGE_WHITELIST("白名单", "Allow", 0x37E39F),
        STORAGE_BLACKLIST("黑名单", "Deny", 0xFF6B6B),
        STORAGE_FETCH_ONLY("只取", "Take", 0x4BB5FF),
        STORAGE_DEPOSIT_ONLY("只存", "Store", 0xFFC84A),
        STORAGE_DISABLED("禁存取", "Disable", 0xFF6B6B),
        // 区域与保护上下文
        AREA_MACHINES("机器工作区", "Machine Area", 0x4BB5FF),
        AREA_STORAGE("仓储工作区", "Storage Area", 0x37E39F),
        AREA_BOTH("综合工作区", "Full Area", 0x5CE1E6),
        LINE_PASSIVE("被动保护", "Passive Line", 0xC678DD),
        LINE_BLACK_BOX("黑箱产线", "Black-Box", 0xFF9F43),
        REGION_MACHINE_ALLOW("机器白名单区", "Allow Machines", 0x37E39F),
        REGION_MACHINE_DENY("机器黑名单区", "Deny Machines", 0xFF6B6B),
        REGION_STORAGE_ALLOW("仓储白名单区", "Allow Storage", 0x37E39F),
        REGION_STORAGE_DENY("仓储黑名单区", "Deny Storage", 0xFF6B6B),
        // 多方块绑定上下文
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

    public record MbController(BlockPos3 pos, int controllerId, String name, int[] envelope) {}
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
    private Context context;
    private Mode mode;
    private final Deque<UndoEntry> history = new ArrayDeque<>();

    // MACHINES & External IO
    private final List<BlockPos3> machines = new ArrayList<>();
    private final List<BlockEndpoint> ioInputs = new ArrayList<>();
    private final List<BlockEndpoint> ioOutputs = new ArrayList<>();
    private boolean machineBlacklistMode;

    // STORAGE
    private final List<BlockPos3> storages = new ArrayList<>();

    // AREAS
    public final AreaBoxSelection area = new AreaBoxSelection();

    // MULTIBLOCK
    private final Map<BlockPos3, MbController> mbControllers = new LinkedHashMap<>();
    private final Map<BlockPos3, MultiblockBinding.Port> mbPorts = new LinkedHashMap<>();
    private final Map<BlockPos3, Map<BlockPos3, MultiblockBinding.Port>> mbAssignments = new LinkedHashMap<>();

    private UnifiedBindDraft(Context context, Mode initialMode, String label, String existingLineId) {
        StorageAccessConfig.get().ensureLoadedCurrent();
        this.startWorldId = StorageAccessConfig.get().worldId();
        this.context = context;
        this.mode = initialMode;
        this.label = label == null ? "" : label.trim();
        this.existingLineId = existingLineId;
    }

    @FunctionalInterface
    public interface Selection {
        UiActionResult accept(List<BlockPos3> positions);
    }
    private Selection selection;

    /** 工作区选择器只暴露本次动作，普通视角与俯视模式共用同一份草稿。 */
    public static UnifiedBindDraft select(Context context, Mode mode, String label, Selection handler) {
        var draft = new UnifiedBindDraft(context, mode, label, null);
        draft.selection = java.util.Objects.requireNonNull(handler);
        return draft;
    }

    public boolean selecting() { return selection != null; }

    public static UnifiedBindDraft machines() {
        return new UnifiedBindDraft(Context.MACHINES, Mode.MACHINE_WHITELIST, "", null);
    }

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

    public static UnifiedBindDraft storage() {
        return new UnifiedBindDraft(Context.STORAGE, Mode.STORAGE_WHITELIST, "", null);
    }

    public static UnifiedBindDraft areas(String label) {
        return new UnifiedBindDraft(Context.AREAS, Mode.AREA_BOTH, label, null);
    }

    public static UnifiedBindDraft areas(Mode initialMode, String label) {
        return new UnifiedBindDraft(Context.AREAS, initialMode == null ? Mode.AREA_BOTH : initialMode, label, null);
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
                    existing.ports().forEach((p, port) -> {
                        draft.mbPorts.put(p, port);
                        draft.mbAssignments.computeIfAbsent(controllerPos, k -> new LinkedHashMap<>()).put(p, port);
                    });
                }
                draft.mode = Mode.MB_PORTS;
            }
        }
        return draft;
    }

    public Context context() { return context; }
    public Mode mode() { return mode; }
    public List<BlockPos3> selectedMachines() { return Collections.unmodifiableList(machines); }
    public List<BlockEndpoint> ioInputs() { return Collections.unmodifiableList(ioInputs); }
    public List<BlockEndpoint> ioOutputs() { return Collections.unmodifiableList(ioOutputs); }
    public List<BlockPos3> storages() { return Collections.unmodifiableList(storages); }
    public Map<BlockPos3, MbController> mbControllers() { return Collections.unmodifiableMap(mbControllers); }
    public Map<BlockPos3, MultiblockBinding.Port> mbPorts() { return Collections.unmodifiableMap(mbPorts); }

    public boolean mbControllerReady(BlockPos3 ctrl) {
        Map<BlockPos3, MultiblockBinding.Port> assigned = mbAssignments.get(ctrl);
        return assigned != null && MultiblockBinding.complete(assigned);
    }

    public boolean hasExternalIo() {
        return !ioInputs.isEmpty() || !ioOutputs.isEmpty();
    }

    public List<Mode> availableModes() {
        if (selecting()) return List.of(mode);
        return switch (context) {
            case MACHINES -> {
                if (hasExternalIo()) {
                    yield List.of(Mode.MACHINE_WHITELIST, Mode.IO_INPUT, Mode.IO_OUTPUT);
                }
                if (machines.size() == 1 && !machineBlacklistMode) {
                    yield List.of(Mode.MACHINE_WHITELIST, Mode.MACHINE_BLACKLIST, Mode.IO_INPUT, Mode.IO_OUTPUT);
                }
                yield List.of(Mode.MACHINE_WHITELIST, Mode.MACHINE_BLACKLIST);
            }
            case STORAGE -> List.of(Mode.STORAGE_WHITELIST, Mode.STORAGE_BLACKLIST,
                    Mode.STORAGE_FETCH_ONLY, Mode.STORAGE_DEPOSIT_ONLY, Mode.STORAGE_DISABLED);
            case AREAS -> List.of(Mode.AREA_BOTH, Mode.AREA_MACHINES, Mode.AREA_STORAGE,
                    Mode.LINE_PASSIVE, Mode.LINE_BLACK_BOX,
                    Mode.REGION_MACHINE_ALLOW, Mode.REGION_MACHINE_DENY,
                    Mode.REGION_STORAGE_ALLOW, Mode.REGION_STORAGE_DENY);
            case MULTIBLOCK -> List.of(Mode.MB_CONTROLLERS, Mode.MB_PORTS);
        };
    }

    public void cycleWheel(int dwheel) {
        if (dwheel == 0) return;
        List<Mode> modes = availableModes();
        int idx = modes.indexOf(mode);
        if (idx < 0) idx = 0;
        int next = Math.floorMod(idx - Integer.signum(dwheel), modes.size());
        setMode(modes.get(next));
    }

    public void setMode(Mode next) {
        if (next == null) return;
        this.mode = next;
        if (next == Mode.MACHINE_BLACKLIST) {
            machineBlacklistMode = true;
            ioInputs.clear();
            ioOutputs.clear();
        } else if (next == Mode.MACHINE_WHITELIST) {
            machineBlacklistMode = false;
        }
    }

    public void cycleContext() {
        if (selecting() || existingLineId != null || context == Context.MULTIBLOCK) return;
        if (!history.isEmpty() || !area.isIdle()) return;
        context = switch (context) {
            case MACHINES -> Context.STORAGE;
            case STORAGE -> Context.AREAS;
            default -> Context.MACHINES;
        };
        mode = availableModes().get(0);
    }

    public UiActionResult pick(World world, BlockPos3 pos) {
        if (pos == null) return UiActionResult.fail(zhEn("请对准一个方块", "Aim at a block"));
        if (selecting() && context != Context.AREAS) {
            var list = context == Context.STORAGE ? storages : machines;
            if (list.remove(pos)) {
                history.removeIf(entry -> entry.pos.equals(pos));
                return UiActionResult.ok(prompt());
            }
            list.add(pos);
            history.push(new UndoEntry(context == Context.STORAGE ? ActionKind.STORAGE : ActionKind.MACHINE, pos));
            return UiActionResult.ok(prompt());
        }
        return switch (context) {
            case MACHINES -> pickInMachineContext(world, pos);
            case STORAGE -> pickInStorageContext(pos);
            case AREAS -> pickInAreaContext(pos);
            case MULTIBLOCK -> mode == Mode.MB_CONTROLLERS
                    ? pickMultiblockController(world, pos)
                    : pickMultiblockPort(world, pos);
        };
    }

    /** 无头单元测试入口：直接传入已解析的方块类型和双箱伴侣。 */
    public UiActionResult pickMachineEndpointForTest(BlockPos3 pos, StationType type, BlockPos3 partner,
                                                     List<ProductionLine> lines) {
        if (mode == Mode.MACHINE_WHITELIST || mode == Mode.MACHINE_BLACKLIST) {
            return pickMachineBlock(pos);
        }
        return pickIoChest(mode == Mode.IO_INPUT, pos, type, partner, lines);
    }

    private UiActionResult pickInMachineContext(World world, BlockPos3 pos) {
        if (mode == Mode.MACHINE_WHITELIST || mode == Mode.MACHINE_BLACKLIST) {
            return pickMachineBlock(pos);
        }
        WorldStation station = world == null ? null : StationRegistry.get().inspectMachineIo(world, pos);
        StationType type = station == null ? null : station.type;
        BlockPos3 partner = world == null ? null : StationRegistry.findPairedDoubleChestPos(world, pos);
        ProductionLineStore.get().ensureLoadedCurrent();
        return pickIoChest(mode == Mode.IO_INPUT, pos, type, partner, ProductionLineStore.get().forEditing());
    }

    private UiActionResult pickMachineBlock(BlockPos3 pos) {
        if (hasExternalIo()) {
            // 已绑定了进/出料口时，点选机器即替换当前主机坐标。
            if (machines.size() == 1 && machines.get(0).equals(pos)) {
                return UiActionResult.ok(prompt());
            }
            for (BlockEndpoint e : ioInputs) if (e.overlaps(pos, null)) {
                return UiActionResult.fail(zhEn("主机不能与进料口重叠", "Machine cannot overlap an input port"));
            }
            for (BlockEndpoint e : ioOutputs) if (e.overlaps(pos, null)) {
                return UiActionResult.fail(zhEn("主机不能与出料口重叠", "Machine cannot overlap an output port"));
            }
            machines.clear();
            machines.add(pos);
            history.push(new UndoEntry(ActionKind.MACHINE, pos));
            return UiActionResult.ok(prompt());
        }
        if (machines.contains(pos)) {
            machines.remove(pos);
            return UiActionResult.ok(zhEn("已取消选择 ", "Unselected ") + pos);
        }
        machines.add(pos);
        history.push(new UndoEntry(ActionKind.MACHINE, pos));
        return UiActionResult.ok(prompt());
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
            return UiActionResult.fail(zhEn("请选择物品箱（管道和漏斗无需点选）", "Pick a chest (skip pipes and hoppers)"));
        }
        if (pos.equals(machinePos) || (partner != null && partner.equals(machinePos))) {
            return UiActionResult.fail(zhEn("进/出料口不能与机器本身重叠", "Port cannot overlap the machine"));
        }
        if (StorageAccessConfig.get().isManuallyBlocked(pos)) {
            return UiActionResult.fail(zhEn("此处受黑名单保护", "This chest is blacklisted"));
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
            if (line.id.equals(existingLineId)) continue;
            if (line.conflictsWithBinding(pos, partner, !isInput)) {
                return UiActionResult.fail(zhEn("此处已被产线占用 · ", "Already used by ") + line.name);
            }
        }
        target.add(new BlockEndpoint(pos, partner));
        history.push(new UndoEntry(isInput ? ActionKind.IO_IN : ActionKind.IO_OUT, pos));
        return UiActionResult.ok(prompt());
    }

    private UiActionResult pickInStorageContext(BlockPos3 pos) {
        if (storages.contains(pos)) {
            storages.remove(pos);
            return UiActionResult.ok(zhEn("已取消选择 ", "Unselected ") + pos);
        }
        storages.add(pos);
        history.push(new UndoEntry(ActionKind.STORAGE, pos));
        return UiActionResult.ok(prompt());
    }

    private UiActionResult pickInAreaContext(BlockPos3 pos) {
        if (area.isIdle()) area.setCornerA(pos.x, pos.y, pos.z);
        else area.setCornerB(pos.x, pos.y, pos.z);
        return UiActionResult.ok(prompt());
    }

    public UiActionResult pickMultiblockController(World world, BlockPos3 pos) {
        if (mbControllers.containsKey(pos)) {
            mbControllers.remove(pos);
            mbAssignments.remove(pos);
            rebuildMbAssignments();
            return UiActionResult.ok(zhEn("已移除控制器 ", "Removed controller ") + pos);
        }
        GtMachineInspector.Controller info = world == null ? null : GtMachineInspector.portChoices(world, pos);
        if (info == null) {
            return UiActionResult.fail(zhEn("请对准已加载的 GT 多方块控制器", "Aim at a loaded GT multiblock controller"));
        }
        int[] env = GtMachineInspector.controllerEnvelope(world, pos);
        return addMultiblockController(new MbController(pos, info.id(), info.name(), env));
    }

    /** 无头单元测试入口：直接注册多方块控制器。 */
    public UiActionResult addMultiblockController(MbController ctrl) {
        mbControllers.put(ctrl.pos(), ctrl);
        mbAssignments.computeIfAbsent(ctrl.pos(), k -> new LinkedHashMap<>());
        history.push(new UndoEntry(ActionKind.MB_CTRL, ctrl.pos()));
        rebuildMbAssignments();
        return UiActionResult.ok(prompt());
    }

    public UiActionResult pickMultiblockPort(World world, BlockPos3 pos) {
        if (mbControllers.isEmpty()) {
            return UiActionResult.fail(zhEn("请先滚轮切到「选控制器」点选至少 1 台主机", "Select at least one controller first"));
        }
        if (mbPorts.containsKey(pos)) {
            mbPorts.remove(pos);
            rebuildMbAssignments();
            return UiActionResult.ok(zhEn("已移除仓室 ", "Removed port ") + pos);
        }
        MultiblockBinding.Port port = world == null ? null : GtMachineInspector.portAt(world, pos);
        if (port == null) {
            return UiActionResult.fail(zhEn("请对准 GT 物品总线或流体仓（支持固体、液体、气体）",
                    "Aim at a GT item bus or fluid hatch"));
        }
        if (matchingControllersForPort(pos).stream().anyMatch(c -> !StorageAccessConfig.get().isMachinePartPermitted(pos,c))) {
            return UiActionResult.fail(zhEn("该仓室在黑名单/保护区或工作区外", "Port is blocked or outside work area"));
        }
        return addMultiblockPort(pos, port);
    }

    /** 无头单元测试入口：直接注册仓室并按包络自动分配给命中的多联控制器。 */
    public UiActionResult addMultiblockPort(BlockPos3 pos, MultiblockBinding.Port port) {
        if (mbControllers.isEmpty()) {
            return UiActionResult.fail(zhEn("请先选控制器", "Select controllers first"));
        }
        List<BlockPos3> owners = matchingControllersForPort(pos);
        if (owners.isEmpty()) {
            return UiActionResult.fail(zhEn("该仓室不在任何已选控制器的结构范围内", "Port is outside selected controllers' structure"));
        }
        mbPorts.put(pos, port);
        history.push(new UndoEntry(ActionKind.MB_PORT, pos));
        rebuildMbAssignments();
        return UiActionResult.ok(prompt());
    }

    private List<BlockPos3> matchingControllersForPort(BlockPos3 pos) {
        List<BlockPos3> matched = new ArrayList<>();
        for (MbController ctrl : mbControllers.values()) {
            int[] env = ctrl.envelope();
            if (env != null && GtMachineInspector.MultiblockEnvelopePolicy.isWithinEnvelope(env, pos.x, pos.y, pos.z)) {
                matched.add(ctrl.pos());
            }
        }
        if (matched.isEmpty() && mbControllers.size() == 1) {
            // 单台非标大型多方块允许兜底归属到唯一选中的控制器。
            MbController only = mbControllers.values().iterator().next();
            if (only.envelope() == null) matched.add(only.pos());
        }
        return matched;
    }

    private void rebuildMbAssignments() {
        mbAssignments.clear();
        for (BlockPos3 c : mbControllers.keySet()) mbAssignments.put(c, new LinkedHashMap<>());
        for (Map.Entry<BlockPos3, MultiblockBinding.Port> pe : mbPorts.entrySet()) {
            for (BlockPos3 owner : matchingControllersForPort(pe.getKey())) {
                mbAssignments.get(owner).put(pe.getKey(), pe.getValue());
            }
        }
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
        // 若当前模式因撤销已不可用（如撤销唯一机器后处于 IO 模式），自动回到首项。
        if (!availableModes().contains(mode)) mode = availableModes().get(0);
    }

    public UiActionResult commit(World world) {
        StorageAccessConfig rules = StorageAccessConfig.get();
        rules.ensureLoadedCurrent();
        if (startWorldId != null && !startWorldId.isEmpty() && !startWorldId.equals(rules.worldId())) {
            return UiActionResult.fail("WORLD_CHANGED", zhEn("世界或维度已变化，请取消后重选", "World changed. Cancel and retry."));
        }
        if (selecting()) {
            if (context == Context.AREAS) {
                if (!area.isReady()) return UiActionResult.fail(zhEn("请选择两个对角点", "Select both corners"));
                return selection.accept(List.of(area.getCornerA(), area.getCornerB()));
            }
            var selected = context == Context.STORAGE ? storages : machines;
            if (selected.isEmpty()) return UiActionResult.fail(zhEn("请先选择设备", "Select a device"));
            return selection.accept(List.copyOf(selected));
        }
        return switch (context) {
            case MACHINES -> commitMachines(world, rules);
            case STORAGE -> commitStorage(rules);
            case AREAS -> commitArea(rules);
            case MULTIBLOCK -> commitMultiblocks(world, rules);
        };
    }

    private UiActionResult commitMachines(World world, StorageAccessConfig rules) {
        if (machines.isEmpty()) {
            return UiActionResult.fail(zhEn("请先左键选择至少 1 台机器", "Pick at least one machine first"));
        }
        if (hasExternalIo()) {
            BlockPos3 machinePos = machines.get(0);
            ProductionLineStore store = ProductionLineStore.get();
            store.ensureLoadedCurrent();
            ProductionLine old = existingLineId != null ? store.getLine(existingLineId)
                    : store.findSingleMachineProxy(machinePos);
            if (existingLineId != null && (old == null || old.mode != ProductionLine.Mode.SINGLE_MACHINE_PROXY)) {
                return UiActionResult.fail(zhEn("原绑定已变化，请重新选择", "Binding changed. Select it again."));
            }
            // 保存时重读两半，避免点选之后并箱、改绑或加黑名单导致端口越权。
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
                    old == null || old.enabled, old == null ? ProductionLine.Setup.AUTO : old.setup);
            return ProductionLineUiApi.get().putLine(line);
        }
        MachineRule rule = mode == Mode.MACHINE_BLACKLIST ? MachineRule.BLACKLIST : MachineRule.WHITELIST;
        for (BlockPos3 pos : machines) {
            rules.setMachineRule(pos, rule);
        }
        return UiActionResult.ok((rule == MachineRule.WHITELIST ? zhEn("已加入机器白名单 ×", "Allowed machines ×")
                : zhEn("已加入机器黑名单 ×", "Blocked machines ×")) + machines.size());
    }

    private UiActionResult commitStorage(StorageAccessConfig rules) {
        if (storages.isEmpty()) {
            return UiActionResult.fail(zhEn("请先左键选择至少 1 个容器", "Pick at least one container first"));
        }
        StorageUiApi api = StorageUiApi.get();
        for (BlockPos3 pos : storages) {
            switch (mode) {
                case STORAGE_WHITELIST -> api.addWhitelistBlock(pos);
                case STORAGE_BLACKLIST -> api.addBlacklistBlock(pos);
                case STORAGE_FETCH_ONLY -> api.setTransferMode(pos, TransferMode.FETCH_ONLY);
                case STORAGE_DEPOSIT_ONLY -> api.setTransferMode(pos, TransferMode.DEPOSIT_ONLY);
                case STORAGE_DISABLED -> api.setTransferMode(pos, TransferMode.DISABLED);
                default -> {}
            }
        }
        return UiActionResult.ok(zhEn("已更新仓储规则（", "Updated storage (") + mode.label() + " ×" + storages.size() + "）");
    }

    private UiActionResult commitArea(StorageAccessConfig rules) {
        if (!area.isReady()) {
            return UiActionResult.fail(zhEn("请先左键选择两个对角点", "Pick both opposite corners first"));
        }
        BlockPos3[] norm = RegionDrawDraft.normalizeBox(area.getCornerA(), area.getCornerB());
        BlockPos3 min = norm[0], max = norm[1];
        String name = label.isEmpty() ? mode.label() : label;
        return switch (mode) {
            case AREA_MACHINES -> saveWorkArea(rules, name, AreaScope.MACHINES, min, max);
            case AREA_STORAGE -> saveWorkArea(rules, name, AreaScope.STORAGE, min, max);
            case AREA_BOTH -> saveWorkArea(rules, name, AreaScope.BOTH, min, max);
            case LINE_PASSIVE -> ProductionLineUiApi.get().createLineInRegion(name, ProductionLine.Mode.PASSIVE, min, max);
            case LINE_BLACK_BOX -> ProductionLineUiApi.get().createLineInRegion(name, ProductionLine.Mode.BLACK_BOX, min, max);
            case REGION_MACHINE_ALLOW -> {
                rules.addMachineRegion(MachineRule.WHITELIST, name, min, max);
                yield UiActionResult.ok(zhEn("已保存机器白名单区 · ", "Saved machine allow zone · ") + name);
            }
            case REGION_MACHINE_DENY -> {
                rules.addMachineRegion(MachineRule.BLACKLIST, name, min, max);
                yield UiActionResult.ok(zhEn("已保存机器黑名单区 · ", "Saved machine deny zone · ") + name);
            }
            case REGION_STORAGE_ALLOW -> {
                StorageUiApi.get().addWhitelistRegion(name, min, max);
                yield UiActionResult.ok(zhEn("已保存仓储白名单区 · ", "Saved storage allow zone · ") + name);
            }
            case REGION_STORAGE_DENY -> {
                StorageUiApi.get().addBlacklistRegion(name, min, max);
                yield UiActionResult.ok(zhEn("已保存仓储黑名单区 · ", "Saved storage deny zone · ") + name);
            }
            default -> UiActionResult.fail("UNKNOWN_MODE", zhEn("未知模式", "Unknown mode"));
        };
    }

    private static UiActionResult saveWorkArea(StorageAccessConfig rules, String name, AreaScope scope,
                                               BlockPos3 min, BlockPos3 max) {
        if (!rules.addWorkArea(name, scope, min, max)) {
            return UiActionResult.fail("DUPLICATE", zhEn("该工作区已存在或坐标无效", "Duplicate or invalid work area"));
        }
        return UiActionResult.ok(zhEn("已保存工作区 · ", "Saved work area · ") + name);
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
        for (MbController ctrl : mbControllers.values()) {
            Map<BlockPos3, MultiblockBinding.Port> ports = mbAssignments.get(ctrl.pos());
            if (world != null) {
                var live = GtMachineInspector.portChoices(world, ctrl.pos());
                if (live == null || live.id() != ctrl.controllerId() || !live.ports().entrySet().containsAll(ports.entrySet()))
                    return UiActionResult.fail(zhEn("仓室、方向或主机已变化，请重新选择 · ", "Controller or port changed · ") + ctrl.pos());
            }
            updates.put(ctrl.pos(), new MultiblockBinding(ctrl.controllerId(), ports));
        }
        if (world != null && com.gtnhrts.production.execution.TaskManager.get().hasWorkspaceOperations())
            return UiActionResult.fail(zhEn("设备仍在使用，请从产线编辑页暂存修正", "Devices busy. Stage changes in the line editor."));
        if (!rules.setBindings(updates))
            return UiActionResult.fail(zhEn("仓室受保护或绑定冲突，未修改任何控制器", "Blocked or conflicting ports. No changes saved."));
        for (var pos : updates.keySet()) if (world != null)
            StationRegistry.get().refreshController(world, pos, RtsUiApi.world().getPlayerFeet());
        int saved = updates.size();
        return UiActionResult.ok(zhEn("已绑定多方块 ×", "Bound multiblocks ×") + saved
                + zhEn("（共 " + mbPorts.size() + " 个仓室，兼容工序可并行）",
                " (" + mbPorts.size() + " ports; compatible batches can run together)"));
    }

    public String prompt() {
        if (selecting()) return label + (context != Context.AREAS ? zhEn(" · 再点一次取消选择", " · Click again to unselect")
                : area.isIdle() ? zhEn(" · 选择起点", " · Pick first corner")
                : area.isReady() ? zhEn(" · 确认范围", " · Confirm area") : zhEn(" · 选择对角点", " · Pick opposite corner"));
        return switch (context) {
            case MACHINES -> {
                if (mode == Mode.IO_INPUT) yield zhEn("左键连点进料箱（可多选，支持单边）", "Click input chest(s) (multi-pick, single-sided OK)");
                if (mode == Mode.IO_OUTPUT) yield zhEn("左键连点出料箱（可多选，支持单边）", "Click output chest(s) (multi-pick, single-sided OK)");
                if (machines.size() == 1 && !machineBlacklistMode) {
                    yield zhEn("Enter 保存白名单，左键续选更多机器，或滚轮绑进/出料口", "Enter to allow, click more, or wheel for IO ports");
                }
                yield mode == Mode.MACHINE_BLACKLIST
                        ? zhEn("左键连点机器加入黑名单", "Click machine(s) to block")
                        : zhEn("左键连点机器加入白名单", "Click machine(s) to allow");
            }
            case STORAGE -> zhEn("左键连点容器设为「" + mode.label() + "」", "Click container(s) for " + mode.label());
            case AREAS -> area.isIdle() ? zhEn("左键选起点角点 A（滚轮可切换区域类型）", "Click corner A (wheel switches type)")
                    : area.isReady() ? zhEn("核对 3D 范围，Enter 保存，滚轮可换类型", "Verify box, Enter to save, wheel switches type")
                    : zhEn("左键选对角点 B", "Click opposite corner B");
            case MULTIBLOCK -> mode == Mode.MB_CONTROLLERS
                    ? zhEn("左键连点多联控制器（如 12 连高炉主机），再滚轮切选仓室", "Click controller(s), then scroll to pick ports")
                    : zhEn("左键连点固体总线/流体仓（自动归属共墙主机，全绿后 Enter）", "Click buses/hatches (auto-matched; Enter when all green)");
        };
    }

    public String summaryLine() {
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
                String a = area.getCornerA() == null ? "—" : area.getCornerA().toString();
                String b = area.getCornerB() == null ? "—" : area.getCornerB().toString();
                String sz = area.isReady() ? "   " + area.getWidth() + "×" + area.getHeight() + "×" + area.getDepth() : "";
                yield "A " + a + "   B " + b + sz;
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
