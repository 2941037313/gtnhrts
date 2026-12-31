package com.gtnhrts.ui.screen;

import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLine.PortBinding;
import com.gtnhrts.production.lines.ProductionLine.PortRole;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class LineDiagramTest {
    private static final BlockPos3 BASE = new BlockPos3(-8, 67, 32);

    @Test void generatedNamesAndPortLabelsHideAddressesButKeepDistinctNavigationTargets() {
        var shared = List.of(BASE.up(5), BASE.up(6));
        var setup = new ProductionLine.Setup(List.of(), List.of(), -1, null, List.of(BASE.up()));
        var line = new ProductionLine("line", "搅拌机 " + BASE, ProductionLine.Mode.SINGLE_MACHINE_PROXY,
                null, BASE, List.of(PortBinding.generic(BASE.up(2), PortRole.INPUT_PORT),
                PortBinding.generic(BASE.up(3), PortRole.INPUT_PORT)),
                List.of(PortBinding.filtered(BASE.up(4), PortRole.OUTPUT_PORT, Set.of("item"), "成品箱")),
                List.of(), List.of(), true, setup);
        var graph = LineDiagram.describe(line, pos -> WorldStation.gtMultiblock(pos, "mixer", "搅拌机", 3, 1,
                0, false, List.of(), shared, List.of(), List.of(), List.of()));
        assertEquals("搅拌机", graph.machine().detail());
        assertEquals(List.of("#1", "#2"), graph.inputs().stream().map(LineDiagram.Node::detail).toList());
        assertEquals(List.of("#1", "#2"), graph.attachments().stream().map(LineDiagram.Node::detail).toList());
        assertEquals(shared, graph.attachments().stream().map(LineDiagram.Node::pos).toList());
        assertTrue(graph.outputs().get(0).detail().startsWith("成品箱"));
        assertFalse(graph.machine().offerLocate(BASE), "the visible footer already locates the machine");
        assertTrue(graph.machine().offerLocate(null), "a compact layout still needs the node action");
        assertTrue(graph.inputs().get(0).offerLocate(BASE));
    }

    @Test void bufferHasItsOwnLocationWithoutBecomingAnInputOrOutput() {
        var line = new ProductionLine("line", "一号线", ProductionLine.Mode.SINGLE_MACHINE_PROXY,
                null, BASE, List.of(), List.of(PortBinding.generic(BASE.up(), PortRole.OUTPUT_PORT)),
                List.of(), List.of(), true, ProductionLine.Setup.AUTO, List.of(BASE.up(2)));
        var graph = LineDiagram.describe(line, pos -> null);
        assertTrue(graph.inputs().isEmpty());
        assertEquals(List.of(BASE.up()), graph.outputs().stream().map(LineDiagram.Node::pos).toList());
        var buffer = graph.attachments().get(0);
        assertEquals(LineDiagram.Kind.BUFFER, buffer.kind());
        assertEquals(BASE.up(2), buffer.pos());
        assertTrue(buffer.offerLocate(BASE));
    }

    @Test void pauseDoesNotRepeatInTheModeLabelAndWirelessNodesCannotBeLocated() {
        var wireless = List.of(PortBinding.ae2Output());
        var paused = new ProductionLine("line", "一号线", ProductionLine.Mode.SINGLE_MACHINE_PROXY,
                null, BASE, List.of(), wireless, List.of(), List.of(), false);
        var active = ProductionLine.singleMachineProxy("line", "一号线", BASE, List.of(), wireless, null);
        assertEquals(WorkAreaPage.lineMode(active), WorkAreaPage.lineMode(paused));
        var graph = LineDiagram.describe(paused, pos -> null);
        assertEquals("一号线", graph.machine().detail());
        assertEquals("AE2", graph.outputs().get(0).detail());
        assertFalse(graph.outputs().get(0).offerLocate(null));
    }
}
