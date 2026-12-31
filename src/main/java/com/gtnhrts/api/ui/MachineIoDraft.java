package com.gtnhrts.api.ui;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLine.PortBinding;
import com.gtnhrts.production.lines.ProductionLine.PortRole;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 单机外置物品 IO。三个点彼此独立，连接用的管道和漏斗不属于保护区。 */
public final class MachineIoDraft {
    public enum Point {
        MACHINE, INPUT, OUTPUT;

        public String label() {
            return switch (this) {
                case MACHINE -> RtsI18n.zhEn("机器", "Machine");
                case INPUT -> RtsI18n.zhEn("输入箱", "Input");
                case OUTPUT -> RtsI18n.zhEn("输出箱", "Output");
            };
        }
    }

    /** 双箱两半属于同一个端口。保留点击的那一半，方便寻路开箱。 */
    public record Endpoint(BlockPos3 pos, StationType type, BlockPos3 partner) {
        boolean overlaps(Endpoint other) {
            return other != null && (pos.equals(other.pos) || pos.equals(other.partner)
                    || (partner != null && (partner.equals(other.pos) || partner.equals(other.partner))));
        }
    }

    private final Endpoint[] endpoints = new Endpoint[Point.values().length];
    private final List<Point> history = new ArrayList<>();
    private Point next = Point.MACHINE;
    final long revision;

    MachineIoDraft(long revision) {
        this.revision = revision;
    }

    /** 重绑时可只换一个箱子。旧坐标只是预览，保存前仍逐个读取方块。 */
    void preview(ProductionLine line) {
        if (line == null || line.mode != ProductionLine.Mode.SINGLE_MACHINE_PROXY
                || line.machinePos == null || line.inputPorts.isEmpty() || line.outputPorts.isEmpty()
                || line.outputPorts.get(0).isAe2()) return;
        endpoints[Point.MACHINE.ordinal()] = new Endpoint(line.machinePos, null, null);
        endpoints[Point.INPUT.ordinal()] = new Endpoint(line.inputPorts.get(0).pos, StationType.STORAGE, null);
        endpoints[Point.OUTPUT.ordinal()] = new Endpoint(line.outputPorts.get(0).pos, StationType.STORAGE, null);
        next = null;
    }

    public Point next() { return next; }
    public boolean ready() { return next == null; }

    public BlockPos3 pos(Point point) {
        Endpoint hit = endpoints[point.ordinal()];
        return hit == null ? null : hit.pos;
    }

    public void select(Point point) {
        next = Objects.requireNonNull(point);
    }

    public void undo() {
        if (!history.isEmpty()) {
            next = history.remove(history.size() - 1);
            endpoints[next.ordinal()] = null;
        }
    }

    public String prompt() {
        if (ready()) return RtsI18n.zhEn("核对三处位置，Enter 保存", "Check all three points and press Enter");
        return switch (next) {
            case MACHINE -> RtsI18n.zhEn("点机器或多方块控制器", "Pick a machine or multiblock controller");
            case INPUT -> RtsI18n.zhEn("点向机器送料的输入箱", "Pick the chest feeding the machine");
            case OUTPUT -> RtsI18n.zhEn("点最终收货的箱子或漏斗", "Pick the final chest or hopper");
        };
    }

    UiActionResult pick(Endpoint hit, List<ProductionLine> lines, String editingId) {
        if (ready()) return UiActionResult.fail(prompt());
        if (hit == null || hit.pos == null || WorldStation.isZeroWalkVirtualStorage(hit.pos)) {
            return UiActionResult.fail(prompt());
        }
        if (next == Point.MACHINE) {
            if (hit.type != StationType.GT_SINGLEBLOCK && hit.type != StationType.GT_MULTIBLOCK
                    && hit.type != StationType.VANILLA_FURNACE) {
                return UiActionResult.fail(RtsI18n.zhEn("请选择 GT 机器、控制器或普通熔炉", "Pick a GT machine, controller or furnace"));
            }
        } else if (hit.type != StationType.STORAGE) {
            return UiActionResult.fail(RtsI18n.zhEn("请选择物品箱或末端漏斗，跳过中途转运的漏斗", "Pick a chest or a hopper at the end of the route"));
        }
        for (Point point : Point.values()) {
            if (point != next && hit.overlaps(endpoints[point.ordinal()])) {
                return UiActionResult.fail(RtsI18n.zhEn("三个位置须独立，大箱子的两半算同一个箱子",
                        "Use separate blocks. Both halves of a double chest count as one."));
            }
        }
        for (ProductionLine line : lines) {
            if (line.id.equals(editingId)) {
                if (line.isBufferChest(hit.pos) || line.isBufferChest(hit.partner))
                    return UiActionResult.fail(RtsI18n.zhEn("此箱已用作内部缓冲箱", "Chest already used as a buffer"));
                if (usesExtraPort(line.inputPorts, hit) || usesExtraPort(line.outputPorts, hit)) {
                    return UiActionResult.fail(RtsI18n.zhEn("此箱已用作附加端口", "Chest already used by an extra port"));
                }
                continue;
            }
            if (line.conflictsWithBinding(hit.pos, hit.partner, next == Point.OUTPUT)) {
                return UiActionResult.fail(RtsI18n.zhEn("此处已被产线占用 · ", "Already used by ") + line.name);
            }
        }
        endpoints[next.ordinal()] = hit;
        history.remove(next);
        history.add(next);
        next = null;
        for (Point point : Point.values()) {
            if (pos(point) == null) {
                next = point;
                break;
            }
        }
        return UiActionResult.ok(prompt());
    }

    private static boolean usesExtraPort(List<PortBinding> ports, Endpoint hit) {
        for (int i = 1; i < ports.size(); i++) {
            BlockPos3 pos = ports.get(i).pos;
            if (pos.equals(hit.pos) || pos.equals(hit.partner)) return true;
        }
        return false;
    }

    /** 旧记录保留开关、过滤条件、附加端口和玩家原先划定的保护区。 */
    ProductionLine build(String id, String name, ProductionLine previous) {
        if (!ready()) throw new IllegalStateException("Incomplete machine IO");
        if (previous == null) {
            return ProductionLine.singleMachineProxy(id, name, pos(Point.MACHINE),
                    List.of(PortBinding.generic(pos(Point.INPUT), PortRole.INPUT_PORT)),
                    List.of(PortBinding.generic(pos(Point.OUTPUT), PortRole.OUTPUT_PORT)), null);
        }
        // 旧版只框了范围、没有任何端口的空记录不能用。重新点选后只隔离两个箱子。
        boolean emptyLegacy = previous.inputPorts.isEmpty() && previous.outputPorts.isEmpty() && previous.bufferChests.isEmpty();
        return new ProductionLine(previous.id, previous.name, ProductionLine.Mode.SINGLE_MACHINE_PROXY,
                emptyLegacy ? null : previous.region, pos(Point.MACHINE),
                moveFirst(previous.inputPorts, pos(Point.INPUT), PortRole.INPUT_PORT),
                moveFirst(previous.outputPorts, pos(Point.OUTPUT), PortRole.OUTPUT_PORT),
                previous.blackBoxRecipes, previous.passiveOutputs, previous.enabled, previous.setup, previous.bufferChests);
    }

    private static List<PortBinding> moveFirst(List<PortBinding> ports, BlockPos3 pos, PortRole role) {
        if (ports.isEmpty()) return List.of(PortBinding.generic(pos, role));
        PortBinding old = ports.get(0);
        if (old.pos.equals(pos)) return ports;
        List<PortBinding> result = new ArrayList<>(ports);
        String label = old.label.equals(old.pos.toString()) || old.isAe2() ? "" : old.label;
        result.set(0, new PortBinding(pos, role, old.filterKeys, label));
        return result;
    }
}
