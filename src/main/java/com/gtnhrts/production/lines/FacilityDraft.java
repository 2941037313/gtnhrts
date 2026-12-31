package com.gtnhrts.production.lines;

import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.production.lines.ProductionLine.LineRecipe;
import com.gtnhrts.production.lines.ProductionLine.Mode;
import com.gtnhrts.production.lines.ProductionLine.PortBinding;
import com.gtnhrts.production.lines.ProductionLine.PortRole;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeStep.ItemAmount;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.MultiblockBinding;
import com.gtnhrts.world.PassiveBlacklistStore.Region;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 编辑期间不发布半条产线。保存时由实际端口、物料与主机推断执行方式。 */
public final class FacilityDraft {
    public final ProductionLine previous;
    public final String id;
    public final BlockPos3 machine;
    public final List<BlockPos3> peers = new ArrayList<>();
    public final Map<BlockPos3, MultiblockBinding.Change> corrections = new LinkedHashMap<>();
    public String name;
    public Region region;
    public final List<PortBinding> inputs = new ArrayList<>(), outputs = new ArrayList<>();
    public final List<BlockPos3> buffers = new ArrayList<>();
    public final List<ItemKey> supplies = new ArrayList<>(), products = new ArrayList<>();
    public final List<LineRecipe> recipes = new ArrayList<>();
    public int circuit = -1;
    public BlockPos3 wastePos;
    public boolean trash;
    public final List<ItemKey> wasteFluids = new ArrayList<>();

    public FacilityDraft(String id, String name, BlockPos3 machine, ProductionLine previous) {
        this.previous = previous;
        this.id = previous != null ? previous.id : id;
        this.name = previous != null ? previous.name : name;
        this.machine = previous != null ? previous.machinePos : machine;
        if (previous == null) return;
        region = previous.region;
        peers.addAll(previous.setup.peers());
        inputs.addAll(previous.inputPorts);
        outputs.addAll(previous.outputPorts);
        buffers.addAll(previous.bufferChests);
        recipes.addAll(previous.blackBoxRecipes);
        products.addAll(this.machine == null ? previous.passiveOutputs : previous.setup.outputs());
        supplies.addAll(previous.setup.supplies());
        circuit = previous.setup.circuit();
        var waste = previous.setup.waste();
        if (waste != null) {
            wastePos = waste.destination();
            trash = waste.trash();
            wasteFluids.addAll(waste.fluids());
        }
    }

    public void correct(BlockPos3 pos, MultiblockBinding original, MultiblockBinding next) {
        var pending = corrections.get(pos);
        var before = pending == null ? original : pending.before();
        if (java.util.Objects.equals(before, next)) corrections.remove(pos);
        else corrections.put(pos, new MultiblockBinding.Change(before, next));
    }

    public Mode mode() {
        if (machine != null) return Mode.SINGLE_MACHINE_PROXY;
        return inputs.isEmpty() && recipes.isEmpty() ? Mode.PASSIVE : Mode.BLACK_BOX;
    }

    public ProductionLine build() {
        return new ProductionLine(id, name, mode(), region, machine, inputs, outputs, recipes,
                mode() == Mode.PASSIVE ? products : List.of(), previous == null || previous.enabled,
                machine == null ? ProductionLine.Setup.AUTO : new ProductionLine.Setup(supplies, products, circuit,
                        wastePos == null ? null : new ProductionLine.Waste(wastePos, trash, wasteFluids), peers), buffers);
    }

    public void addPort(BlockPos3 pos, boolean input, boolean tank, String label) {
        var role = input ? PortRole.INPUT_PORT : PortRole.OUTPUT_PORT;
        var ports = input ? inputs : outputs;
        if (ports.stream().noneMatch(p -> p.pos.equals(pos)))
            ports.add(new PortBinding(pos, role, Set.of(), label, tank, machine != null));
    }

    public static List<ItemAmount> setAmount(List<ItemAmount> items, ItemKey key, int count) {
        List<ItemAmount> result = new ArrayList<>();
        boolean found = false;
        for (var item : items) {
            if (!item.item.equals(key)) result.add(item);
            else if (!found && count > 0) {
                result.add(new ItemAmount(key, count));
                found = true;
            }
        }
        if (count > 0 && !found) result.add(new ItemAmount(key, count));
        return List.copyOf(result);
    }

    /** 核对每个实体和大箱另一半，包括已有的暂停产线。 */
    public UiActionResult validate(List<ProductionLine> others, Function<BlockPos3, BlockPos3> partner,
                                   Predicate<PortBinding> usable) {
        if (id == null || id.isBlank()) return UiActionResult.fail(zhEn("产线编号无效", "Invalid line id"));
        ProductionLine line = build();
        if (machine == null && region == null && outputs.isEmpty() && buffers.isEmpty())
            return UiActionResult.fail(zhEn("请选择出料口、缓冲箱或保护范围", "Choose an output, buffer or area"));
        if (line.automaticMachine() && (previous != null || corrections.isEmpty()))
            return UiActionResult.fail(previous == null
                    ? zhEn("设备已自动使用，无需保存空配置", "No custom logistics to save")
                    : zhEn("如需恢复自动使用，请在产线列表删除配置", "Delete the line to restore automatic use"));
        if (!corrections.keySet().stream().allMatch(line::ownsMachine))
            return UiActionResult.fail(zhEn("仓室修正包含其他控制器", "Unrelated controller in port edits"));
        var placement = checkPlacement(line, previous, others, partner, usable);
        if (!placement.ok) return placement;
        if (mode() == Mode.PASSIVE) {
            if (outputs.isEmpty() != products.isEmpty())
                return UiActionResult.fail(zhEn("请同时指定出口和可收取的产物", "Set both outputs and products"));
            for (var key : products) if (line.findOutputPortsFor(key).isEmpty())
                return UiActionResult.fail(zhEn("没有匹配的出口 · ", "No output for ") + key.displayName);
        } else if (mode() == Mode.BLACK_BOX) {
            if (inputs.isEmpty() || outputs.isEmpty() || recipes.isEmpty())
                return UiActionResult.fail(zhEn("请指定进料口、出料口和每批用量", "Choose both ports and a batch recipe"));
            for (var recipe : recipes) {
                if (recipe.inputs.isEmpty() || recipe.outputs.isEmpty())
                    return UiActionResult.fail(zhEn("每张配方都要有投入和产物", "Each recipe needs inputs and outputs"));
                for (var input : recipe.inputs) if (input.count <= 0 || line.findBestInputPortFor(input.item) == null)
                    return UiActionResult.fail(zhEn("没有匹配的进料口 · ", "No input for ") + input.item.displayName);
                for (var out : recipe.outputs) {
                    if (out.count <= 0 || line.findOutputPortsFor(out.item).isEmpty())
                        return UiActionResult.fail(zhEn("没有匹配的出口 · ", "No output for ") + out.item.displayName);
                    if (recipe.inputs.stream().anyMatch(in -> in.item.matches(out.item)))
                        return UiActionResult.fail(zhEn("同种进出料请填写净消耗或净产量", "Use net amounts for matching inputs and outputs"));
                }
            }
        }
        return UiActionResult.ok("");
    }

    /** 3D 重划和草稿保存共用边界检查。旧接口允许先建空区域，后续再补完配方。 */
    public static UiActionResult checkPlacement(ProductionLine line, ProductionLine previous,
            List<ProductionLine> others, Function<BlockPos3, BlockPos3> partner, Predicate<PortBinding> usable) {
        var machine = line.machinePos;
        var region = line.region;
        var peers = line.setup.peers();
        var wastePos = line.setup.waste() == null ? null : line.setup.waste().destination();
        var used = new LinkedHashSet<BlockPos3>();
        if (machine != null) used.add(machine);
        for (var peer : peers) if (machine == null || !used.add(peer))
            return UiActionResult.fail(zhEn("控制器重复", "Duplicate controller"));
        if (wastePos != null && (!used.add(wastePos) || line.setup.waste().fluids().isEmpty()
                || line.setup.waste().fluids().stream().anyMatch(k -> !k.isFluid() || !line.setup.waste().accepts(k.getFluidName()))))
            return UiActionResult.fail(zhEn("请指定允许处理的副产液体，不可处理水和原油", "Choose specific byproducts other than water or oil"));
        for (var other : others) {
            if (other == previous) continue;
            if (wastePos != null && other.conflictsWithBinding(wastePos,null,false))
                return UiActionResult.fail(zhEn("废液设备已占用 · ", "Waste device already reserved · ") + other.name);
            if (line.id.equals(other.id) || machine != null && other.conflictsWithBinding(machine, null, false)
                    || peers.stream().anyMatch(p -> other.conflictsWithBinding(p,null,false)))
                return UiActionResult.fail(zhEn("设备已属于 ", "Already assigned to ") + other.name);
            if (region != null && (region.contains(other.machinePos) || other.setup.peers().stream().anyMatch(region::contains)
                    || overlaps(region, other.region)
                    || other.setup.waste() != null && region.contains(other.setup.waste().destination())
                    || other.inputPorts.stream().anyMatch(p -> inside(region, p, partner))
                    || other.outputPorts.stream().anyMatch(p -> inside(region, p, partner))
                    || other.bufferChests.stream().anyMatch(p -> region.contains(p) || region.contains(partner.apply(p)))))
                return UiActionResult.fail(zhEn("区域覆盖了另一条产线 · ", "Overlaps another line · ") + other.name);
        }
        for (var buffer : line.bufferChests) {
            var pair = partner.apply(buffer);
            if (WorldStation.isZeroWalkVirtualStorage(buffer) || !used.add(buffer) || pair != null && !used.add(pair))
                return UiActionResult.fail(zhEn("缓冲箱重复或与其他设备重叠 · ", "Duplicate or overlapping buffer · ") + buffer);
            for (var other : others) {
                if (other != previous && other.conflictsWithBinding(buffer, pair, false))
                    return UiActionResult.fail(zhEn("缓冲箱已属于 ", "Buffer already assigned to ") + other.name);
            }
        }
        for (var ports : List.of(line.inputPorts, line.outputPorts)) for (var port : ports) {
            var pos = port.pos;
            if (port.isAe2()) {
                if (ports == line.inputPorts || !used.add(pos))
                    return UiActionResult.fail(zhEn("无线终端只能作为一个出口", "Use wireless only as a single output"));
                continue;
            }
            var pair = partner.apply(pos);
            if (line.isBufferChest(pos) || line.isBufferChest(pair))
                return UiActionResult.fail(zhEn("缓冲箱不能同时用作进出料口 · ", "A buffer cannot be an input or output · ") + pos);
            if (WorldStation.isZeroWalkVirtualStorage(pos) || !used.add(pos) || pair != null && !used.add(pair))
                return UiActionResult.fail(zhEn("同一个设备不能重复使用 · ", "Duplicate device · ") + pos);
            if (!usable.test(port)) return UiActionResult.fail(zhEn("设备不可用或类型已变化 · ", "Unavailable or changed device · ") + pos);
            for (var other : others) {
                if (other == previous) continue;
                boolean share = machine != null && ports == line.outputPorts && !port.tank;
                if (other.conflictsWithBinding(pos, pair, share))
                    return UiActionResult.fail(zhEn("端口属于 ", "Port belongs to ") + other.name);
            }
        }
        return UiActionResult.ok("");
    }

    private static boolean inside(Region region, PortBinding port, Function<BlockPos3, BlockPos3> partner) {
        return !port.isAe2() && (region.contains(port.pos) || region.contains(partner.apply(port.pos)));
    }

    private static boolean overlaps(Region a, Region b) {
        return b != null && b.maxX >= a.minX && b.minX <= a.maxX && b.maxY >= a.minY && b.minY <= a.maxY
                && b.maxZ >= a.minZ && b.minZ <= a.maxZ;
    }
}
