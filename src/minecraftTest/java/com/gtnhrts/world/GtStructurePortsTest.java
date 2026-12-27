package com.gtnhrts.world;

import com.gtnewhorizon.structurelib.structure.StructureDefinition;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class GtStructurePortsTest {
    @Test void repeatedPiecesSkipAirGapsAndTheController() {
        var shape = (StructureDefinition<?>) StructureDefinition.builder()
                .addShape("test", new String[][] {{"+++", " + "}, {"-+-", " + "}}).build();
        int hash = shape.getShapes().get("test").hashCode();
        String row = "1\tTestController\ttest\t" + hash + "\t*\t1,0,0:0,2,0:2\t+io";
        var rule = GtStructurePorts.Rule.parse(row);
        assertEquals(2, rule.copies());
        var base = GtStructurePorts.Part.project(shape, rule, 0);
        assertNotNull(base);
        assertEquals(Set.of(new BlockPos3(-1, 0, 0), new BlockPos3(1, 0, 0), new BlockPos3(0, 1, 0),
                new BlockPos3(0, 0, 1), new BlockPos3(0, 1, 1)), base.slots().keySet());
        assertEquals(2, base.air().size());
        var second = GtStructurePorts.Part.project(shape, rule, 1);
        assertEquals("io", second.slots().get(new BlockPos3(0, -2, 0)));
        assertNull(GtStructurePorts.Part.project(shape, GtStructurePorts.Rule.parse(row.replace("" + hash, "0")), 0));
    }

    @Test void shippedLayoutsKeepSupplySteamSeparateAndRecognizeBothGtVersions() throws Exception {
        var stream = getClass().getResourceAsStream("/assets/gtnhrts/gt/structure-ports.tsv");
        assertNotNull(stream);
        List<GtStructurePorts.Rule> rules;
        try (var file = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            rules = file.lines().filter(s -> !s.isBlank() && !s.startsWith("#"))
                    .map(GtStructurePorts.Rule::parse).toList();
        }
        var hammer = rules.stream().filter(r -> r.controller().equals("MTESteamForgeHammer")).findFirst().orElseThrow();
        assertEquals(new BlockPos3(2, 5, 1), hammer.origin());
        assertEquals(Map.of('A', "fIOS"), hammer.roles());
        for (int id : List.of(799, 810, 995, 31050)) {
            assertTrue(rules.stream().filter(r -> r.id() == id).count() >= 2);
        }
        for (var rule : rules) {
            assertTrue(rule.copies() > 0);
            for (var mask : rule.roles().values()) assertTrue(mask.matches("[iofgemIOS]+"), rule::toString);
        }
    }
}
