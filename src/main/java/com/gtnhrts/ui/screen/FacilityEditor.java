package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.api.ui.UnifiedBindDraft;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.production.lines.FacilityDraft;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLine.LineRecipe;
import com.gtnhrts.production.lines.ProductionLine.PortBinding;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.RecipeStep.ItemAmount;
import com.gtnhrts.production.recipe.StationDiagnostics;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.MultiblockBinding;
import com.gtnhrts.world.PassiveBlacklistStore.Region;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidRegistry;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** 一份草稿贯穿机器、区域与端口点选。只有保存才会改变生产权限。 */
final class FacilityEditor {
    private final LiquidWidgets ui;
    private final Consumer<String> toast;
    private final Consumer<UnifiedBindDraft> pick;
    private final Consumer<BlockPos3> editPorts;
    private final Runnable saved;
    private final ProductionLineStore store = ProductionLineStore.get();
    private final StorageAccessConfig rules = StorageAccessConfig.get();
    private final StationRegistry registry = StationRegistry.get();
    private FacilityDraft draft;
    private WorldStation selectedMachine;
    private String world;
    private LiquidWidgets.TextInput name, query, amount;
    private int mx, my;
    private record Row(String title, String detail, Runnable click, Runnable remove, Icon icon) {}
    private final List<Row> rows = new ArrayList<>();
    private String prompt, lastQuery;
    private Consumer<ItemKey> onItem;
    private boolean fluidsOnly, quantity;
    private int section;
    private List<ItemKey> samples = List.of();
    private List<ItemKey> fluidChoices;
    private List<ItemKey> candidates = List.of();
    private int recipe = -1;
    private List<WorldStation> suggested = List.of();

    FacilityEditor(LiquidWidgets ui, Consumer<String> toast, Consumer<UnifiedBindDraft> pick,
                   Consumer<BlockPos3> editPorts, Runnable saved) {
        this.ui = ui;
        this.toast = toast;
        this.pick = pick;
        this.editPorts = editPorts;
        this.saved = saved;
    }

    void registerInputs() {
        name = ui.registerInput("facility_name", "", zhEn("产线名称", "Line name"), 48);
        query = ui.registerInput("facility_search", "", zhEn("搜索物品、流体或拖入 NEI 样品", "Search or drop from NEI"), 64);
        amount = ui.registerInput("facility_amount", "1", zhEn("每批用量", "Amount"), 48);
        amount.imeEnabled = false;
    }

    boolean active() { return draft != null; }

    MultiblockBinding binding(BlockPos3 pos) {
        var change = active() ? draft.corrections.get(pos) : null;
        return change == null ? rules.binding(pos) : change.after();
    }

    void correct(BlockPos3 pos, MultiblockBinding before, MultiblockBinding next) {
        draft.correct(pos, before, next);
    }

    private String portLabel(BlockPos3 pos) {
        var edit = draft.corrections.get(pos);
        String status = binding(pos) == null ? zhEn("自动识别", "Auto")
                : zhEn("已修正", "Adjusted");
        return status + (edit == null ? "" : zhEn(" · 待保存", " · Unsaved"));
    }

    void close() {
        if (active()) ui.setFocusedInputId(null);
        draft = null;
        selectedMachine = null;
        onItem = null;
        recipe = -1;
        section = 0;
        candidates = samples = List.of();
        fluidChoices = null;
        suggested = List.of();
        rows.clear();
    }

    private void start(BlockPos3 machine, String label, ProductionLine previous) {
        close();
        world = rules.worldId();
        draft = new FacilityDraft(store.nextUniqueId("line"), label, machine, previous);
        name.value = draft.name;
        selectedMachine = draft.machine == null ? null : registry.discoveredAt(draft.machine);
        suggested = selectedMachine == null || selectedMachine.type != StationType.GT_MULTIBLOCK ? List.of()
                : registry.getStationsOfType(StationType.GT_MULTIBLOCK).stream()
                        .filter(peer -> selectedMachine.machineId.equals(peer.machineId))
                        .filter(selectedMachine::sharesMaterialPortWith)
                        .filter(peer -> store.machineLine(peer.pos) == null).toList();
        ui.setScrollOffset("line_config", 0);
    }

    void selectMachine() {
        pick.accept(UnifiedBindDraft.machinePicker(this::editPickedMachine));
    }

    private UiActionResult editPickedMachine(BlockPos3 pos) {
        var world = Minecraft.getMinecraft().theWorld;
        var feet = RtsUiApi.world().getPlayerFeet();
        var st = registry.reinspectMachine(world, pos, feet);
        if (st == null) {
            if (world == null || !world.blockExists(pos.x, pos.y, pos.z))
                return UiActionResult.fail(zhEn("区块未加载，请靠近机器重试", "Chunk unloaded. Move closer and retry"));
            var tile = world.getTileEntity(pos.x, pos.y, pos.z);
            if (GtMachineInspector.isPendingMachine(tile)
                    || (tile == null || tile.isInvalid()) && GtMachineInspector.isMachineBlock(world, pos))
                return UiActionResult.fail(zhEn("GT 机型还没同步，请稍后重新点选", "GT machine data pending. Try again shortly"));
            if (GtMachineInspector.portAt(world, pos) != null)
                return UiActionResult.fail(zhEn("选中的是仓室，请点多方块控制器", "This is a port. Select its controller"));
            if (!rules.inMachineRange(pos, feet))
                return UiActionResult.fail(zhEn("超出工作范围，请靠近机器", "Move within the work area"));
            if (GtMachineInspector.isProcessController(tile)) {
                if (Boolean.FALSE.equals(GtMachineInspector.confirmedStructure(world, pos, System.nanoTime() - 5_000_000_000L)))
                    return UiActionResult.fail(zhEn("控制器报告结构未成型", "Controller reports incomplete structure"));
                return UiActionResult.fail(zhEn("未读到配方或可用进出仓。检查仓室，不支持直连时请用「其他设备」",
                        "Check the recipe map and ports. For unsupported controllers use Other machines"));
            }
            return UiActionResult.fail(zhEn("暂不支持直接操作这台设备。请选「其他设备」，指定进出料箱和每批配方",
                    "Direct control unavailable. Use Other machines, select input/output ports and set a batch recipe"));
        }
        var existing = store.machineLineForEditing(pos);
        if (existing != null) {
            if (store.pending(existing.id))
                return UiActionResult.fail(zhEn("这条产线有待生效的修改，请等当前任务结束", "Line changes are pending until the order finishes"));
            open(existing);
        } else {
            String reason = StationDiagnostics.restriction(st, rules, feet);
            if (!reason.isEmpty()) return UiActionResult.fail(reason);
            openMachine(st, null);
        }
        return UiActionResult.ok("");
    }

    void startCustom() {
        start(null, zhEn("自定义产线 ", "Custom line ") + (store.size() + 1), null);
        pickPorts(true);
    }

    void openMachine(WorldStation st, ProductionLine previous) {
        start(st.pos, st.displayName + " " + st.pos, previous);
    }

    void open(ProductionLine line) { start(line.machinePos, line.name, line); }

    void startAtOutput(BlockPos3 pos) {
        start(null, zhEn("产线 ", "Line ") + (store.size() + 1), null);
        if (pos == null) pickPorts(false);
        else {
            var result = addPorts(List.of(pos), false);
            if (!result.ok) { toast.accept(result.message); close(); }
        }
    }

    void startArea() {
        start(null, zhEn("生产区 ", "Area ") + (store.size() + 1), null);
        section = 2;
        pickArea();
    }

    void startBuffers() {
        start(null, zhEn("缓冲区 ", "Buffers ") + (store.size() + 1), null);
        pickBuffers();
    }

    private void pickArea() {
        pick.accept(UnifiedBindDraft.select(UnifiedBindDraft.Context.AREAS, UnifiedBindDraft.Mode.SELECT,
                zhEn("保护产线内部设备", "Protect production area"), points -> {
            var a = points.get(0);
            var b = points.get(1);
            draft.region = new Region(name.value, a.x,a.y,a.z,b.x,b.y,b.z);
            return UiActionResult.ok(zhEn("范围已选，保存后生效", "Area selected. Save to apply."));
        }));
    }

    private void pickPorts(boolean input) {
        pick.accept(UnifiedBindDraft.select(UnifiedBindDraft.Context.STORAGE,
                input ? UnifiedBindDraft.Mode.IO_INPUT : UnifiedBindDraft.Mode.IO_OUTPUT,
                input ? zhEn("选择进料箱或储罐", "Select inputs") : zhEn("选择末端箱子、漏斗或储罐", "Select the final chest, hopper or tank"),
                points -> addPorts(points, input)));
    }

    private boolean tank(BlockPos3 pos) {
        return UnifiedStorageBridge.isDisposalTank(Minecraft.getMinecraft().theWorld, pos);
    }

    private boolean usable(BlockPos3 p, boolean fluid, boolean input) {
        var level = Minecraft.getMinecraft().theWorld;
        if (level == null || !level.blockExists(p.x,p.y,p.z) || !rules.isAvailableForPort(p, input)) return false;
        if (fluid) return tank(p);
        return itemStorage(p, !input);
    }

    private boolean itemStorage(BlockPos3 p, boolean allowDrawer) {
        var level = Minecraft.getMinecraft().theWorld;
        if (allowDrawer && com.gtnhrts.compat.StorageDrawerBridge.isDrawerTile(level.getTileEntity(p.x,p.y,p.z))) return true;
        var station = registry.inspectMachineIo(level, p);
        return station != null && station.type == StationType.STORAGE;
    }

    private void pickBuffers() {
        pick.accept(UnifiedBindDraft.select(UnifiedBindDraft.Context.STORAGE, UnifiedBindDraft.Mode.IO_BUFFER,
                zhEn("选择内部缓冲箱，普通任务不取不存", "Select buffers for internal use only"), points -> {
            var level = Minecraft.getMinecraft().theWorld;
            var selected = new LinkedHashSet<>(draft.buffers);
            for (var pos : points) {
                if (level == null || !level.blockExists(pos.x, pos.y, pos.z) || !rules.isAvailableForLine(pos)
                        || tank(pos) || !itemStorage(pos, true))
                    return UiActionResult.fail(zhEn("请选择工作范围内的物品箱 · ", "Choose an item chest in range · ") + pos);
                var pair = StationRegistry.findPairedDoubleChestPos(level, pos);
                if (selected.contains(pos) || selected.contains(pair)) continue;
                for (var ports : List.of(draft.inputs, draft.outputs)) for (var port : ports)
                    if (port.pos.equals(pos) || port.pos.equals(pair))
                        return UiActionResult.fail(zhEn("请先移除此箱的进出料绑定 · ", "Remove this input/output first · ") + pos);
                selected.add(pos);
            }
            draft.buffers.clear();
            draft.buffers.addAll(selected);
            return UiActionResult.ok(zhEn("已选择缓冲箱，保存后生效", "Buffers selected. Save to apply."));
        }));
    }

    private UiActionResult addPorts(List<BlockPos3> positions, boolean input) {
        for (var p : positions) if (!usable(p, tank(p), input))
            return UiActionResult.fail(zhEn("请选择可用的实体物品箱或独立储罐 · ", "Choose an available chest or tank · ") + p);
        for (var p : positions) {
            WorldStation st = registry.discoveredAt(p);
            draft.addPort(p, input, tank(p), st == null ? p.toString() : st.displayName);
        }
        return UiActionResult.ok(zhEn("已选择设备，保存后生效", "Selected. Save to apply."));
    }

    private boolean canBind(WorldStation station, BlockPos3 feet) {
        // 已有配置可继续编辑和解除占用。新绑定只允许修正仓室，不把修正当成结构或权限证明。
        if (draft.previous != null && draft.previous.ownsMachine(station.pos)) return true;
        var access = rules.stationAccess(station, feet);
        if (access == StorageAccessConfig.Access.ALLOWED) return true;
        if (draft.corrections.containsKey(station.pos)) {
            if (access == StorageAccessConfig.Access.ATTACHMENT) return true;
            if (access == StorageAccessConfig.Access.UNKNOWN && station.blast != null
                    && !Boolean.FALSE.equals(station.blast.formed()) && switch (station.blast.issue()) {
                case BINDING, PORT_RESERVED, INPUT, OUTPUT -> true;
                default -> false;
            }) return true;
        }
        toast.accept(StationDiagnostics.restriction(station, rules, feet) + " · " + station.pos);
        return false;
    }

    private void save() {
        rules.ensureLoadedCurrent();
        store.ensureLoadedCurrent();
        if (!rules.worldId().equals(world) || store.getLine(draft.id) != draft.previous) {
            toast.accept(zhEn("世界或产线已变化，请重新打开", "World or line changed. Reopen the editor."));
            return;
        }
        draft.name = name.value.isBlank() ? draft.name : name.value.trim();
        if (store.pending(draft.id)) {
            toast.accept(zhEn("当前任务结束后更新这条产线", "A pending edit will apply after this order"));
            return;
        }
        var level = Minecraft.getMinecraft().theWorld;
        if (draft.machine != null) {
            var feet = RtsUiApi.world().getPlayerFeet();
            var main = registry.reinspectMachine(level, draft.machine, feet);
            if (main == null || selectedMachine != null && (main.metaTileId != selectedMachine.metaTileId
                    || main.type != selectedMachine.type || !main.machineId.equals(selectedMachine.machineId))) {
                toast.accept(zhEn("设备已更换或未加载，请重新点选", "Device changed or unloaded. Select it again"));
                return;
            }
            if (!canBind(main, feet)) return;
            for (var pos : draft.peers) {
                var peer = registry.reinspectMachine(level, pos, feet);
                if (peer == null || peer.type != StationType.GT_MULTIBLOCK || !main.machineId.equals(peer.machineId)) {
                    toast.accept(zhEn("同组控制器已更换或未加载 · ", "Peer controller changed or unloaded · ") + pos);
                    return;
                }
                if (!canBind(peer, feet)) return;
            }
        }
        var check = draft.validate(store.forEditing(), p -> StationRegistry.findPairedDoubleChestPos(level,p),
                port -> usable(port.pos, port.tank, port.role == ProductionLine.PortRole.INPUT_PORT));
        if (!check.ok) { toast.accept(check.message); return; }
        if (draft.wastePos != null && !validWaste(draft.wastePos,draft.trash)) {
            toast.accept(zhEn("废液设施已变化，请重新选择", "Waste device changed"));
            return;
        }
        var line = draft.build();
        var waste = line.setup.waste();
        if (waste != null && waste.trash() && (draft.previous == null || !waste.equals(draft.previous.setup.waste()))) {
            String target = String.join(", ",waste.fluids().stream().map(k -> k.displayName).toList());
            if (Minecraft.getMinecraft().currentScreen instanceof LiquidCommanderScreen screen)
                screen.confirm(new ActionConfirmation(zhEn("销毁这些副产物？", "Void these byproducts?"),
                        target, zhEn("允许销毁", "Allow disposal"), true, () -> publish(line)));
            return;
        }
        publish(line);
    }

    private void publish(ProductionLine line) {
        rules.ensureLoadedCurrent();
        if (draft == null || !rules.worldId().equals(world) || store.getLine(line.id) != draft.previous) {
            toast.accept(zhEn("产线已变化，请重新检查", "Line changed, review it again"));
            return;
        }
        var result = RtsUiApi.lines().putLine(line, draft.corrections);
        if (!result.ok) { toast.accept(result.message); return; }
        close();
        saved.run();
        toast.accept(zhEn("已保存，下次生产时生效", "Saved. Applies to the next production run."));
    }

    private void add(String title, String detail, Runnable select, Runnable remove) {
        rows.add(new Row(title, detail, select, remove, null));
    }

    private void binding(Icon icon, String label, int count, String detail, Runnable pick) {
        rows.add(new Row(label + (count == 0 ? "" : " × " + count), detail, pick, null, icon));
    }

    private void logistics() {
        boolean machine = draft.machine != null;
        boolean batch = draft.mode() == ProductionLine.Mode.BLACK_BOX;
        binding(Icon.DOWNLOAD, zhEn("进料口", "Input"), draft.inputs.size(),
                machine && draft.inputs.isEmpty() ? zhEn("选填 · 留空直接投进机器", "Optional · Load the machine directly")
                        : batch ? zhEn("按批必填 · 进料箱默认可取可存", "Required for batches · Public chests")
                        : machine ? zhEn("进料箱默认可取可存，储罐供液", "Public chests or input tanks")
                        : zhEn("仅按批加工需要，持续生产可留空", "Only for batch production"), () -> pickPorts(true));
        binding(Icon.SEND, zhEn("出料口", "Output"), draft.outputs.size(),
                machine && draft.outputs.isEmpty() ? zhEn("选填 · 自动从机器或末端容器收货", "Auto · Machine or final container")
                        : zhEn("出料箱默认可取可存，储罐收液", "Public chests or output tanks"), () -> pickPorts(false));
        binding(Icon.LOCK, zhEn("缓冲箱", "Buffer"), draft.buffers.size(),
                zhEn("选填 · 仅内部周转，普通任务不取不存", "Optional · No public transfers"), this::pickBuffers);
        ports(true);
        ports(false);
        for (var pos : draft.buffers) {
            var st = registry.discoveredAt(pos);
            add(zhEn("缓冲箱", "Buffer") + (st == null ? "" : " · " + st.displayName), pos.toString(),
                    () -> highlight(pos, zhEn("缓冲箱", "Buffer")), () -> draft.buffers.remove(pos));
        }
    }

    private void ports(boolean input) {
        var ports = input ? draft.inputs : draft.outputs;
        String label = input ? zhEn("进料", "Input") : zhEn("出料", "Output");
        for (var port : ports) {
            String filter = port.isGeneric() ? (port.tank ? zhEn("流体", "Fluid") : port.itemsOnly ? zhEn("物品", "Items") : zhEn("通用", "Any"))
                    : String.join("、", port.filterKeys.stream().map(this::materialName).toList());
            String name = port.label.equals(port.pos.toString()) ? port.pos.toString() : port.label + " · " + port.pos;
            add(label + " · " + name, filter + (!port.tank && !port.isAe2()
                    ? zhEn(" · 默认可取可存", " · Public by default") : ""),
                    () -> portFilter(ports, port), () -> ports.remove(port));
        }
    }

    private String materialName(String canonical) {
        var key = ItemKey.fromCanonicalKey(canonical);
        if (key == null) return canonical;
        var item = ItemKeyAdapter.toStack(key);
        return item == null ? key.displayName : item.getDisplayName();
    }

    private void portFilter(List<PortBinding> ports, PortBinding port) {
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        options.add(LiquidWidgets.MenuOption.item(zhEn("不限物料", "Accept all"), port.isGeneric(),
                () -> changeFilter(ports, port, Set.of())));
        options.add(LiquidWidgets.MenuOption.item(zhEn("选择物料", "Add accepted material"), false,
                () -> choose(zhEn("选择允许通过的物品或流体", "Allowed material"), port.tank, false, key -> {
                    if (!port.carries(key)) {
                        toast.accept(zhEn("设备类型不匹配，请为流体选择储罐", "Choose a tank for a raw fluid"));
                        return;
                    }
                    var filter = new LinkedHashSet<>(port.filterKeys);
                    filter.add(key.canonicalKey());
                    changeFilter(ports, port, filter);
                })));
        for (var key : port.filterKeys) options.add(LiquidWidgets.MenuOption.item(zhEn("移除 ", "Remove ") + materialName(key),
                false, () -> {
                    var filter = new LinkedHashSet<>(port.filterKeys);
                    filter.remove(key);
                    changeFilter(ports, port, filter);
                }));
        ui.openContextMenu("line_filter", mx, my, port.label, options);
    }

    private void changeFilter(List<PortBinding> ports, PortBinding port, Set<String> keys) {
        int index = ports.indexOf(port);
        if (index >= 0) ports.set(index, new PortBinding(port.pos, port.role, keys, port.label, port.tank, port.itemsOnly));
    }

    private void keys(List<ItemKey> keys, String label, String info, boolean fluid) {
        add(label, info, () -> choose(label, fluid, false, key -> { if (!keys.contains(key)) keys.add(key); }), null);
        for (var key : keys) {
            String kind = keys == draft.supplies ? key.isFluid() ? zhEn("管道供液", "Piped fluid")
                    : zhEn("留在机器里", "Installed") : label;
            add(key.displayName, kind, null, () -> keys.remove(key));
        }
    }

    private boolean validWaste(BlockPos3 p, boolean trash) {
        var st = registry.discoveredAt(p);
        return rules.isAvailableForLine(p) && (trash ? st != null && st.type == StationType.FLUID_TRASH : tank(p));
    }

    private void pickWaste() {
        pick.accept(UnifiedBindDraft.select(UnifiedBindDraft.Context.STORAGE, UnifiedBindDraft.Mode.SELECT,
                zhEn("指定废液罐或流体垃圾桶", "Choose a waste tank or trash can"), points -> {
            if (points.size() != 1 || !validWaste(points.get(0), !tank(points.get(0))))
                return UiActionResult.fail(zhEn("请选择储罐或流体垃圾桶", "Select one waste tank or trash can"));
            draft.wastePos = points.get(0);
            draft.trash = !tank(draft.wastePos);
            draft.wasteFluids.clear();
            return UiActionResult.ok(zhEn("请指定允许处理的副产液体", "Choose allowed byproducts"));
        }));
    }

    private void chooseControllers(WorldStation primary) {
        pick.accept(UnifiedBindDraft.select(UnifiedBindDraft.Context.MACHINES, UnifiedBindDraft.Mode.SELECT,
                zhEn("选择要加入的同类型控制器", "Choose peer controllers"), positions -> {
            for (var pos : positions) {
                var feet = RtsUiApi.world().getPlayerFeet();
                var peer = registry.reinspectMachine(Minecraft.getMinecraft().theWorld, pos, feet);
                if (peer == null || peer.type != StationType.GT_MULTIBLOCK || !primary.machineId.equals(peer.machineId))
                    return UiActionResult.fail(zhEn("控制器不兼容 · ", "Incompatible controller · ") + pos);
                String reason = StationDiagnostics.restriction(peer, rules, feet);
                if (!reason.isEmpty()) return UiActionResult.fail(reason + " · " + pos);
            }
            for (var pos : positions) if (!pos.equals(draft.machine) && !draft.peers.contains(pos)) draft.peers.add(pos);
            return UiActionResult.ok(zhEn("已选择同组控制器", "Controllers selected"));
        }));
    }

    private void configure() {
        var mode = draft.mode();
        boolean machine = draft.machine != null;
        if (section == 0) {
            logistics();
            return;
        }
        if (section == 2) {
            add(zhEn("保护范围", "Protected area"), draft.region == null
                    ? zhEn("选填 · 进料箱和出料箱仍可取存", "Optional · Input and output chests stay public")
                    : StorageListRow.bounds(draft.region), this::pickArea, draft.region == null ? null : () -> draft.region = null);
            if (machine) limits();
            return;
        }
        if (machine) {
            var st = registry.discoveredAt(draft.machine);
            String usage = st == null ? zhEn("未识别，请重新点选", "Not detected. Select again")
                    : switch (st.type) {
                        case VANILLA_FURNACE -> zhEn("原版烧炼配方，需要燃料", "Vanilla smelting with fuel");
                        case GT_MULTIBLOCK -> zhEn("使用控制器配方，按仓室进出料", "Controller recipes through buses and hatches");
                        default -> zhEn("使用 GT 机器配方，直接操作机器槽位", "GT recipes through the machine slots");
                    };
            add(st == null ? draft.machine.toString() : st.displayName, usage, null, null);
            if (st != null && st.blast != null) add(st.blast.description(), StationDiagnostics.furnace(st),
                    () -> editPorts.accept(st.pos), null);
            if (st != null && st.type == StationType.GT_MULTIBLOCK) {
                add(zhEn("检查仓室", "Review ports"), portLabel(draft.machine) + " · " + draft.machine,
                        () -> editPorts.accept(draft.machine), null);
                add(zhEn("添加同组控制器", "Add controllers"), zhEn("共享设置，按实际仓室安排生产", "Share settings, schedule by physical ports"),
                        () -> chooseControllers(st), null);
                var nearby = suggested.stream().filter(peer -> !draft.peers.contains(peer.pos)).toList();
                if (!nearby.isEmpty()) add(zhEn("发现共用仓室的控制器 × ", "Shared ports · ") + nearby.size(),
                        zhEn("点击加入同组", "Click to include"), () -> nearby.forEach(p -> draft.peers.add(p.pos)), null);
            }
            for (var peer : draft.peers) add(zhEn("同组控制器", "Controller") + " · " + peer,
                    portLabel(peer) + zhEn(" · 点击检查仓室", " · Review ports"), () -> editPorts.accept(peer),
                    () -> { draft.peers.remove(peer); draft.corrections.remove(peer); });
            if (st != null && st.type != StationType.VANILLA_FURNACE) {
                add(zhEn("编程电路", "Circuit"), draft.circuit < 0 ? zhEn("自动", "Auto") : "#" + draft.circuit,
                        this::chooseCircuit, null);
                keys(draft.supplies, zhEn("管道供液和保留物品", "Pipes and installed tools"),
                        zhEn("流体由管道供应，模具和催化剂留在机内", "External supply or preinstalled mold"), false);
            }
        } else if (mode == ProductionLine.Mode.PASSIVE) {
            keys(draft.products, zhEn("添加持续产物", "Add continuous output"),
                    zhEn("有库存就取出，没有就等产线生产", "Collect existing stock or wait for more"), false);
        } else {
            for (int i = 0; i < draft.recipes.size(); i++) {
                int index = i;
                var current = draft.recipes.get(i);
                add(zhEn("配方 ", "Recipe ") + (i+1), amounts(current.inputs) + " → " + amounts(current.outputs),
                        () -> editRecipe(index), () -> draft.recipes.remove(index));
            }
            add(zhEn("添加配方", "Add recipe"), zhEn("设置每批用料和产出", "Specify inputs and outputs per batch"),
                    this::addRecipe, null);
        }
    }

    private void limits() {
        var device = registry.discoveredAt(draft.machine);
        if (device != null && device.type != StationType.VANILLA_FURNACE) {
            add(zhEn("废液处理", "Waste handling"), draft.wastePos == null ? zhEn("保留全部副产物", "Keep byproducts")
                    : (draft.trash ? zhEn("销毁 · ", "Void · ") : zhEn("送往 · ", "Send to · ")) + draft.wastePos,
                    this::pickWaste, draft.wastePos == null ? null : () -> { draft.wastePos = null; draft.wasteFluids.clear(); });
            if (draft.wastePos != null) keys(draft.wasteFluids, draft.trash ? zhEn("允许销毁的副产液体", "Allowed to void")
                    : zhEn("允许排放的副产液体", "Waste fluids"), zhEn("只处理这台机器多余的副产物", "Only verified surplus from this machine"), true);
        }
        keys(draft.products, zhEn("指定产物", "Limit products"),
                zhEn("留空时允许所有可用配方", "Empty allows all recipes"), false);
    }

    private static String amounts(List<ItemAmount> items) {
        return String.join(" + ", items.stream().map(i -> i.item.displayName + " " + HomeStatus.count(i.item, i.count)).toList());
    }

    private void chooseCircuit() {
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        for (int i = -1; i <= 24; i++) {
            int n = i;
            options.add(LiquidWidgets.MenuOption.item(n == -1 ? zhEn("自动", "Auto") : "#" + n,
                    draft.circuit == n, () -> draft.circuit = n));
        }
        ui.openContextMenu("line_circuit", mx, my, zhEn("只用指定编号的电路", "Match circuit"), options);
    }

    private void addRecipe() {
        String id = "recipe_" + java.util.UUID.randomUUID();
        List<ItemAmount> outputs = draft.recipes.isEmpty()
                ? draft.products.stream().map(k -> new ItemAmount(k, k.isFluid() ? 1000 : 1)).toList() : List.of();
        draft.recipes.add(new LineRecipe(id, List.of(), outputs));
        editRecipe(draft.recipes.size()-1);
    }

    private void editRecipe(int index) {
        recipe = index;
        ui.setScrollOffset("line_config", 0);
    }

    private void recipeRows(boolean input) {
        var r = draft.recipes.get(recipe);
        String label = input ? zhEn("每批用料", "Input per batch") : zhEn("每批产出", "Output per batch");
        add(label, zhEn("添加物品或流体", "Add item or fluid"), () ->
                choose(label, false, true, key -> setMaterial(input, key, count())), null);
        for (var item : input ? r.inputs : r.outputs) {
            add(item.item.displayName, label + " × " + item.count + (item.item.isFluid() ? " L" : ""),
                    () -> {
                        choose(label, false, true, key -> setMaterial(input, key, count()));
                        amount.value = String.valueOf(item.count);
                        query.value = item.item.displayName;
                        currentItem = item.item;
                    }, () -> setMaterial(input, item.item, 0));
        }
    }

    private void setMaterial(boolean input, ItemKey key, int count) {
        var r = draft.recipes.get(recipe);
        draft.recipes.set(recipe, new LineRecipe(r.recipeId,
                input ? FacilityDraft.setAmount(r.inputs, key, count) : r.inputs,
                input ? r.outputs : FacilityDraft.setAmount(r.outputs, key, count)));
    }

    private ItemKey currentItem;

    private void choose(String title, boolean fluid, boolean withCount, Consumer<ItemKey> callback) {
        prompt = title;
        onItem = callback;
        fluidsOnly = fluid;
        quantity = withCount;
        amount.value = "1";
        query.value = "";
        currentItem = null;
        lastQuery = null;
        ui.setScrollOffset("line_config",0);
        ui.setFocusedInputId(query.id);
    }

    private int count() {
        var result = QuantityExpression.evaluate(amount.value.trim(), 1_000_000_000);
        return result.valid() ? result.amount() : 0;
    }

    private void accept(ItemKey key) {
        if (key == null || key.isSmelteryFluid() || fluidsOnly && !key.isFluid()) {
            toast.accept(zhEn("请选择支持的物品或普通流体", "Choose an item or standard fluid"));
            return;
        }
        if (quantity && count() <= 0) {
            toast.accept(zhEn("每批数量必须是正整数", "Enter a positive batch size"));
            return;
        }
        var callback = onItem;
        onItem = null;
        ui.setFocusedInputId(null);
        callback.accept(key);
        ui.setScrollOffset("line_config",0);
    }

    boolean drop(ItemKey key) {
        if (!active()) return false;
        if (onItem == null) toast.accept(zhEn("先选择要添加的材料、产物或保留物品", "Choose a material row first"));
        else accept(key);
        return true;
    }

    private void findItems() {
        String q = query.value.trim().toLowerCase(Locale.ROOT);
        if (!q.equals(lastQuery)) {
            ui.setScrollOffset("line_config", 0);
            if (lastQuery == null) samples = itemSamples();
            lastQuery = q;
            var keys = new LinkedHashSet<>(samples);
            if (fluidsOnly || !q.isEmpty()) {
                if (fluidChoices == null) {
                    var fluids = new ArrayList<ItemKey>();
                    for (var fluid : FluidRegistry.getRegisteredFluids().values()) {
                        if (fluid == null) continue;
                        var key = ItemKeyAdapter.fromFluid(fluid);
                        if (key != null) fluids.add(key);
                    }
                    fluidChoices = List.copyOf(fluids);
                }
                keys.addAll(fluidChoices);
            }
            var search = com.gtnhrts.api.ui.InventoryQuery.parse(q);
            keys.removeIf(k -> k == null || k.isSmelteryFluid() || (fluidsOnly && !k.isFluid())
                    || !search.acceptsMod(k) || !search.matches(k, false, 1));
            if (!q.isBlank()) for (var match : RtsUiApi.crafting().searchItems(q, 120))
                if (!match.key.isSmelteryFluid() && (!fluidsOnly || match.key.isFluid())) keys.add(match.key);
            candidates = List.copyOf(keys);
        }
    }

    /** 点开物料选择时取一次样品，键入搜索词不重复复制整座仓库。 */
    private List<ItemKey> itemSamples() {
        var keys = new LinkedHashSet<ItemKey>();
        if (currentItem != null) keys.add(currentItem);
        var player = Minecraft.getMinecraft().thePlayer;
        if (player != null) {
            if (player.getCurrentEquippedItem() != null) sample(keys, player.getCurrentEquippedItem());
            for (ItemStack item : player.inventory.mainInventory) if (item != null) sample(keys, item);
        }
        if (!draft.outputs.isEmpty() || !draft.inputs.isEmpty()) {
            var stock = registry.getStorageContentsSnapshot();
            for (var port : draft.outputs) keys.addAll(stock.getOrDefault(port.pos, java.util.Map.of()).keySet());
            for (var port : draft.inputs) keys.addAll(stock.getOrDefault(port.pos, java.util.Map.of()).keySet());
        }
        keys.remove(null);
        return List.copyOf(keys);
    }

    private static void sample(Set<ItemKey> keys, ItemStack item) {
        keys.add(ItemKeyAdapter.fromRecipeOrNeiStack(item));
        var fluid = ItemKeyAdapter.getContainedFluid(item);
        if (fluid != null) keys.add(ItemKeyAdapter.fromFluid(fluid));
    }

    boolean back() {
        if (!active()) return false;
        ui.setFocusedInputId(null);
        if (onItem != null) onItem = null;
        else if (recipe >= 0) recipe = -1;
        else if (!confirmDiscard(null)) close();
        ui.setScrollOffset("line_config", 0);
        return true;
    }

    /** Ordinary page switches retain the draft. Only ask before an action that actually replaces it. */
    boolean confirmDiscard(Runnable after) {
        if (!modified() || !(Minecraft.getMinecraft().currentScreen instanceof LiquidCommanderScreen screen)) return false;
        FacilityDraft expected = draft;
        screen.confirm(new ActionConfirmation(zhEn("放弃产线更改？", "Discard changes to the line?"), name.value,
                zhEn("放弃更改", "Discard changes"), true, () -> {
                    if (draft != expected) return;
                    close();
                    if (after != null) after.run();
                }));
        return true;
    }

    private boolean modified() {
        if (draft == null) return false;
        var original = draft.previous;
        if (original == null || !name.value.equals(original.name) || !draft.corrections.isEmpty()) return true;
        var setup = original.setup;
        var waste = setup.waste();
        return !java.util.Objects.equals(draft.region, original.region) || !draft.peers.equals(setup.peers())
                || !draft.inputs.equals(original.inputPorts) || !draft.outputs.equals(original.outputPorts)
                || !draft.buffers.equals(original.bufferChests)
                || !draft.recipes.equals(original.blackBoxRecipes) || !draft.supplies.equals(setup.supplies())
                || !draft.products.equals(draft.machine == null ? original.passiveOutputs : setup.outputs())
                || draft.circuit != setup.circuit()
                || (waste == null ? draft.wastePos != null : !waste.destination().equals(draft.wastePos)
                        || draft.trash != waste.trash() || !draft.wasteFluids.equals(waste.fluids()));
    }

    private record EditView(FacilityDraft draft, int recipe, int section, Object picker, String query,
                            List<?> inputs, List<?> outputs, List<?> products, List<?> supplies, List<?> peers,
                            List<?> recipes, Object region, int circuit, Object waste, boolean trash, List<?> fluids, Object changes,
            List<?> buffers, boolean pending) {}

    Object prepare(int mouseX, int mouseY) {
        this.mx = mouseX;
        this.my = mouseY;
        if (onItem != null) findItems();
        return new EditView(draft, recipe, section, onItem, onItem != null ? query.value : "",
                List.copyOf(draft.inputs), List.copyOf(draft.outputs), List.copyOf(draft.products),
                List.copyOf(draft.supplies), List.copyOf(draft.peers), List.copyOf(draft.recipes), draft.region,
                draft.circuit, draft.wastePos, draft.trash, List.copyOf(draft.wasteFluids), java.util.Map.copyOf(draft.corrections),
                List.copyOf(draft.buffers), com.gtnhrts.production.execution.TaskManager.get().hasWorkspaceOperations());
    }

    void build(CommanderWidgets k) {
        boolean picking = onItem != null;
        boolean detail = !picking && recipe < 0;
        rows.clear();
        if (!detail && !picking) { recipeRows(true); recipeRows(false); }
        var b = k.body;
        var bar = b.top(34);
        k.icon(bar.left(31), Icon.CHEVRON_LEFT, zhEn("返回", "Back"), this::back);
        if (detail) {
            k.content(bar.after(39).before(105), (x,y,w,h,mouseX,mouseY) -> ui.drawTextInput(null,name,x,y,w,h));
        } else k.title(bar.after(38).before(picking ? 4 : 99),
                picking ? prompt : zhEn("每批用料和产出", "Batch recipe"));
        if (detail) k.paint(bar.right(103).left(6), (w,h,over) -> {
            if (modified()) rect(0,h/2 - 2,5,5,2,k.colors.accent);
        });
        if (!picking) k.button(bar.right(96), detail ? zhEn("保存", "Save") : zhEn("完成", "Done"),
                Style.PRIMARY, detail ? this::save : this::back);
        b = b.below(34 + k.pad);
        if (picking) {
            pickList(k, b);
            return;
        }
        boolean split = b.w() >= 630;
        if (detail && split) {
            int side = Math.min(430, Math.max(298, b.w() * 40 / 100));
            var graph = b.before(side + k.pad);
            k.surface(graph);
            diagram(k, graph.inset(k.pad));
            b = b.right(side);
        }
        if (detail) {
            if (split && section == 3) section = 0;
            String production = draft.machine != null ? zhEn("机器", "Machine")
                    : draft.mode() == ProductionLine.Mode.BLACK_BOX ? zhEn("配方", "Recipes") : zhEn("产物", "Products");
            String ports = zhEn("进出料", "Ports");
            String protection = draft.machine != null ? zhEn("保护与限制", "Limits") : zhEn("保护范围", "Area");
            k.tabs(b.top(29), split ? new String[]{ports, production, protection}
                    : new String[]{ports, production, protection, zhEn("关系图", "Map")}, section, index -> {
                section = index;
                ui.setScrollOffset("line_config", 0);
            });
            b = b.below(35);
            if (section == 3) { diagram(k,b); return; }
            configure();
            String hint = nextBinding();
            if (!hint.isEmpty()) {
                k.paint(b.top(24), (w,h,over) -> text(hint, 6, 0, w - 12, h, 12, k.colors.trmWarn()));
                b = b.below(26);
            }
        }
        if (detail && com.gtnhrts.production.execution.TaskManager.get().hasWorkspaceOperations()) {
            k.paint(b.bottom(28), (w,h,over) -> text(zhEn("当前任务结束后生效", "Changes apply after this order"),
                    2, 0, w - 4, h, 11, k.colors.trmWarn()));
            b = b.above(32);
        }
        var list = b;
        var currentRows = List.copyOf(rows);
        k.list("line_config", list, currentRows.size(), i -> {
            var r = currentRows.get(i);
            int width = list.w() - 9;
            int available = width - (r.remove == null ? 0 : 33);
            var flow = com.cleanroommc.modularui.widgets.layout.Flow.row().size(width, 48);
            flow.child(k.action(available, 48, (w,h,over) -> {
                var p = k.colors;
                if (over && r.click != null) rect(0, 1, w, h - 2, 4, p.hover);
                rect(0,h - 1,w,1,0,p.trmHairline());
                int x = r.icon == null ? 6 : 33;
                int max = w - x - (r.click == null ? 8 : 24);
                if (r.icon != null) com.gtnhrts.ui.glass.RtsIcons.draw(r.icon, 16, h / 2d, 17,
                        r.icon == Icon.LOCK ? p.trmWarn() : r.icon == Icon.SEND ? p.trmOk() : p.accent);
                strong(r.title, x, 2, max, 22, 13, p.ink);
                text(r.detail, x, 23, max, 20, 11, p.muted);
                if (r.click != null) com.gtnhrts.ui.glass.RtsIcons.draw(r.icon == null ? Icon.CHEVRON_RIGHT : Icon.PLUS,
                        w - 12, h / 2d, 13, p.accent);
                if (over) ui.deferTooltip(r.title, r.detail, mx, my);
            }, r.click == null ? null : button -> { if (button == 0) r.click.run(); }));
            if (r.remove != null) flow.child(k.action(33,48,(w,h,over) -> {
                com.gtnhrts.ui.glass.RtsIcons.draw(Icon.MINUS, w / 2d, h / 2d, 14, over ? k.colors.trmDanger() : k.colors.muted);
                if (over) k.tooltip(zhEn("移除 ", "Remove ") + r.title);
            }, button -> { if (button == 0) r.remove.run(); }));
            return flow;
        });
    }

    private String nextBinding() {
        if (draft.machine != null) return "";
        if (draft.mode() == ProductionLine.Mode.BLACK_BOX) {
            if (draft.inputs.isEmpty()) return zhEn("按批加工 · 请添加进料口", "Batch · Add an input");
            if (draft.outputs.isEmpty()) return zhEn("按批加工 · 请添加出料口", "Batch · Add an output");
            if (draft.recipes.isEmpty()) return zhEn("按批加工 · 在「配方」设置每批用量", "Batch · Add a recipe under Recipes");
        } else if (!draft.outputs.isEmpty() && draft.products.isEmpty()) {
            return zhEn("持续生产 · 在「产物」选择收取的物料", "Select materials under Products");
        } else if (draft.outputs.isEmpty() && !draft.products.isEmpty()) {
            return zhEn("持续生产 · 请添加出料口", "Continuous · Add an output");
        }
        return "";
    }

    private void highlight(BlockPos3 point, String title) {
        com.gtnhrts.building.projection.ProjectionRenderer.locate(Minecraft.getMinecraft(),
                "line" + point, new Region(title, point.x,point.y,point.z,point.x,point.y,point.z),true);
        toast.accept(zhEn("已高亮，请在世界中查看", "Highlighted in the world"));
    }

    private void diagram(CommanderWidgets k, CommanderBounds area) {
        k.title(area.top(30), zhEn("产线关系", "Connections"));
        if (area.h() < 102) return;
        LineDiagram.build(k, area.below(34), draft.build(), node -> {
            var options = new ArrayList<LiquidWidgets.MenuOption>();
            options.add(LiquidWidgets.MenuOption.item(node.detail(), false, null));
            if (node.pos() != null && !WorldStation.isZeroWalkVirtualStorage(node.pos())) {
                // Highlighting a draft must not close it or perform a real inventory operation.
                options.add(LiquidWidgets.MenuOption.item(zhEn("高亮位置 ", "Highlight ") + node.pos(),
                        false, () -> highlight(node.pos(), node.title())));
                for (var ports : List.of(draft.inputs,draft.outputs)) for (var port : ports) {
                    if (port.pos.equals(node.pos())) options.add(LiquidWidgets.MenuOption.item(zhEn("筛选物料", "Choose materials"),
                            false, () -> portFilter(ports,port)));
                }
                var station = registry.discoveredAt(node.pos());
                if (node.kind() == LineDiagram.Kind.MACHINE && station != null && station.type == StationType.GT_MULTIBLOCK)
                    options.add(LiquidWidgets.MenuOption.item(zhEn("检查仓室", "Review ports"), false,
                            () -> editPorts.accept(node.pos())));
            }
            ui.openContextMenu("line_node", mx, my, node.title(), options);
        });
    }

    private void pickList(CommanderWidgets k, CommanderBounds area) {
        var field = area.top(32);
        int pad = quantity ? 105 : 0;
        k.content(field.before(pad), (x,y,w,h,mouseX,mouseY) -> ui.drawTextInputWithIcon(query,x,y,w,h,Icon.SEARCH));
        if (quantity) k.content(field.right(98), (x,y,w,h,mouseX,mouseY) -> ui.drawTextInput(null,amount,x,y,w,h));
        k.paint(area.below(34).top(27), (w,h,over) -> text(quantity
                ? zhEn("先填每批数量，再选择物品或流体。也可以从 NEI 拖入。", "Enter amount, then pick or drop a material.")
                : zhEn("选择物品或流体，也可以从 NEI 拖入。", "Pick a material or drop from NEI."),
                0,0,w,h,11,k.colors.muted));
        var choices = candidates;
        k.virtualList("line_config", area.below(65), choices.size(), 40, choices::get, (index,w,h,over) -> {
            var key = choices.get(index);
            var p = k.colors;
            if (over) rect(0,1,w,h-2,4,p.hover);
            strong(key.displayName, 40,1,w-45,20,13,p.ink);
            text(key.isFluid() ? zhEn("流体 · L", "Fluid · L") : zhEn("物品", "Item"),40,20,w-45,18,11,p.muted);
        }, (index, mouse) -> { if (mouse == 0 && onItem != null && candidates == choices) accept(choices.get(index)); });
    }
}
