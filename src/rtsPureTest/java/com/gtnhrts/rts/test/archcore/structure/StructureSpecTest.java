package com.gtnhrts.rts.test.archcore.structure;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.archcore.structure.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class StructureSpecTest {
    static final String CONTROLLER_BLOCK = "test:controller";
    static final String CASING_BLOCK = "test:casing";
    static final String ALT_BLOCK = "test:alternate_casing";
    static final String HATCH_BLOCK = "test:hatch";

    static StructureTemplate mini() {
        TreeMap<GridPos, StructurePart> parts = new TreeMap<>(StructureTemplate.GRID_ORDER);
        parts.put(new GridPos(0, 0, 0), new StructurePart(StructureRole.CONTROLLER, true, Set.of(CONTROLLER_BLOCK)));
        parts.put(new GridPos(1, 0, 0), new StructurePart(StructureRole.CASING, true, Set.of(CASING_BLOCK, ALT_BLOCK)));
        parts.put(new GridPos(2, 0, 0), new StructurePart(StructureRole.HATCH, false, Set.of(HATCH_BLOCK)));
        StructureSpec spec = new StructureSpec("test.mini", "Mini", new GridPos(3, 1, 1), parts,
                Optional.of(new GridPos(0, 0, 0)), new Pivot(new GridPos(0, 0, 0)), false, Set.of("gregtech"));
        StructurePose pose = new StructurePose(new GridPos(0, 0, 0), new Pivot(new GridPos(0, 0, 0)),
                new GridPos(0, 0, 0), new GridPos(3, 1, 1), Face.SOUTH, Face.UP, true, false);
        return StructureTemplate.fixed("test.mini", StructureFamily.GT, "Mini", spec, pose);
    }
    static ControllerFacts controller(TriState formed, ControllerErrorKind error, boolean readable, boolean supported, TriState maintenance) {
        return new ControllerFacts("test.machine", readable, supported, formed, error, error == ControllerErrorKind.NONE ? "" : error.name(),
                maintenance, 42L, 7L);
    }
    static TreeMap<GridPos, StructurePart> sortedParts(Map<GridPos, StructurePart> source) {
        TreeMap<GridPos, StructurePart> sorted = new TreeMap<>(StructureTemplate.GRID_ORDER);
        sorted.putAll(source);
        return sorted;
    }
    static FormationEvidence evidence(StructureTemplate template, boolean chunksLoaded,
            Map<GridPos, CellObservation> observations, boolean orientationValid, ControllerFacts controller) {
        TreeMap<GridPos, FormationEvidence.ObservedCell> cells = new TreeMap<>(StructureTemplate.GRID_ORDER);
        for (Map.Entry<GridPos, CellObservation> e : observations.entrySet()) {
            GridPos local = e.getKey();
            cells.put(local, new FormationEvidence.ObservedCell(e.getValue(),
                    new GridPos(100 + local.x(), 64 + local.y(), 200 + local.z())));
        }
        return new FormationEvidence(template.templateId(), chunksLoaded, cells, controller, orientationValid,
                List.of(), new GridPos(100, 64, 200), 7L, 42L);
    }
    static Map<GridPos, CellObservation> allMatch(StructureTemplate t) {
        Map<GridPos, CellObservation> map = new LinkedHashMap<>();
        for (GridPos p : t.spec().parts().keySet()) map.put(p, CellObservation.MATCH);
        return map;
    }

    @Test
    void builtinRegistryContainsSixTemplatesAndEbfTranslatesTo34CellZeroBasedSpec() {
        StructureTemplateRegistry registry = StructureTemplateRegistry.builtin();
        assertEquals(6, registry.all().size());
        assertTrue(registry.rejections().isEmpty());
        assertEquals(2, registry.byFamily(StructureFamily.GT).size());
        assertEquals(3, registry.byFamily(StructureFamily.RAILCRAFT).size());
        assertEquals(1, registry.byFamily(StructureFamily.TINKERS).size());
        StructureTemplate ebf = registry.byId(BuiltinTemplates.GT_EBF).orElseThrow();
        assertTrue(ebf.validate().valid(), () -> "EBF validation codes " + ebf.validate());
        assertEquals(new GridPos(3, 4, 3), ebf.spec().size());
        assertEquals(new GridPos(-1, 0, 0), ebf.pose().boundsMin());
        assertEquals(new GridPos(0, 0, 0), ebf.spec().controllerCell().orElseThrow());
        StructureSpec zero = ebf.toSpec();
        assertEquals(34, zero.parts().size());
        assertEquals(new GridPos(3, 4, 3), zero.size());
        assertEquals(new GridPos(1, 0, 0), zero.controllerCell().orElseThrow());
        assertEquals(new GridPos(1, 0, 0), zero.pivot().local());
        for (GridPos p : zero.parts().keySet()) {
            assertTrue(p.x() >= 0 && p.x() < 3 && p.y() >= 0 && p.y() < 4 && p.z() >= 0 && p.z() < 3, "out of 0-based bounds: " + p);
        }
        int controllerCount = 0, coilCount = 0, hatchCount = 0, casingCount = 0;
        for (StructurePart part : zero.parts().values()) {
            if (part.role() == StructureRole.CONTROLLER) controllerCount++;
            if (part.role() == StructureRole.COIL) coilCount++;
            if (part.role() == StructureRole.HATCH) hatchCount++;
            if (part.role() == StructureRole.CASING) casingCount++;
        }
        assertEquals(1, controllerCount);
        assertEquals(2, coilCount);
        assertEquals(4, hatchCount);
        assertEquals(27, casingCount);
        assertEquals(StructureRole.CONTROLLER, zero.parts().get(new GridPos(1, 0, 0)).role());
        assertTrue(zero.parts().get(new GridPos(0, 1, 1)).role() == StructureRole.CASING || zero.parts().get(new GridPos(0, 1, 1)).role() == StructureRole.COIL);
        StructureDiagnostics diagnostics = StructureDiagnostics.of(ebf, ebf.validate());
        assertEquals(34, diagnostics.roleCounts().values().stream().mapToInt(Integer::intValue).sum());
        assertEquals(1, diagnostics.roleCounts().get(StructureRole.CONTROLLER));
        assertTrue(diagnostics.codes().isEmpty());
        // Deterministic repeated translation and registry alias lookup.
        assertEquals(zero, ebf.toSpec());
        assertEquals(BuiltinTemplates.GT_EBF, registry.byMachineId("gt.ebf").orElseThrow().templateId());
        assertEquals(BuiltinTemplates.TINKERS_SMELTERY, registry.byId("tconstruct.smeltery").orElseThrow().templateId());
        assertTrue(registry.byId("tconstruct.smeltery").orElseThrow().variable());
        assertThrows(IllegalStateException.class, () -> registry.byId("tconstruct.smeltery").orElseThrow().toSpec());
        assertTrue(registry.byMachineId("unknown.machine").isEmpty());
    }

    @Test
    void freezerAndRailcraftOffsetsAndCountsMatchFrozenBounds() {
        StructureTemplateRegistry registry = StructureTemplateRegistry.builtin();
        StructureTemplate freezer = registry.byId(BuiltinTemplates.GT_VACUUM_FREEZER).orElseThrow();
        StructureSpec fz = freezer.toSpec();
        assertEquals(26, fz.parts().size());
        assertEquals(new GridPos(3, 3, 3), fz.size());
        assertEquals(new GridPos(1, 1, 0), fz.controllerCell().orElseThrow());
        assertEquals(new GridPos(-1, -1, 0), freezer.pose().boundsMin());
        for (String id : List.of(BuiltinTemplates.RAILCRAFT_COKE_OVEN, BuiltinTemplates.RAILCRAFT_BLAST_FURNACE, BuiltinTemplates.RAILCRAFT_WATER_TANK)) {
            StructureTemplate rail = registry.byId(id).orElseThrow();
            assertTrue(rail.validate().valid());
            StructureSpec z = rail.toSpec();
            assertEquals(new GridPos(0, 1, -1), rail.spec().controllerCell().orElseThrow());
            assertEquals(new GridPos(1, 1, 0), z.controllerCell().orElseThrow());
            assertEquals(new GridPos(1, 1, 0), z.pivot().local());
            assertEquals(new GridPos(3, id.equals(BuiltinTemplates.RAILCRAFT_BLAST_FURNACE) ? 4 : 3, 3), z.size());
            assertEquals(3 * (id.equals(BuiltinTemplates.RAILCRAFT_BLAST_FURNACE) ? 4 : 3) * 3, z.parts().size());
            assertFalse(z.mirrorAllowed());
            for (GridPos p : z.parts().keySet()) assertTrue(p.x() < 3 && p.y() < z.size().y() && p.z() < 3);
        }
        assertEquals(27, registry.byId(BuiltinTemplates.RAILCRAFT_COKE_OVEN).orElseThrow().toSpec().parts().size());
        assertEquals(36, registry.byId(BuiltinTemplates.RAILCRAFT_BLAST_FURNACE).orElseThrow().toSpec().parts().size());
        assertFalse(registry.byId(BuiltinTemplates.RAILCRAFT_COKE_OVEN).orElseThrow().toSpec().mirrorAllowed());
        assertFalse(registry.byId(BuiltinTemplates.GT_EBF).orElseThrow().toSpec().mirrorAllowed());
    }

    @Test
    void invalidTemplateDefinitionsAreRejectedWithStableStrCodesAndNeverEnterRegistry() {
        StructureTemplate good = mini();
        // Duplicate controller role -> STR-001.
        TreeMap<GridPos, StructurePart> twoControllers = sortedParts(good.spec().parts());
        twoControllers.put(new GridPos(2, 0, 0), new StructurePart(StructureRole.CONTROLLER, true, Set.of(CONTROLLER_BLOCK)));
        StructureSpec dupSpec = new StructureSpec("test.bad", "Bad", new GridPos(3, 1, 1), twoControllers,
                Optional.of(new GridPos(0, 0, 0)), new Pivot(new GridPos(0, 0, 0)), false, Set.of("gregtech"));
        StructureTemplate dup = StructureTemplate.fixed("test.bad", StructureFamily.GT, "Bad", dupSpec, good.pose());
        assertTrue(dup.validate().codes().contains(StructureCodes.TEMPLATE_INVALID));
        // Required part with empty accepted set -> STR-001.
        TreeMap<GridPos, StructurePart> emptyAccepted = sortedParts(good.spec().parts());
        emptyAccepted.put(new GridPos(2, 0, 0), new StructurePart(StructureRole.HATCH, true, Set.of()));
        StructureSpec emptySpec = new StructureSpec("test.empty", "Empty", new GridPos(3, 1, 1), emptyAccepted,
                Optional.of(new GridPos(0, 0, 0)), new Pivot(new GridPos(0, 0, 0)), false, Set.of("gregtech"));
        StructureTemplate emptyTemplate = StructureTemplate.fixed("test.empty", StructureFamily.GT, "Empty", emptySpec, good.pose());
        assertTrue(emptyTemplate.validate().codes().contains(StructureCodes.TEMPLATE_INVALID));
        // OPTIONAL role with required=true -> STR-001.
        TreeMap<GridPos, StructurePart> optionalBad = sortedParts(good.spec().parts());
        optionalBad.put(new GridPos(2, 0, 0), new StructurePart(StructureRole.OPTIONAL, true, Set.of(HATCH_BLOCK)));
        StructureSpec optSpec = new StructureSpec("test.optional", "Optional", new GridPos(3, 1, 1), optionalBad,
                Optional.of(new GridPos(0, 0, 0)), new Pivot(new GridPos(0, 0, 0)), false, Set.of("gregtech"));
        StructureTemplate optTemplate = StructureTemplate.fixed("test.optional", StructureFamily.GT, "Optional", optSpec, good.pose());
        assertTrue(optTemplate.validate().codes().contains(StructureCodes.TEMPLATE_INVALID));
        // Pose mirror mismatch -> STR-002.
        StructurePose badPose = new StructurePose(new GridPos(0, 0, 0), new Pivot(new GridPos(0, 0, 0)),
                new GridPos(0, 0, 0), new GridPos(3, 1, 1), Face.SOUTH, Face.UP, true, true);
        StructureTemplate poseBad = StructureTemplate.fixed("test.pose", StructureFamily.GT, "Pose", good.spec(), badPose);
        assertTrue(poseBad.validate().codes().contains(StructureCodes.POSE_INVALID));
        // Unsupported required mod -> STR-003.
        StructureSpec modSpec = new StructureSpec("test.mod", "Mod", good.spec().size(), good.spec().parts(),
                good.spec().controllerCell(), good.spec().pivot(), false, Set.of("unknown-mod"));
        StructureTemplate modBad = StructureTemplate.fixed("test.mod", StructureFamily.GT, "Mod", modSpec, good.pose());
        assertTrue(modBad.validate().codes().contains(StructureCodes.FAMILY_UNSUPPORTED));
        StructureTemplateRegistry registry = new StructureTemplateRegistry(List.of(good, dup, emptyTemplate, optTemplate, poseBad, modBad), Map.of("bad.alias", "test.bad"));
        assertEquals(1, registry.all().size());
        assertEquals("test.mini", registry.all().get(0).templateId());
        assertEquals(5, registry.rejections().size());
        assertTrue(registry.byMachineId("bad.alias").isEmpty());
        assertTrue(registry.byMachineId("test.mini").isPresent());
    }
}
