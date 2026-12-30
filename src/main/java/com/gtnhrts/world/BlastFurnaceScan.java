package com.gtnhrts.world;

import com.gtnhrts.world.MultiblockBinding.Kind;
import com.gtnhrts.world.MultiblockBinding.Port;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 对照 GT5U 的 main 结构逐格读取。世界坐标由 StructureLib 转换，扫描本身不访问游戏。 */
public final class BlastFurnaceScan {
    public enum Issue {
        NONE, UNFORMED, OUT_OF_RANGE, UNLOADED, UNSYNCED, FACING, CASING, MUFFLER, INTERIOR,
        COIL_MISSING, COIL_UNKNOWN, COIL_MIXED, POWER, MAINTENANCE, INPUT, OUTPUT, BINDING, PORT_RESERVED
    }

    public record Report(Issue issue, BlockPos3 at, Boolean formed, String coil, int coilTier, int baseHeat,
                         long voltage, boolean measured, Map<BlockPos3, Port> ports) {
        public Report { ports = Map.copyOf(ports); }
        public boolean blocked() { return issue != Issue.NONE; }

        public String description() {
            String message = switch (issue) {
                case NONE -> Boolean.TRUE.equals(formed) ? zhEn("已成型", "Formed")
                        : zhEn("炉体完整，成型状态未同步，投料前核对", "Frame complete. Verify controller before loading");
                case UNFORMED -> zhEn("控制器报告未成型，请查看控制器里的结构错误", "Controller reports an incomplete structure");
                case OUT_OF_RANGE -> zhEn("控制器超出工作范围，请靠近后重新识别", "Controller outside work area. Move closer");
                case UNLOADED -> zhEn("炉体所在区块未加载，请靠近后重新识别", "Chunk unloaded. Move closer and retry");
                case UNSYNCED -> zhEn("机器信息未同步，请打开控制器后重新识别", "Machine data pending. Open the controller and retry");
                case FACING -> zhEn("控制器朝向未同步", "Waiting for controller orientation");
                case CASING -> zhEn("请检查耐热机械方块和仓室位置", "Check heat-proof casings and hatch positions");
                case MUFFLER -> zhEn("炉顶中心未找到消声仓", "Missing top-center muffler");
                case INTERIOR -> zhEn("炉膛中间两格需要留空", "Clear both blocks inside the coils");
                case COIL_MISSING -> zhEn("两层共需 16 个线圈", "Both rings need 16 coils in total");
                case COIL_UNKNOWN -> zhEn("线圈等级未知，无法确定炉温", "Unknown coil level and heat");
                case COIL_MIXED -> zhEn("两层线圈等级不一致", "Coil levels differ");
                case POWER -> zhEn("未读到底层能源仓的供电等级", "No readable energy input in the base");
                case MAINTENANCE -> zhEn("底层未找到维护仓", "Missing maintenance hatch in the base");
                case INPUT -> zhEn("缺少可操作的输入总线或输入仓，不能直接向 ME 仓投料", "No usable input bus or hatch");
                case OUTPUT -> zhEn("缺少可操作的输出总线或输出仓，不能直接从 ME 仓取料", "No usable output bus or hatch");
                case BINDING -> zhEn("手动指定的仓室已失效，请重新选择或恢复自动识别", "Invalid port binding. Reselect ports or restore automatic detection");
                case PORT_RESERVED -> zhEn("仓室已指定给其他控制器，请核对共用仓室", "Port assigned to another controller. Check shared ports");
            };
            if (Boolean.FALSE.equals(formed) && issue != Issue.UNFORMED)
                message = zhEn("控制器报告未成型 · ", "Controller reports incomplete structure · ") + message;
            return at == null ? message : message + " " + at;
        }
    }

    interface Layout {
        BlockPos3 at(int side, int up, int depth);

        default int[] bounds() {
            var a = at(-1, 0, 0);
            var b = at(1, 3, 2);
            return new int[]{Math.min(a.x, b.x), Math.max(a.x, b.x), Math.min(a.y, b.y), Math.max(a.y, b.y),
                    Math.min(a.z, b.z), Math.max(a.z, b.z)};
        }
    }

    enum Type { UNLOADED, UNSYNCED, INVALID, AIR, CASING, COIL, ENERGY, MAINTENANCE, MUFFLER, PORT, REMOTE_OUTPUT, REMOTE_BASE }
    record Part(Type type, Port port, String coil, int tier, int heat, long voltage, long amps) {
        Part(Type type) { this(type, null, "", -1, 0, 0, 0); }
        static Part port(Port port) { return new Part(Type.PORT, port, "", -1, 0, 0, 0); }
        static Part energy(long volts, long amps) { return new Part(Type.ENERGY, null, "", -1, 0, volts, amps); }
        static Part coil(String name, int tier, int heat) { return new Part(Type.COIL, null, name, tier, heat, 0, 0); }
    }

    private final Map<BlockPos3, Port> ports = new LinkedHashMap<>();
    private final MultiblockPower power = new MultiblockPower();
    private Issue issue = Issue.NONE;
    private BlockPos3 problem, maintenance;
    private String coil = "";
    private int coilTier = -1, baseHeat, coilCount;

    private BlastFurnaceScan() {}

    static WorldStation unavailable(WorldStation previous, Issue issue) {
        var report = new Report(issue, previous.pos, null, "", -1, 0, 0, false, Map.of());
        return WorldStation.gtMultiblock(previous.pos, previous.machineId, previous.displayName, 0,
                previous.metaTileId, 0, false, List.of(), List.of(), List.of(), List.of(), List.of())
                .withBlastReport(report);
    }

    static boolean portPosition(int side, int up, int depth, Kind kind) {
        if (Math.abs(side) > 1 || depth < 0 || depth > 2) return false;
        if (up == 0) return side != 0 || depth != 0;
        return up == 3 && kind == Kind.FLUID_OUT && (side != 0 || depth != 1);
    }

    static BlastFurnaceScan read(Layout layout, Function<BlockPos3, Part> reader) {
        var scan = new BlastFurnaceScan();
        if (layout == null) {
            scan.fail(Issue.FACING, null);
            return scan;
        }
        for (int up = 0; up <= 3; up++) for (int depth = 0; depth <= 2; depth++) {
            for (int side = -1; side <= 1; side++) {
                if (side == 0 && up == 0 && depth == 0) continue;
                BlockPos3 p = layout.at(side, up, depth);
                scan.accept(p, reader.apply(p), up, side == 0 && depth == 1);
            }
        }
        if (scan.power.voltageSum() == 0) scan.fail(Issue.POWER, null);
        if (scan.maintenance == null) scan.fail(Issue.MAINTENANCE, null);
        return scan;
    }

    private void fail(Issue reason, BlockPos3 pos) {
        if (issue == Issue.NONE || reason == Issue.UNLOADED || reason == Issue.UNSYNCED && issue != Issue.UNLOADED) {
            issue = reason;
            problem = pos;
        }
    }

    private void accept(BlockPos3 p, Part part, int up, boolean center) {
        if (part.type == Type.UNLOADED) fail(Issue.UNLOADED, p);
        else if (part.type == Type.UNSYNCED) fail(Issue.UNSYNCED, p);
        else if (up == 1 || up == 2) {
            if (center) {
                if (part.type != Type.AIR) fail(Issue.INTERIOR, p);
            } else if (part.type != Type.COIL) fail(Issue.COIL_MISSING, p);
            else if (part.tier < 0 || part.heat <= 0) fail(Issue.COIL_UNKNOWN, p);
            else if (baseHeat > 0 && (part.heat != baseHeat || part.tier != coilTier)) fail(Issue.COIL_MIXED, p);
            else {
                coilCount++;
                coilTier = part.tier;
                baseHeat = part.heat;
                coil = part.coil;
            }
        } else if (up == 3 && center) {
            if (part.type != Type.MUFFLER) fail(Issue.MUFFLER, p);
        } else if (part.type == Type.PORT && (up == 0 || part.port.kind() == Kind.FLUID_OUT)) {
            ports.put(p, part.port);
        } else if (up == 0 && part.type == Type.ENERGY) {
            if (part.voltage <= 0 || part.amps <= 0) fail(Issue.POWER, p);
            power.add(p, part.voltage, part.amps);
        } else if (up == 0 && part.type == Type.MAINTENANCE) {
            if (maintenance == null) maintenance = p;
        } else if (part.type != Type.CASING && part.type != Type.REMOTE_OUTPUT && !(up == 0 && part.type == Type.REMOTE_BASE)) {
            fail(Issue.CASING, p);
        }
    }

    /** 绑定只能缩小当前物理端口集合。失效的绑定保留供玩家修正，绝不自动改派。 */
    void bind(BlockPos3 controller, int id, StorageAccessConfig rules, List<String> tags) {
        var binding = rules.binding(controller);
        if (binding != null) {
            var mismatch = binding.ports().entrySet().stream()
                    .filter(e -> !e.getValue().equals(ports.get(e.getKey()))).findFirst();
            if (binding.controllerId() != id || mismatch.isPresent()) {
                fail(Issue.BINDING, mismatch.map(Map.Entry::getKey).orElse(controller));
            } else {
                ports.entrySet().removeIf(e -> binding.overrides().contains(e.getValue().kind())
                        && !binding.ports().containsKey(e.getKey()));
                tags.add(MultiblockBinding.TAG + binding.encode());
            }
        }
        if (maintenance != null) tags.add("gt:maint=" + MultiblockBinding.key(maintenance));
        BlockPos3 reserved = null;
        for (var it = ports.keySet().iterator(); it.hasNext();) {
            var pos = it.next();
            if (!rules.ownedByOther(controller, pos)) continue;
            reserved = pos;
            it.remove();
        }
        if (!MultiblockBinding.complete(ports)) {
            if (reserved != null) fail(Issue.PORT_RESERVED, reserved);
            else fail(ports.values().stream().anyMatch(p -> p.kind() == Kind.ITEM_IN || p.kind() == Kind.FLUID_IN)
                    ? Issue.OUTPUT : Issue.INPUT, null);
        }
    }

    List<BlockPos3> positions(Kind kind) {
        return ports.entrySet().stream().filter(e -> e.getValue().kind() == kind).map(Map.Entry::getKey).toList();
    }

    WorldStation station(BlockPos3 pos, String map, String name, int id, Boolean formed, int measured, List<String> tags) {
        boolean unformed = Boolean.FALSE.equals(formed);
        int heat = coilCount == 16 ? baseHeat : 0;
        // 关闭过窗口的客户端可能仍带有旧读数。只有刚核对成型的控制器才能提供实测值。
        if (!Boolean.TRUE.equals(formed)) measured = 0;
        var report = new Report(unformed && issue == Issue.NONE ? Issue.UNFORMED : issue, problem, formed,
                heat == 0 ? "" : coil, heat == 0 ? -1 : coilTier, heat, power.voltageSum(),
                measured > 0 && issue == Issue.NONE, ports);
        return WorldStation.gtMultiblock(pos, map, name, power.voltageSum() > 0 ? power.processingTier() : 0, id,
                report.blocked() ? 0 : power.blastFurnaceHeat(measured, heat), false, power.withSupply(tags),
                positions(Kind.ITEM_IN), positions(Kind.ITEM_OUT), positions(Kind.FLUID_IN), positions(Kind.FLUID_OUT))
                .withBlastReport(report);
    }
}
