package com.gtnhrts.ui.screen;

import com.gtnhrts.building.projection.ProjectionRenderer;
import com.gtnhrts.compat.ServerUtilitiesClaims;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore.Region;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** Display only declared endpoints and observed shared machine ports. No inferred pipe routes. */
final class LineDiagram {
    enum Kind { INPUT, OUTPUT, MACHINE, PIPE, TOOL, WASTE, SHARED, BUFFER }
    record Node(Kind kind, BlockPos3 pos, ItemKey material, String title, String detail) {
        boolean offerLocate(BlockPos3 visibleAnchor) {
            return pos != null && !pos.equals(visibleAnchor) && !WorldStation.isZeroWalkVirtualStorage(pos);
        }
    }
    record Model(List<Node> inputs, Node machine, List<Node> outputs, List<Node> attachments) {}

    static Model describe(ProductionLine line, Function<BlockPos3, WorldStation> lookup) {
        var in = new ArrayList<Node>();
        var out = new ArrayList<Node>();
        var extra = new ArrayList<Node>();
        for (var port : line.inputPorts) in.add(port(port, true, in.size() + 1));
        for (var port : line.outputPorts) out.add(port(port, false, out.size() + 1));
        for (var pos : line.bufferChests) extra.add(new Node(Kind.BUFFER, pos, null,
                zhEn("缓冲箱 #", "Buffer #") + (extra.size() + 1), zhEn("普通任务不取不存", "No public transfers")));
        for (var key : line.setup.supplies()) {
            boolean liquid = key.isFluid();
            var node = new Node(liquid ? Kind.PIPE : Kind.TOOL, null, key, key.displayName,
                    liquid ? zhEn("管道供液", "Piped") : zhEn("留在机器里", "Installed"));
            if (liquid) in.add(node);
            else extra.add(node);
        }
        var waste = line.setup.waste();
        if (waste != null) out.add(new Node(Kind.WASTE, waste.destination(), null,
                waste.trash() ? zhEn("流体垃圾桶", "Fluid trash") : zhEn("废液罐", "Waste tank"),
                String.join("、", waste.fluids().stream().map(item -> item.displayName).toList())));
        var machine = line.machinePos == null ? null : lookup.apply(line.machinePos);
        String title = machine != null ? machine.displayName : line.machinePos != null ? zhEn("机器", "Machine")
                : !line.blackBoxRecipes.isEmpty() ? zhEn("按批加工", "Batch process")
                : !line.passiveOutputs.isEmpty() ? zhEn("持续生产", "Continuous")
                : line.region == null && !line.bufferChests.isEmpty() ? zhEn("缓冲箱保护", "Protected buffers")
                : zhEn("保护区域", "Protected area");
        if (!line.setup.peers().isEmpty()) title += " × " + (1 + line.setup.peers().size());
        if (machine != null) {
            Set<BlockPos3> seen = new LinkedHashSet<>(), shared = new LinkedHashSet<>();
            collect(machine, seen, shared);
            for (var pos : line.setup.peers()) {
                var peer = lookup.apply(pos);
                if (peer == null) continue;
                collect(peer, seen, shared);
            }
            int index = 0;
            for (var pos : shared) extra.add(new Node(Kind.SHARED, pos, null,
                    zhEn("共用仓室", "Shared port"), "#" + (++index)));
        }
        var center = new Node(Kind.MACHINE, line.machinePos, null, title, WorkAreaPage.lineTitle(line));
        return new Model(List.copyOf(in), center, List.copyOf(out), List.copyOf(extra));
    }

    private static void collect(WorldStation station, Set<BlockPos3> seen, Set<BlockPos3> shared) {
        var ports = new LinkedHashSet<BlockPos3>();
        for (var part : List.of(station.inputBuses, station.outputBuses, station.inputHatches, station.outputHatches))
            ports.addAll(part);
        for (var pos : ports) if (!seen.add(pos)) shared.add(pos);
    }

    private static Node port(ProductionLine.PortBinding port, boolean input, int ordinal) {
        String title = port.isAe2() ? zhEn("无线终端", "Wireless")
                : port.tank ? input ? zhEn("进料罐", "Input tank") : zhEn("出料罐", "Output tank")
                : input ? zhEn("进料箱", "Input chest") : zhEn("出料箱", "Output chest");
        // Unnamed bindings persist their coordinates as a fallback label. Keep those only for navigation.
        String detail = port.label.equals(port.pos.toString()) ? "#" + ordinal : port.label;
        if (!port.filterKeys.isEmpty()) detail += zhEn(" · 已选物料 ", " · Filtered ") + port.filterKeys.size();
        return new Node(input ? Kind.INPUT : Kind.OUTPUT, port.pos, null, title, detail);
    }

    static WorldStation displayAt(BlockPos3 pos) {
        if (pos == null) return null;
        var station = StationRegistry.get().discoveredAt(pos);
        return station != null ? station : ServerUtilitiesClaims.lastDeviceAt(pos);
    }

    static String status(ProductionLine line) {
        if (ProductionLineStore.get().pending(line.id)) return zhEn("等待生效", "Pending");
        if (!line.enabled) return zhEn("已暂停", "Paused");
        if (line.machinePos == null && line.outputPorts.isEmpty()) return zhEn("已保护", "Protected");
        if (!StorageAccessConfig.get().isLinePermitted(line)) {
            String claims = ServerUtilitiesClaims.workspaceStatus();
            return claims.isEmpty() ? zhEn("设备不可用", "Unavailable") : claims;
        }
        var active = TaskManager.get().getActiveJob();
        if (active != null) {
            var target = active.getHighlightedTarget();
            if (line.ownsMachine(target) || line.isInputPort(target) || line.isOutputPort(target)) {
                var report = TaskManager.get().taskReport();
                if (report != null && report.alert()) return report.state().label();
            }
            for (var run : active.getRunningRunsSnapshot()) {
                if (run.boundLine == line || run.assignedStation != null && line.ownsMachine(run.assignedStation.pos))
                    return zhEn("使用中", "In use");
            }
        }
        return zhEn("可用", "Available");
    }

    static void locate(String title, BlockPos3 point) {
        if (point == null || WorldStation.isZeroWalkVirtualStorage(point)) return;
        var mc = Minecraft.getMinecraft();
        ProjectionRenderer.locate(mc, "device" + point,
                new Region(title, point.x, point.y, point.z, point.x, point.y, point.z), true);
        if (mc.currentScreen instanceof LiquidCommanderScreen screen) screen.requestAnimatedClose();
    }

    static void build(CommanderWidgets k, CommanderBounds area, ProductionLine line, Consumer<Node> select) {
        var model = describe(line, StationRegistry.get()::discoveredAt);
        int gap = Math.min(45, Math.max(14, area.w() / 16));
        int nodeWidth = Math.max(1, (area.w() - 2 * gap) / 3);
        boolean extras = !model.attachments.isEmpty();
        boolean footer = extras || Math.max(model.inputs.size(), model.outputs.size()) > Math.max(1, area.h() / 66);
        var graph = footer ? area.above(28) : area;
        var left = graph.left(nodeWidth);
        var middle = graph.inset(nodeWidth + gap, 0);
        var right = graph.right(nodeWidth);
        int height = Math.max(38, Math.min(104, graph.h() / 2));
        var center = middle.inset(0, Math.max(0, (graph.h() - height) / 2));
        var incoming = visible(model.inputs, graph);
        var outgoing = visible(model.outputs, graph);
        k.paint(graph, (w, h, over) -> {
            for (int i = 0; i < incoming.size(); i++) {
                var region = slot(left, incoming.size(), i);
                boolean liquid = incoming.get(i).kind == Kind.PIPE;
                connect(nodeWidth, region.cy() - area.y(), middle.x() - area.x(), h / 2, liquid, k.colors);
            }
            for (int i = 0; i < outgoing.size(); i++) {
                var region = slot(right, outgoing.size(), i);
                connect(middle.right() - area.x(), h / 2, w - nodeWidth, region.cy() - area.y(), false, k.colors);
            }
        });
        for (int i = 0; i < incoming.size(); i++) node(k, slot(left, incoming.size(), i), incoming.get(i), select);
        for (int i = 0; i < outgoing.size(); i++) node(k, slot(right, outgoing.size(), i), outgoing.get(i), select);
        node(k, center, model.machine, select);
        if (!footer) return;
        var bar = area.bottom(25);
        if (extras) {
            var first = model.attachments.get(0).kind;
            String title = model.attachments.stream().anyMatch(node -> node.kind != first) ? zhEn("更多", "More")
                    : first == Kind.BUFFER ? zhEn("缓冲箱", "Buffers")
                    : first == Kind.SHARED ? zhEn("共用仓室", "Shared ports") : zhEn("保留物品", "Kept items");
            k.button(bar.inset(nodeWidth + gap, 0), title, Style.TEXT, () -> choose(k, model.attachments, select));
        }
        if (incoming.size() < model.inputs.size()) more(k, bar.left(nodeWidth), model.inputs, select);
        if (outgoing.size() < model.outputs.size()) more(k, bar.right(nodeWidth), model.outputs, select);
    }

    private static void more(CommanderWidgets k, CommanderBounds slot, List<Node> nodes, Consumer<Node> select) {
        k.button(slot, zhEn("全部 ", "All ") + nodes.size(), Style.OUTLINE, () -> choose(k, nodes, select));
    }

    private static void choose(CommanderWidgets k, List<Node> nodes, Consumer<Node> select) {
        var rows = new ArrayList<LiquidWidgets.MenuOption>();
        for (var node : nodes) rows.add(LiquidWidgets.MenuOption.item(node.title + " · " + node.detail, false, () -> select.accept(node)));
        k.ui.openContextMenu("diagram_nodes", k.root.getContext().getAbsMouseX(), k.root.getContext().getAbsMouseY(),
                zhEn("选择设备或物料", "Choose a device or material"), rows);
    }

    private static List<Node> visible(List<Node> nodes, CommanderBounds area) {
        int count = Math.max(1, area.h() / 66);
        return nodes.subList(0, Math.min(count, nodes.size()));
    }

    private static CommanderBounds slot(CommanderBounds column, int count, int index) {
        int h = Math.min(100, column.h() / count);
        int top = column.cy() - count * h / 2 + index * h;
        return new CommanderBounds(column.x(), top + 3, column.w(), Math.max(22, h - 6));
    }

    private static void connect(int left, int y1, int right, int y2, boolean pipe, RtsTheme.Palette p) {
        int bend = (left + right) / 2;
        int ink = pipe ? p.accent : p.muted;
        if (pipe) {
            for (int x = left; x < bend; x += 6) rect(x, y1, Math.min(4, bend - x), 2, 0, ink);
        } else rect(left, y1, bend - left, 2, 0, ink);
        rect(bend - 1, Math.min(y1, y2), 2, Math.abs(y1 - y2) + 2, 0, ink);
        rect(bend, y2, right - bend, 2, 0, ink);
        RecipeTreeCanvas.arrow(right - 5, y2 + 1, 1, ink);
    }

    private static void node(CommanderWidgets k, CommanderBounds b, Node node, Consumer<Node> select) {
        var st = displayAt(node.pos);
        var stack = node.material != null ? ItemKeyAdapter.toStack(node.material) : MachineStatusPage.deviceIcon(st);
        boolean machine = node.kind == Kind.MACHINE;
        var p = k.colors;
        int art = Math.max(12, Math.min(49, Math.min(b.h() - 24, b.w() - 8)));
        var button = k.action(b.w(), b.h(), (w, h, over) -> {
            CommanderWidgets.tileBackground(p, 0, 0, w, h, over, machine);
            if (over) k.ui.hoverItem(node.material, stack);
            if (stack == null && node.material == null && h >= 36)
                RtsIcons.draw(machine ? Icon.LINES : Icon.STORAGE, w / 2d, (h - 18) / 2d, art * .78, p.muted);
            center(node.title, 3, Math.max(0, h - 23), w - 6, 21, 12, p.ink);
            if (over) k.tooltip(node.title + " · " + node.detail);
        }, mouse -> { if (mouse == 0) select.accept(node); });
        if ((stack != null || node.material != null) && b.h() >= 36)
            button.child(display(node.material, stack, art).pos((b.w() - art) / 2, (b.h() - 20 - art) / 2));
        k.root.child(button.pos(b.x(), b.y()));
    }

    private LineDiagram() {}
}
