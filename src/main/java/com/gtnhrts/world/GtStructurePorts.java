package com.gtnhrts.world;

import com.gtnewhorizon.structurelib.alignment.enumerable.ExtendedFacing;
import com.gtnewhorizon.structurelib.structure.StructureDefinition;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEEnhancedMultiBlockBase;
import gregtech.api.metatileentity.implementations.MTEHatchEnergy;
import gregtech.api.metatileentity.implementations.MTEHatchMaintenance;
import gregtech.api.metatileentity.implementations.MTEMultiBlockBase;
import gtPlusPlus.xmod.gregtech.api.metatileentity.implementations.MTEHatchSteamBusInput;
import gtPlusPlus.xmod.gregtech.api.metatileentity.implementations.MTEHatchSteamBusOutput;
import net.minecraft.world.World;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * 把玩家安装的 StructureLib 结构投影到当前控制器。只缓存局部坐标，不缓存世界、朝向、仓室或权限。
 * 客户端不能调用真实控制器的 checkPiece，它会修改仓室列表和成型状态。
 */
final class GtStructurePorts {
    private static final Map<Integer, List<Rule>> RULES = load();
    private static final Map<Integer, Model> MODELS = new HashMap<>();

    static List<Rule> rules(int id, String controller, StructureDefinition<?> definition) {
        return RULES.getOrDefault(id, List.of()).stream().filter(rule -> rule.controller.equals(controller)
                && definition.getShapes().containsKey(rule.piece)
                && definition.getShapes().get(rule.piece).hashCode() == rule.shapeHash).toList();
    }

    private static Map<Integer, List<Rule>> load() {
        var entries = new HashMap<Integer, List<Rule>>();
        var file = GtStructurePorts.class.getResourceAsStream("/assets/gtnhrts/gt/structure-ports.tsv");
        if (file == null) return Map.of();
        try (var reader = new BufferedReader(new InputStreamReader(file, StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                if (line.isBlank() || line.startsWith("#")) continue;
                var rule = Rule.parse(line);
                entries.computeIfAbsent(rule.id, k -> new ArrayList<>()).add(rule);
            }
        } catch (IOException ex) {
            return Map.of();
        }
        return entries;
    }

    record Rule(int id, String controller, String piece, int shapeHash, String variant,
                BlockPos3 origin, BlockPos3 step, int copies, Map<Character, String> roles) {
        static Rule parse(String line) {
            String[] fields = line.split("\t");
            String[] span = fields[5].split(":");
            var symbols = new HashMap<Character, String>();
            for (String mask : fields[6].split(",")) symbols.put(mask.charAt(0), mask.substring(1));
            var step = span.length == 1 ? new BlockPos3(0, 0, 0) : abc(span[1]);
            int copies = span.length == 1 ? 1 : Integer.parseInt(span[2]);
            return new Rule(Integer.parseInt(fields[0]), fields[1], fields[2], Integer.parseInt(fields[3]),
                    fields[4], abc(span[0]), step, copies, Map.copyOf(symbols));
        }
    }

    record Part(Map<BlockPos3, String> slots, List<BlockPos3> air) {
        static Part project(StructureDefinition<?> definition, Rule rule, int index) {
            String shape = definition.getShapes().get(rule.piece);
            if (shape == null || shape.hashCode() != rule.shapeHash) return null;
            var elements = definition.getStructureFor(rule.piece);
            if (elements == null || elements.length != shape.length()) return null;
            var origin = rule.origin.offset(index * rule.step.x, index * rule.step.y, index * rule.step.z);
            var slots = new LinkedHashMap<BlockPos3, String>();
            var air = new ArrayList<BlockPos3>();
            int a = 0, b = 0, c = 0;
            for (int i = 0; i < elements.length; i++) {
                var e = elements[i];
                if (!e.isNavigating()) {
                    char symbol = shape.charAt(i);
                    String mask = rule.roles.get(symbol);
                    if (mask != null || symbol == '-') {
                        var offset = new BlockPos3(a - origin.x, b - origin.y, c - origin.z);
                        if (mask == null) air.add(offset);
                        else if (offset.x != 0 || offset.y != 0 || offset.z != 0) slots.put(offset, mask);
                    }
                }
                a = (e.resetA() ? 0 : a) + e.getStepA();
                b = (e.resetB() ? 0 : b) + e.getStepB();
                c = (e.resetC() ? 0 : c) + e.getStepC();
            }
            return slots.isEmpty() ? null : new Part(slots, air);
        }
    }

    private record Model(List<Part> common, Map<String, List<Part>> alternatives) {
        static final Model NO_PORTS = new Model(List.of(), Map.of());
    }

    private static BlockPos3 abc(String text) {
        var a = text.split(",");
        return new BlockPos3(Integer.parseInt(a[0]), Integer.parseInt(a[1]), Integer.parseInt(a[2]));
    }

    private static synchronized Model model(int id, MTEEnhancedMultiBlockBase<?> m) {
        // 这些控制器有配方表，但没有可按普通仓操作的物流槽。不能从相邻设备补一个进出口。
        if (switch (m.getClass().getSimpleName()) {
            case "MTEWindmill", "MTEQuantumComputer", "MTEBECAssembler" -> true;
            default -> false;
        }) return Model.NO_PORTS;
        var rows = RULES.get(id);
        if (rows == null || !rows.get(0).controller.equals(m.getClass().getSimpleName())) return null;
        Model cached = MODELS.get(id);
        if (cached != null) return cached;
        if (!(m.getStructureDefinition() instanceof StructureDefinition<?> definition)) return null;
        var variants = new LinkedHashMap<String, List<Part>>();
        for (var rule : rows) {
            for (int n = 0; n < rule.copies; n++) {
                var part = Part.project(definition, rule, n);
                if (part == null) break; // 同一机型在其他 GT 版本可能有不同的结构名或符号。
                variants.computeIfAbsent(rule.variant, k -> new ArrayList<>()).add(part);
            }
        }
        if (variants.isEmpty()) return null;
        var common = variants.remove("*");
        var result = new Model(common == null ? List.of() : common, variants);
        MODELS.put(id, result);
        return result;
    }

    private final World world;
    private final BlockPos3 controller;
    private final ExtendedFacing facing;
    private final List<Part> parts;

    static GtStructurePorts at(World world, BlockPos3 controller, IGregTechTileEntity gt, MTEMultiBlockBase multi) {
        if (world == null || !(multi instanceof MTEEnhancedMultiBlockBase<?> m)) return null;
        int id = gt.getMetaTileID();
        var model = model(id, m);
        if (model == null) return null; // 未登记的第三方结构交回兼容路径。
        var facing = m.getExtendedFacing();
        if (facing == null || facing.getDirection() != gt.getFrontFacing()) {
            return new GtStructurePorts(world, controller, facing, List.of());
        }
        var layout = new GtStructurePorts(world, controller, facing, model.common);
        if (model.alternatives.isEmpty() && model.common.size() <= 1) return layout;
        return new GtStructurePorts(world, controller, facing, layout.select(model, id));
    }

    private GtStructurePorts(World world, BlockPos3 controller, ExtendedFacing facing, List<Part> parts) {
        this.world = world;
        this.controller = controller;
        this.facing = facing;
        this.parts = parts;
    }

    private BlockPos3 project(BlockPos3 local) {
        int[] xyz = new int[3];
        facing.getWorldOffset(new int[]{local.x, local.y, local.z}, xyz);
        return controller.offset(xyz[0], xyz[1], xyz[2]);
    }

    // 在新版/旧版、层数、装配线方向之间选择，不把所有可能的尺寸并起来。
    private int occupied(BlockPos3 local) {
        var p = project(local);
        if (!world.blockExists(p.x, p.y, p.z)) return 0;
        return world.isAirBlock(p.x, p.y, p.z) ? -1 : 1;
    }

    private double fit(Part part) {
        int score = 0;
        for (var local : part.slots.keySet()) score += occupied(local);
        for (var local : part.air) score -= occupied(local);
        return (double) score / (part.slots.size() + part.air.size());
    }

    private List<Part> select(Model model, int id) {
        var chosen = new ArrayList<Part>();
        boolean tower = id == 1126 || id == 31021 || id == 31035 || id == 12738;
        for (var part : model.common) {
            if (chosen.isEmpty()) {
                chosen.add(part);
                continue;
            }
            if (tower && fit(part) < 0) break;
            if (id == 32013 && fit(part) < 0) continue; // 中子活化器只有顶盖可接输入仓。
            chosen.add(part);
            if (id == 32013) break;
            if (tower) {
                // GT 用本层中心从空心变成实体标记封顶。旧巨型塔的每节高五格。
                int height = (chosen.size() - 1) * (id == 12738 ? 5 : 1);
                if (occupied(new BlockPos3(0, -height, id == 12738 ? 7 : 1)) > 0) break;
            }
        }
        boolean line = id == 1170 || id == 12735 || id == 13532;
        List<Part> best = List.of();
        double bestFit = Double.NEGATIVE_INFINITY;
        for (var candidate : model.alternatives.values()) {
            double score = 0;
            int count = 0;
            for (var part : candidate) {
                double fit = fit(part);
                if (line && fit < 0) break;
                score += fit;
                count++;
                if (line && hasEndBus(part)) break;
            }
            if (count == 0) continue;
            score /= count;
            if (score > bestFit || score == bestFit && count > best.size()) {
                bestFit = score;
                best = candidate.subList(0, count);
            }
        }
        chosen.addAll(best);
        return chosen;
    }

    private boolean hasEndBus(Part part) {
        for (var e : part.slots.entrySet()) {
            if (!e.getValue().contains("io")) continue;
            var port = GtMachineInspector.portAt(world, project(e.getKey()));
            if (port != null && port.kind() == MultiblockBinding.Kind.ITEM_OUT) return true;
        }
        return false;
    }

    private static MultiblockBinding.Port readPort(IGregTechTileEntity gt, String mask) {
        var port = GtMachineInspector.portOf(gt);
        if (port == null) return null;
        var m = gt.getMetaTileEntity();
        char role = switch (port.kind()) {
            case ITEM_IN -> m instanceof MTEHatchSteamBusInput ? 'I' : 'i';
            case ITEM_OUT -> m instanceof MTEHatchSteamBusOutput ? 'O' : 'o';
            case FLUID_IN -> 'f';
            case FLUID_OUT -> 'g';
        };
        return mask.indexOf(role) >= 0 ? port : null;
    }

    MultiblockBinding.Port port(BlockPos3 p) {
        if (facing == null || p.equals(controller) || !world.blockExists(p.x, p.y, p.z)) return null;
        var tile = world.getTileEntity(p.x, p.y, p.z);
        if (!(tile instanceof IGregTechTileEntity gt) || tile.isInvalid()) return null;
        int[] abc = new int[3];
        facing.getOffsetABC(new int[]{p.x - controller.x, p.y - controller.y, p.z - controller.z}, abc);
        var key = new BlockPos3(abc[0], abc[1], abc[2]);
        for (var part : parts) {
            String roles = part.slots.get(key);
            if (roles == null) continue;
            var port = readPort(gt, roles);
            if (port != null) return port;
        }
        return null;
    }

    BlockPos3 scan(MultiblockPower power, BiConsumer<BlockPos3, MultiblockBinding.Port> found) {
        var access = StorageAccessConfig.get();
        BlockPos3 maintenance = null;
        for (var part : parts) {
            for (var e : part.slots.entrySet()) {
                var p = project(e.getKey());
                if (!world.blockExists(p.x, p.y, p.z) || p.equals(controller)) continue;
                var tile = world.getTileEntity(p.x, p.y, p.z);
                if (!(tile instanceof IGregTechTileEntity gt) || tile.isInvalid()) continue;
                String roles = e.getValue();
                var m = gt.getMetaTileEntity();
                if (m instanceof MTEHatchEnergy hatch && roles.indexOf('e') >= 0) {
                    if (power != null) power.add(p, hatch.maxEUInput(), hatch.maxWorkingAmperesIn());
                } else if (m instanceof MTEHatchMaintenance && roles.indexOf('m') >= 0) {
                    if (maintenance == null) maintenance = p;
                } else {
                    var port = readPort(gt, roles);
                    if (port != null && access.isMachinePartPermitted(p, controller)) found.accept(p, port);
                }
            }
        }
        return maintenance;
    }
}
