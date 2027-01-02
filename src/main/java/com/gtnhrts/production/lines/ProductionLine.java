package com.gtnhrts.production.lines;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 支持三种显式端口模式与严格区域锁定（绝不脆弱地自动猜测相邻漏斗/管道）的统一纯客户端产线定义：
 * <ol>
 *   <li>{@link Mode#SINGLE_MACHINE_PROXY}：绑定单台 GT/原版机器 + 显式输入/输出代理端口（1..N 个，或 AE2）。
 *       自动继承该机器的全部原生配方，并在客户端运行 {@link VirtualMachineShadow} 数字孪生模拟器。</li>
 *   <li>{@link Mode#BLACK_BOX}：保护一个 3D 多机器区域（内部 100% 锁定），暴露显式输入/输出端口
 *       （通用或带过滤白名单，支持 AE2），并通过四级自适应收割实现零手动定时器的外边界多输入 -> 多输出配方映射。</li>
 *   <li>{@link Mode#PASSIVE}：保护产线内部区域或独立缓冲箱，指定可收取的物品和流体及其出口，
 *       使规划器直接收割/等待产物，而不再重复规划整条上游合成链。</li>
 * </ol>
 */
public final class ProductionLine {
    public enum Mode {
        SINGLE_MACHINE_PROXY,
        BLACK_BOX,
        PASSIVE
    }

    public enum PortRole {
        INPUT_PORT,
        OUTPUT_PORT
    }

    /** 绑定到 {@link ProductionLine} 的显式白名单 I/O 端口。 */
    public static final class PortBinding {
        public final BlockPos3 pos;
        public final PortRole role;
        /** 空集合表示通用/通配端口（接受任意物品/流体）；非空集合表示仅允许指定规范化键通过的过滤端口。 */
        public final Set<String> filterKeys;
        public final String label;
        /** 只允许和实际独立储罐交互；普通箱子端口依然搬运实体物品。 */
        public final boolean tank;
        /** 旧版箱口允许用装液物品供液。新版机器箱口默认只处理物品，原液走机器流体槽。 */
        public final boolean itemsOnly;

        public PortBinding(BlockPos3 pos, PortRole role, Set<String> filterKeys, String label) {
            this(pos, role, filterKeys, label, false);
        }

        public PortBinding(BlockPos3 pos, PortRole role, Set<String> filterKeys, String label, boolean tank) {
            this(pos, role, filterKeys, label, tank, false);
        }

        public PortBinding(BlockPos3 pos, PortRole role, Set<String> filterKeys, String label, boolean tank, boolean itemsOnly) {
            this.tank = tank;
            this.itemsOnly = !tank && itemsOnly;
            this.pos = Objects.requireNonNull(pos, "pos");
            this.role = Objects.requireNonNull(role, "role");
            this.filterKeys = (filterKeys == null || filterKeys.isEmpty())
                    ? Collections.emptySet()
                    : Collections.unmodifiableSet(new LinkedHashSet<>(filterKeys));
            this.label = (label == null || label.trim().isEmpty())
                    ? (isAe2() ? "AE2" : pos.toString())
                    : label.trim();
        }

        public static PortBinding generic(BlockPos3 pos, PortRole role) {
            return new PortBinding(pos, role, Collections.emptySet(), "");
        }

        public static PortBinding filtered(BlockPos3 pos, PortRole role, Set<String> canonicalKeys, String label) {
            return new PortBinding(pos, role, canonicalKeys, label);
        }

        public static PortBinding ae2Output() {
            return new PortBinding(WorldStation.AE2_WIRELESS_POS, PortRole.OUTPUT_PORT, Collections.emptySet(), "AE2");
        }

        public boolean isAe2() {
            return WorldStation.AE2_WIRELESS_POS.equals(pos);
        }

        public boolean isGeneric() {
            return filterKeys.isEmpty();
        }

        public boolean carries(ItemKey key) {
            return key != null && (key.isFluid() ? !itemsOnly : !tank);
        }

        public boolean accepts(ItemKey key) {
            if (!carries(key)) return false;
            return Filters.accepts(filterKeys, key);
        }

        @Override
        public String toString() {
            return role + "@" + (isAe2() ? "AE2" : pos) + (filterKeys.isEmpty() ? "[ANY]" : filterKeys);
        }
    }

    /** {@link Mode#BLACK_BOX} 黑盒产线的多输入 -> 多输出外边界配方（零手动定时器！）。 */
    public static final class LineRecipe {
        public final String recipeId;
        public final List<RecipeStep.ItemAmount> inputs;
        public final List<RecipeStep.ItemAmount> outputs;

        public LineRecipe(String recipeId, List<RecipeStep.ItemAmount> inputs, List<RecipeStep.ItemAmount> outputs) {
            this.recipeId = (recipeId == null || recipeId.trim().isEmpty()) ? "r0" : recipeId.trim();
            this.inputs = inputs == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(inputs));
            this.outputs = outputs == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(outputs));
        }

        public RecipeStep.ItemAmount getPrimaryOutput() {
            return outputs.isEmpty() ? null : outputs.get(0);
        }
    }

    /** 机器自带配方的局部约束，和箱子、流体仓的物流选择相互独立。 */
    public record Waste(BlockPos3 destination, boolean trash, List<ItemKey> fluids) {
        public Waste {
            Objects.requireNonNull(destination);
            fluids = List.copyOf(fluids);
        }
        public boolean accepts(String name) {
            return name != null && !name.equalsIgnoreCase("water") && !name.equalsIgnoreCase("oil")
                    && fluids.stream().anyMatch(key -> key.isFluid() && name.equalsIgnoreCase(key.getFluidName()));
        }
    }

    /** 规划快照只需知道本机可接收哪些物料。没有该通道时保留直投，通用端口不限制品种。 */
    public record Filters(Set<String> itemsIn, Set<String> fluidsIn, Set<String> itemsOut, Set<String> fluidsOut) {
        static final Filters ANY = new Filters(Set.of(), Set.of(), Set.of(), Set.of());

        public Filters {
            itemsIn = Set.copyOf(itemsIn);
            fluidsIn = Set.copyOf(fluidsIn);
            itemsOut = Set.copyOf(itemsOut);
            fluidsOut = Set.copyOf(fluidsOut);
        }

        private static Set<String> allowed(List<PortBinding> ports, boolean fluid) {
            Set<String> result = new LinkedHashSet<>();
            for (var port : ports) {
                if (fluid ? port.itemsOnly : port.tank) continue;
                if (port.isGeneric()) return Set.of();
                result.addAll(port.filterKeys);
            }
            return result;
        }

        static Filters of(List<PortBinding> inputs, List<PortBinding> outputs) {
            if (inputs.stream().allMatch(PortBinding::isGeneric) && outputs.stream().allMatch(PortBinding::isGeneric))
                return ANY;
            return new Filters(allowed(inputs, false), allowed(inputs, true), allowed(outputs, false), allowed(outputs, true));
        }

        static boolean accepts(Set<String> keys, ItemKey key) {
            return keys.isEmpty() || keys.contains(key.canonicalKey()) || keys.contains(key.registryId + ":*");
        }

        public boolean restrictsInputs() { return !itemsIn.isEmpty() || !fluidsIn.isEmpty(); }
        public boolean acceptsInput(ItemKey key) { return accepts(key.isFluid() ? fluidsIn : itemsIn, key); }
        boolean acceptsOutput(ItemKey key) { return accepts(key.isFluid() ? fluidsOut : itemsOut, key); }
    }

    public record Setup(List<ItemKey> supplies, List<ItemKey> outputs, int circuit, Waste waste,
                        List<BlockPos3> peers, Filters filters) {
        public Setup(List<ItemKey> supplies, List<ItemKey> outputs, int circuit, Waste waste, List<BlockPos3> peers) {
            this(supplies, outputs, circuit, waste, peers, Filters.ANY);
        }
        public Setup(List<ItemKey> supplies, List<ItemKey> outputs, int circuit, Waste waste) {
            this(supplies, outputs, circuit, waste, List.of());
        }
        public Setup(List<ItemKey> supplies, List<ItemKey> outputs, int circuit) {
            this(supplies, outputs, circuit, null);
        }
        public static final Setup AUTO = new Setup(List.of(), List.of(), -1);
        public Setup {
            Objects.requireNonNull(filters);
            peers = List.copyOf(peers);
            supplies = List.copyOf(supplies);
            outputs = List.copyOf(outputs);
            if (circuit < -1 || circuit > 24) throw new IllegalArgumentException("Invalid circuit");
        }

        public boolean allows(RecipeStep step) {
            return (circuit < 0 || circuit == step.requiredCircuit) && filters.acceptsOutput(step.primaryOutput)
                    && (outputs.isEmpty() || outputs.stream().anyMatch(step.primaryOutput::matches));
        }

        public ItemKey provides(com.gtnhrts.production.recipe.IngredientSpec input) {
            if (input.isProgrammedCircuit) return null;
            for (var supplied : supplies) {
                if (supplied.isFluid() != input.nonConsumed && input.accepts(supplied)) return supplied;
            }
            return null;
        }
    }

    public final Setup setup;
    public final String id;
    public final String name;
    public final Mode mode;
    /** 可选的 3D 锁定保护区域（在 BLACK_BOX/PASSIVE 模式下锁定内部所有机器/管道/箱子；在 PROXY 模式下锁定 machinePos）。 */
    public final PassiveBlacklistStore.Region region;
    /** 目标机器坐标（仅在 {@link Mode#SINGLE_MACHINE_PROXY} 模式下非空）。 */
    public final BlockPos3 machinePos;
    public final List<PortBinding> inputPorts;
    public final List<PortBinding> outputPorts;
    /** 产线内部暂存，既不是投料目标也不是收货来源。 */
    public final List<BlockPos3> bufferChests;
    public final List<LineRecipe> blackBoxRecipes;
    public final List<ItemKey> passiveOutputs;
    public final boolean enabled;

    public ProductionLine(String id,
                          String name,
                          Mode mode,
                          PassiveBlacklistStore.Region region,
                          BlockPos3 machinePos,
                          List<PortBinding> inputPorts,
                          List<PortBinding> outputPorts,
                          List<LineRecipe> blackBoxRecipes,
                          List<ItemKey> passiveOutputs,
                          boolean enabled) {
        this(id, name, mode, region, machinePos, inputPorts, outputPorts, blackBoxRecipes, passiveOutputs, enabled, Setup.AUTO);
    }

    public ProductionLine(String id, String name, Mode mode, PassiveBlacklistStore.Region region,
                          BlockPos3 machinePos, List<PortBinding> inputPorts, List<PortBinding> outputPorts,
                          List<LineRecipe> blackBoxRecipes, List<ItemKey> passiveOutputs, boolean enabled, Setup setup) {
        this(id, name, mode, region, machinePos, inputPorts, outputPorts, blackBoxRecipes, passiveOutputs,
                enabled, setup, List.of());
    }

    public ProductionLine(String id, String name, Mode mode, PassiveBlacklistStore.Region region,
                          BlockPos3 machinePos, List<PortBinding> inputPorts, List<PortBinding> outputPorts,
                          List<LineRecipe> blackBoxRecipes, List<ItemKey> passiveOutputs, boolean enabled, Setup setup,
                          List<BlockPos3> bufferChests) {
        Objects.requireNonNull(setup);
        this.id = Objects.requireNonNull(id, "id").trim();
        this.name = (name == null || name.trim().isEmpty()) ? this.id : name.trim();
        this.mode = Objects.requireNonNull(mode, "mode");
        this.region = region;
        this.machinePos = machinePos;
        this.inputPorts = inputPorts == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(inputPorts));
        this.outputPorts = outputPorts == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(outputPorts));
        this.bufferChests = List.copyOf(bufferChests);
        this.blackBoxRecipes = blackBoxRecipes == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(blackBoxRecipes));
        this.passiveOutputs = passiveOutputs == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(passiveOutputs));
        this.enabled = enabled;
        var filters = mode == Mode.SINGLE_MACHINE_PROXY ? Filters.of(this.inputPorts, this.outputPorts) : Filters.ANY;
        this.setup = setup.filters.equals(filters) ? setup
                : new Setup(setup.supplies, setup.outputs, setup.circuit, setup.waste, setup.peers, filters);
    }

    // 仅供当前机器运行使用。它不拥有公共仓储的额外权限，也不写入玩家的产线配置。
    private transient boolean discoveredInput;

    public boolean discoveredInput() { return discoveredInput; }

    public static ProductionLine feeder(BlockPos3 machine, String name, BlockPos3 source, ItemKey material) {
        var port = new PortBinding(source, PortRole.INPUT_PORT, Set.of(material.canonicalKey()),
                material.displayName, material.isFluid(), !material.isFluid());
        var line = singleMachineProxy("feed@" + machine, name, machine, List.of(port), List.of(), null);
        line.discoveredInput = true;
        return line;
    }

    /** 模式 1 工厂方法：单机显式 I/O 代理（继承机器原生配方 + VirtualMachineShadow 数字孪生）。 */
    public static ProductionLine singleMachineProxy(String id, String name, BlockPos3 machinePos,
                                                    List<PortBinding> inputPorts, List<PortBinding> outputPorts,
                                                    PassiveBlacklistStore.Region optionalRegion) {
        Objects.requireNonNull(machinePos, "machinePos");
        return new ProductionLine(id, name, Mode.SINGLE_MACHINE_PROXY, optionalRegion, machinePos,
                inputPorts, outputPorts, Collections.emptyList(), Collections.emptyList(), true);
    }

    /** 模式 2 工厂方法：黑盒多端口产线（3D 区域锁定、多输入 -> 多输出、零手动定时器）。 */
    public static ProductionLine blackBox(String id, String name, PassiveBlacklistStore.Region region,
                                          List<PortBinding> inputPorts, List<PortBinding> outputPorts,
                                          List<LineRecipe> recipes) {
        return new ProductionLine(id, name, Mode.BLACK_BOX, region, null,
                inputPorts, outputPorts, recipes, Collections.emptyList(), true);
    }

    /** 模式 3 工厂方法：被动产线（3D 区域锁定、仅输出白名单、无输入端口）。 */
    public static ProductionLine passive(String id, String name, PassiveBlacklistStore.Region region,
                                         List<PortBinding> outputPorts, List<ItemKey> outputs) {
        return new ProductionLine(id, name, Mode.PASSIVE, region, null,
                Collections.emptyList(), outputPorts, Collections.emptyList(), outputs, true);
    }

    /** ProductionPlanner 为 BLACK_BOX 与 PASSIVE 产线使用的规范化虚拟站点 machineId。 */
    public String virtualStationMachineId() {
        if (mode == Mode.BLACK_BOX) return "gtnhrts:blackbox:" + id;
        if (mode == Mode.PASSIVE) return "gtnhrts:passive:" + id;
        return "gtnhrts:proxy:" + id;
    }

    /** 代表性锚点坐标（用于寻路距离评分与高亮渲染展示）。 */
    public BlockPos3 getAnchorPos() {
        if (machinePos != null) return machinePos;
        for (PortBinding p : inputPorts) {
            if (!p.isAe2()) return p.pos;
        }
        for (PortBinding p : outputPorts) {
            if (!p.isAe2()) return p.pos;
        }
        if (region != null) {
            return new BlockPos3((region.minX + region.maxX) / 2, region.minY, (region.minZ + region.maxZ) / 2);
        }
        if (!bufferChests.isEmpty()) return bufferChests.get(0);
        return new BlockPos3(0, 64, 0);
    }

    public boolean isInsideProtectedRegion(BlockPos3 pos) {
        if (pos == null) return false;
        if (region != null && region.contains(pos)) return true;
        return ownsMachine(pos);
    }

    /** 只修正控制器仓室时继续走普通设备路径，不创建空的代理产线。 */
    public boolean automaticMachine() {
        return machinePos != null && region == null && inputPorts.isEmpty() && outputPorts.isEmpty()
                && bufferChests.isEmpty() && setup.equals(Setup.AUTO);
    }

    public boolean ownsMachine(BlockPos3 pos) {
        return machinePos != null && pos != null && (machinePos.equals(pos) || setup.peers().contains(pos));
    }

    public boolean isWastePort(BlockPos3 pos) {
        return setup.waste != null && setup.waste.destination.equals(pos);
    }

    public boolean isBufferChest(BlockPos3 pos) {
        return pos != null && bufferChests.contains(pos);
    }

    public boolean isInputPort(BlockPos3 pos) {
        if (pos == null) return false;
        for (PortBinding p : inputPorts) {
            if (pos.equals(p.pos)) return true;
        }
        return false;
    }

    public boolean isOutputPort(BlockPos3 pos) {
        if (pos == null) return false;
        for (PortBinding p : outputPorts) {
            if (pos.equals(p.pos)) return true;
        }
        return false;
    }

    /** 仅允许两条单机代理共用实体出料箱。机器、保护区、进料口和其他产线仍独占两半。 */
    public boolean conflictsWithBinding(BlockPos3 pos, BlockPos3 partner, boolean proxyOutput) {
        if (isInsideProtectedRegion(pos) || isInsideProtectedRegion(partner) || isBufferChest(pos) || isBufferChest(partner)
                || isInputPort(pos) || isInputPort(partner) || isWastePort(pos) || isWastePort(partner)) return true;
        for (PortBinding output : outputPorts) {
            if (!output.pos.equals(pos) && !output.pos.equals(partner)) continue;
            if (!proxyOutput || mode != Mode.SINGLE_MACHINE_PROXY || output.tank || output.isAe2()) return true;
        }
        return false;
    }

    /**
     * 铁律 #1：严格位于 BLACK_BOX 或 PASSIVE 保护区域内的任何机器 100% 锁定，禁止公共任务借用。
     * 对于 SINGLE_MACHINE_PROXY，其可选保护区域内的任何其他机器同样被锁定（而 {@code machinePos} 本身仅允许通过绑定的代理端口使用）。
     */
    public boolean blocksPublicMachineAt(BlockPos3 pos) {
        if (pos == null) return false;
        // 单独标在选区外的端口也不能作为普通机器借用。
        if (isInputPort(pos) || isOutputPort(pos) || isWastePort(pos) || isBufferChest(pos)) return true;
        if (mode == Mode.SINGLE_MACHINE_PROXY) {
            if (ownsMachine(pos)) return !enabled; // 暂停仍保留专属机器，不能绕过端口直接投料。
            return region != null && region.contains(pos);
        }
        return isInsideProtectedRegion(pos);
    }

    public boolean blocksPublicStorageFetchAt(BlockPos3 pos) {
        return blocksPublicStorageFetchAt(pos, null);
    }

    public boolean blocksPublicStorageFetchAt(BlockPos3 pos, ItemKey key) {
        return blocksStorage(pos, null, key, false);
    }

    public boolean blocksPublicDepositAt(BlockPos3 pos) {
        return blocksStorage(pos, null, null, true);
    }

    // 大箱两半共用一个库存。进出料箱都可作普通仓库，物料筛选只约束产线投料和收货。
    // 缓冲箱和废液设施专用，不能借另一半绕过。独立流体罐仍沿用原来的规则。
    boolean blocksStorage(BlockPos3 pos, BlockPos3 partner, ItemKey key, boolean deposit) {
        if (pos == null || WorldStation.AE2_WIRELESS_POS.equals(pos)) return false;
        if (isBufferChest(pos) || isBufferChest(partner)
                || isWastePort(pos) || isWastePort(partner) || ownsMachine(pos) || ownsMachine(partner)) return true;
        for (var port : inputPorts) {
            if (port.pos.equals(pos) || port.pos.equals(partner)) return !enabled || port.tank;
        }
        for (var port : outputPorts) {
            if (!port.pos.equals(pos) && !port.pos.equals(partner)) continue;
            if (!enabled) return true;
            if (!port.tank) return false;
            return deposit || mode != Mode.PASSIVE || key != null
                    && (!port.accepts(key) || !passiveOutputs.isEmpty() && !producesPassiveItem(key));
        }
        return isInsideProtectedRegion(pos) || isInsideProtectedRegion(partner);
    }

    public boolean routesInput(ItemKey key) {
        return mode != Mode.SINGLE_MACHINE_PROXY || inputPorts.stream().anyMatch(port -> port.carries(key));
    }

    public boolean routesOutput(ItemKey key) {
        return mode != Mode.SINGLE_MACHINE_PROXY || outputPorts.stream().anyMatch(port -> port.carries(key));
    }

    /** 指定物料的端口优先。相同优先级有多个接收点时允许换口，避免永远等第一只满箱。 */
    public List<PortBinding> inputsFor(ItemKey item) {
        if (item == null) return inputPorts;
        List<PortBinding> best = new ArrayList<>();
        int rank = Integer.MAX_VALUE;
        for (var port : inputPorts) {
            if (!port.accepts(item) || port.isAe2()) continue;
            int priority = (port.tank ? 0 : 2) + (port.isGeneric() ? 1 : 0);
            if (priority > rank) continue;
            if (priority < rank) best.clear();
            rank = priority;
            best.add(port);
        }
        return best;
    }

    public PortBinding findBestInputPortFor(ItemKey item) {
        var options = inputsFor(item);
        return options.isEmpty() ? null : options.get(0);
    }

    /** 返回所有可存放 {@code item} 的合格 OUTPUT_PORT（显式过滤端口排在前面，通用端口排在后面）。 */
    public List<PortBinding> findOutputPortsFor(ItemKey item) {
        List<PortBinding> dedicated = new ArrayList<>();
        List<PortBinding> generic = new ArrayList<>();
        for (PortBinding p : outputPorts) {
            if (item != null && !p.accepts(item)) continue;
            if (item != null && item.isFluid() && p.tank) {
                dedicated.add(p);
                continue;
            }
            if (!p.isGeneric()) {
                if (item == null || p.accepts(item)) dedicated.add(p);
            } else {
                generic.add(p);
            }
        }
        if (!dedicated.isEmpty()) return dedicated;
        return generic;
    }

    public boolean producesPassiveItem(ItemKey key) {
        if (mode != Mode.PASSIVE || key == null) return false;
        for (ItemKey out : passiveOutputs) {
            if (out != null && key.matches(out)) return true;
        }
        return false;
    }

    public ProductionLine withEnabled(boolean newEnabled) {
        return new ProductionLine(id, name, mode, region, machinePos,
                inputPorts, outputPorts, blackBoxRecipes, passiveOutputs, newEnabled, setup, bufferChests);
    }
}
