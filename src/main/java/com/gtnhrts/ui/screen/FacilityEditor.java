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
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.theme.RtsTheme;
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
    private String world;
    private LiquidWidgets.TextInput name, query, amount;
    private int mx, my;
    private record Row(String title, String detail, Runnable click, Runnable remove) {}
    private final List<Row> rows = new ArrayList<>();
    private String prompt, lastQuery;
    private Consumer<ItemKey> onItem;
    private boolean fluidsOnly, quantity, advanced;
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
        onItem = null;
        recipe = -1;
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
        advanced = draft.circuit >= 0 || draft.wastePos != null || !draft.products.isEmpty() || draft.region != null;
        var primary = draft.machine == null ? null : registry.discoveredAt(draft.machine);
        suggested = primary == null || primary.type != StationType.GT_MULTIBLOCK ? List.of()
                : registry.getStationsOfType(StationType.GT_MULTIBLOCK).stream()
                        .filter(primary::sharesMaterialPortWith)
                        .filter(peer -> store.machineLine(peer.pos) == null).toList();
        ui.setScrollOffset("line_config", 0);
    }

    void openMachine(WorldStation st, ProductionLine previous) {
        start(st.pos, st.displayName + " " + st.pos, previous);
    }

    void open(ProductionLine line) { start(line.machinePos, line.name, line); }

    void startAtOutput(BlockPos3 pos) {
        start(null, zhEn("生产线 ", "Line ") + (store.size() + 1), null);
        if (pos == null) pickPorts(false);
        else {
            var result = addPorts(List.of(pos), false);
            if (!result.ok) { toast.accept(result.message); close(); }
        }
    }

    void startArea() {
        start(null, zhEn("生产区 ", "Area ") + (store.size() + 1), null);
        pickArea();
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
                input ? zhEn("选择进料箱或储罐", "Select inputs") : zhEn("选择出料箱或储罐", "Select outputs"),
                points -> addPorts(points, input)));
    }

    private boolean tank(BlockPos3 pos) {
        return UnifiedStorageBridge.isDisposalTank(Minecraft.getMinecraft().theWorld, pos);
    }

    private boolean usable(BlockPos3 p, boolean fluid, boolean input) {
        var level = Minecraft.getMinecraft().theWorld;
        if (level == null || !level.blockExists(p.x,p.y,p.z) || !rules.isAvailableForPort(p, input)) return false;
        if (fluid) return tank(p);
        if (!input && com.gtnhrts.compat.StorageDrawerBridge.isDrawerTile(level.getTileEntity(p.x,p.y,p.z))) return true;
        var station = registry.inspectMachineIo(level, p);
        return station != null && station.type == StationType.STORAGE;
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

    private void save() {
        rules.ensureLoadedCurrent();
        store.ensureLoadedCurrent();
        if (!rules.worldId().equals(world) || store.getLine(draft.id) != draft.previous) {
            toast.accept(zhEn("世界或产线已变化，请重新打开", "World or line changed. Reopen the editor."));
            return;
        }
        draft.name = name.value.isBlank() ? draft.name : name.value.trim();
        if (store.pending(draft.id)) {
            toast.accept(zhEn("此产线的修改将在本单完成后生效", "A pending edit will apply after this order"));
            return;
        }
        var level = Minecraft.getMinecraft().theWorld;
        if (draft.machine != null) {
            var main = registry.discoveredAt(draft.machine);
            if (main == null || !level.blockExists(draft.machine.x, draft.machine.y, draft.machine.z)
                    || draft.peers.stream().anyMatch(pos -> {
                        var peer = registry.discoveredAt(pos);
                        return peer == null || peer.type != StationType.GT_MULTIBLOCK || !main.machineId.equals(peer.machineId)
                                || !level.blockExists(pos.x,pos.y,pos.z);
                    })) {
                toast.accept(zhEn("控制器或机器不可用，请重新扫描", "Device unavailable. Rescan."));
                return;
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
            ui.openContextMenu("waste_confirm",mx,my, zhEn("销毁这些副产物？", "Void these byproducts?"),List.of(
                    LiquidWidgets.MenuOption.item(zhEn("返回", "Back"),false,() -> {}),
                    new LiquidWidgets.MenuOption(zhEn("确认允许销毁", "Allow disposal"), target, Icon.TRASH, false, true, true,
                            () -> publish(line))));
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
        toast.accept(result.message);
    }

    private void add(String title, String detail, Runnable select, Runnable remove) {
        rows.add(new Row(title, detail, select, remove));
    }

    private void ports(boolean input) {
        var ports = input ? draft.inputs : draft.outputs;
        String label = input ? zhEn("进料", "Input") : zhEn("出料", "Output");
        String auto = input ? zhEn("直接投料", "Direct loading") : zhEn("直接收货", "Direct collection");
        add(label + zhEn(" · 添加设备", " · Add port"), ports.isEmpty() && draft.machine != null ? auto
                : zhEn("选择物品箱或流体储罐", "Select chest or tank"), () -> pickPorts(input), null);
        for (var port : ports) {
            String filter = port.isGeneric() ? (port.tank ? zhEn("流体", "Fluid") : port.itemsOnly ? zhEn("物品", "Items") : zhEn("通用", "Any"))
                    : String.join(", ", port.filterKeys);
            add(port.label + " · " + port.pos, label + " · " + filter,
                    () -> portFilter(ports, port), () -> ports.remove(port));
        }
    }

    private void portFilter(List<PortBinding> ports, PortBinding port) {
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        options.add(LiquidWidgets.MenuOption.item(zhEn("允许全部", "Accept all"), port.isGeneric(),
                () -> changeFilter(ports, port, Set.of())));
        options.add(LiquidWidgets.MenuOption.item(zhEn("添加允许的物料", "Add accepted material"), false,
                () -> choose(zhEn("允许通过的物料", "Allowed material"), port.tank, false, key -> {
                    if (!port.carries(key)) {
                        toast.accept(zhEn("设备类型不匹配，请为流体选择储罐", "Choose a tank for a raw fluid"));
                        return;
                    }
                    var filter = new LinkedHashSet<>(port.filterKeys);
                    filter.add(key.canonicalKey());
                    changeFilter(ports, port, filter);
                })));
        for (var key : port.filterKeys) options.add(LiquidWidgets.MenuOption.item(zhEn("移除 ", "Remove ") + key,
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
        for (var key : keys) add(key.displayName, label, null, () -> keys.remove(key));
    }

    private boolean validWaste(BlockPos3 p, boolean trash) {
        var st = registry.discoveredAt(p);
        return rules.isAvailableForLine(p) && (trash ? st != null && st.type == StationType.FLUID_TRASH : tank(p));
    }

    private void pickWaste() {
        pick.accept(UnifiedBindDraft.select(UnifiedBindDraft.Context.STORAGE, UnifiedBindDraft.Mode.SELECT,
                zhEn("指定废液罐或流体垃圾桶", "Choose a waste tank or trash can"), points -> {
            if (points.size() != 1 || !validWaste(points.get(0), !tank(points.get(0))))
                return UiActionResult.fail(zhEn("选择一个独立储罐或流体垃圾桶", "Select one waste tank or trash can"));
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
                var peer = registry.discoveredAt(pos);
                if (peer == null || peer.type != StationType.GT_MULTIBLOCK || !primary.machineId.equals(peer.machineId)
                        || !rules.isStationPermitted(pos, null)) return UiActionResult.fail(zhEn("控制器不兼容 · ", "Incompatible controller · ") + pos);
            }
            for (var pos : positions) if (!pos.equals(draft.machine) && !draft.peers.contains(pos)) draft.peers.add(pos);
            return UiActionResult.ok(zhEn("已选择同组控制器", "Controllers selected"));
        }));
    }

    private void configure() {
        var mode = draft.mode();
        boolean machine = draft.machine != null;
        if (machine) {
            var st = registry.discoveredAt(draft.machine);
            add(st == null ? draft.machine.toString() : st.displayName, zhEn("使用机器自带配方", "Native recipes"), null, null);
            if (st != null && st.type == StationType.GT_MULTIBLOCK) {
                add(zhEn("检查与修正仓室", "Review ports"), portLabel(draft.machine) + " · " + draft.machine,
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
        }
        ports(true);
        ports(false);
        if (machine) {
            var device = registry.discoveredAt(draft.machine);
            boolean gt = device != null && device.type != StationType.VANILLA_FURNACE;
            if (gt) keys(draft.supplies, zhEn("添加管道供液或常驻物品", "Add piped fluid or resident tool"),
                    zhEn("流体由管道供应，模具和催化剂留在机内", "External supply or preinstalled mold"), false);
            add(advanced ? zhEn("收起更多设置", "Show less") : zhEn("更多设置", "More settings"),
                    gt ? zhEn("电路、废液处理、限定产物与保护范围", "Circuit, waste, products and area")
                            : zhEn("限定产物与保护范围", "Products and area"), () -> advanced = !advanced, null);
            if (!advanced) return;
            if (gt) {
                add(zhEn("编程电路", "Circuit"), draft.circuit < 0 ? zhEn("自动", "Auto") : "#" + draft.circuit,
                        this::chooseCircuit, null);
                add(zhEn("废液处理", "Waste handling"), draft.wastePos == null ? zhEn("默认保留所有副产物", "Keep byproducts")
                        : (draft.trash ? zhEn("销毁 · ", "Void · ") : zhEn("送往 · ", "Send to · ")) + draft.wastePos,
                        this::pickWaste, draft.wastePos == null ? null : () -> { draft.wastePos = null; draft.wasteFluids.clear(); });
                if (draft.wastePos != null) keys(draft.wasteFluids, draft.trash ? zhEn("允许销毁的副产液体", "Allowed to void")
                        : zhEn("允许排放的副产液体", "Waste fluids"), zhEn("仅限本机已确认的剩余副产物", "Only verified surplus from this machine"), true);
            }
            keys(draft.products, zhEn("限定产物", "Limit products"),
                    zhEn("留空时允许所有可用配方", "Empty allows all recipes"), false);
        } else if (mode == ProductionLine.Mode.PASSIVE) {
            keys(draft.products, zhEn("添加持续产物", "Add continuous output"),
                    zhEn("已有库存可直接收取，缺少时等待生产", "Collect existing stock or wait for more"), false);
        } else {
            for (int i = 0; i < draft.recipes.size(); i++) {
                int index = i;
                var current = draft.recipes.get(i);
                add(zhEn("配方 ", "Recipe ") + (i+1), amounts(current.inputs) + " → " + amounts(current.outputs),
                        () -> editRecipe(index), () -> draft.recipes.remove(index));
            }
            add(zhEn("添加一张配方", "Add recipe"), zhEn("指定每批投入和产出", "Specify inputs and outputs per batch"),
                    this::addRecipe, null);
        }
        add(zhEn("保护范围", "Protected area"), draft.region == null ? zhEn("可选，框选后内部设备仅供本产线使用", "Optional. Reserve internal devices")
                : StorageListRow.bounds(draft.region), this::pickArea, draft.region == null ? null : () -> draft.region = null);
    }

    private static String amounts(List<ItemAmount> items) {
        return String.join(" + ", items.stream().map(i -> i.item.displayName + " × " + i.count).toList());
    }

    private void chooseCircuit() {
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        for (int i = -1; i <= 24; i++) {
            int n = i;
            options.add(LiquidWidgets.MenuOption.item(n == -1 ? zhEn("自动", "Auto") : "#" + n,
                    draft.circuit == n, () -> draft.circuit = n));
        }
        ui.openContextMenu("line_circuit", mx, my, zhEn("仅使用匹配的电路", "Match circuit"), options);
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
        String label = input ? zhEn("每批投入", "Input per batch") : zhEn("每批产出", "Output per batch");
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
        if (onItem == null) toast.accept(zhEn("先选择要添加的投入、产物或常驻物料", "Choose a material row first"));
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
            keys.removeIf(k -> k == null || k.isSmelteryFluid() || (fluidsOnly && !k.isFluid())
                    || !q.isBlank() && !(k.displayName + " " + k.registryId).toLowerCase(Locale.ROOT).contains(q));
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

    private Row materialRow(ItemKey key) {
        return new Row(key.displayName, key.isFluid() ? zhEn("流体 · 升", "Fluid · L") : key.canonicalKey(),
                () -> accept(key), null);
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
        else close();
        ui.setScrollOffset("line_config", 0);
        return true;
    }

    void render(int x, int y, int w, int h, int mouseX, int mouseY) {
        this.mx = mouseX;
        this.my = mouseY;
        var font = RtsTrueTypeFont.bold(13);
        var small = RtsTrueTypeFont.regular(11.5f);
        var palette = RtsTheme.resolvedPalette();
        boolean picking = onItem != null;
        rows.clear();
        if (picking) findItems();
        else if (recipe >= 0) { recipeRows(true); recipeRows(false); }
        else configure();
        ui.icon(x,y,32, Icon.CHEVRON_LEFT,"text",zhEn("返回","Back"),mx,my,this::back);
        String title = picking ? prompt : recipe >= 0 ? zhEn("编辑每批物料", "Edit batch")
                : draft.machine != null ? zhEn("机器产线", "Machine")
                : draft.mode() == ProductionLine.Mode.BLACK_BOX ? zhEn("按批加工", "Batch processing")
                : draft.outputs.isEmpty() ? zhEn("保护区域", "Protected area") : zhEn("持续生产", "Continuous output");
        font.draw(font.trim(title, w - 128),x+40,y+7,palette.ink);
        if (!picking) ui.drawButton(null,x+w-84,y,84,32,recipe>=0?zhEn("完成","Done"):zhEn("保存","Save"),
                "primary",mx,my,recipe>=0?this::back:this::save);
        int top = y + 40;
        if (picking) {
            ui.drawTextInputWithIcon(query,x,top,w-(quantity?104:0),32,Icon.SEARCH);
            if (quantity) ui.drawTextInput(null,amount,x+w-96,top,96,32);
            top+=40;
            small.draw(small.trim(quantity ? zhEn("右侧为每批用量。选择下方物料或拖入 NEI，流体按 L 计。", "Enter amount, then choose a material or drop from NEI.")
                    : zhEn("可以从 NEI 拖入，也可以点选背包和仓储样品。", "Drop from NEI or choose a sample below."),w),x,top,palette.muted);
            top+=22;
        } else if (recipe<0) {
            ui.drawTextInput(null,name,x,top,w,32);
            top+=40;
        }
        int count = Math.max(1, (y+h-top)/42);
        int total = picking ? candidates.size() : rows.size();
        int off = ui.registerScrollRegion("line_config", x, top, w, count * 42, total, count);
        for (int i = off; i < total && i < off + count; i++) {
            Row r = picking ? materialRow(candidates.get(i)) : rows.get(i);
            int ry = top+(i-off)*42;
            int right = x+w-10;
            boolean hover = mx>=x && mx<right && my>=ry && my<ry+40;
            ui.drawRow(x,ry,w-8,40,false,hover);
            int end = right - (r.remove == null ? 0 : 34);
            int max = end-x-(r.click == null ? 24 : 48);
            font.draw(font.trim(r.title,max),x+10,ry+3,palette.ink);
            small.draw(small.trim(r.detail,max),x+10,ry+21,palette.muted);
            if (r.click!=null) {
                ui.addHit(x,ry,end-x,40,r.click,null);
                small.draw("›",end-19,ry+12,palette.accent);
            }
            if (r.remove!=null) ui.icon(right-32,ry+4,30,Icon.MINUS,"text",zhEn("移除","Remove"),mx,my,r.remove);
            if (hover && mx<end) ui.deferTooltip(r.title,r.detail,mx,my);
        }
        if (total == 0) small.draw(zhEn("搜索物料或拖入 NEI 样品", "Search or drop from NEI"),x+6,top+12,palette.muted);
        ui.drawThinScrollBar(x+w-5,top,count*42,off,count,total);
    }
}
