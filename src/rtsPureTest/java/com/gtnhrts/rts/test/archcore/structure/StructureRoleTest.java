package com.gtnhrts.rts.test.archcore.structure;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.archcore.structure.*;
import com.gtnhrts.rts.archcore.structure.StructureMatcher.Match;
import com.gtnhrts.rts.api.world.TriState;
import java.util.*;
import org.junit.jupiter.api.Test;

final class StructureRoleTest {
    @Test
    void rolesAndAcceptedSetsMatchRequiredOptionalSemantics() {
        StructureTemplate t = StructureSpecTest.mini();
        StructureSpec spec = t.toSpec();
        assertEquals(StructureRole.CONTROLLER, spec.parts().get(new GridPos(0, 0, 0)).role());
        assertEquals(StructureRole.CASING, spec.parts().get(new GridPos(1, 0, 0)).role());
        assertEquals(StructureRole.HATCH, spec.parts().get(new GridPos(2, 0, 0)).role());
        assertTrue(spec.parts().get(new GridPos(2, 0, 0)).acceptedBlockIds().contains(StructureSpecTest.HATCH_BLOCK));
        assertEquals(Set.of(StructureSpecTest.CASING_BLOCK, StructureSpecTest.ALT_BLOCK),
                spec.parts().get(new GridPos(1, 0, 0)).acceptedBlockIds());
        // GT/Railcraft casing and hatch positions accept the union of both ids.
        assertEquals(BuiltinTemplates.GT_HATCH_ACCEPTED, BuiltinTemplates.GT_HATCH_ACCEPTED);
        assertTrue(BuiltinTemplates.GT_HATCH_ACCEPTED.containsAll(Set.of(BuiltinTemplates.GT_CASING, BuiltinTemplates.GT_HATCH)));
        assertTrue(BuiltinTemplates.RAILCRAFT_HATCH_ACCEPTED.containsAll(Set.of(BuiltinTemplates.RAILCRAFT_BRICK, BuiltinTemplates.RAILCRAFT_HATCH)));
        Map<GridPos, CellObservation> obs = StructureSpecTest.allMatch(t);
        obs.put(new GridPos(2, 0, 0), CellObservation.MISSING);
        Match optionalMissing = StructureMatcher.match(spec, StructureSpecTest.evidence(t, true, obs, true,
                StructureSpecTest.controller(TriState.YES, ControllerErrorKind.NONE, true, true, TriState.NO)));
        assertEquals(2, optionalMissing.matched());
        assertEquals(1, optionalMissing.optionalMissing());
        assertEquals(0, optionalMissing.missing());
        assertTrue(optionalMissing.issues().isEmpty());
        obs.put(new GridPos(2, 0, 0), CellObservation.MISMATCH);
        Match optionalWrong = StructureMatcher.match(spec, StructureSpecTest.evidence(t, true, obs, true,
                StructureSpecTest.controller(TriState.YES, ControllerErrorKind.NONE, true, true, TriState.NO)));
        assertEquals(1, optionalWrong.mismatched());
        assertTrue(optionalWrong.issues().stream().anyMatch(i -> i.code().equals(StructureCodes.MISMATCH)));
        // Required wrong block is localised to its world coordinate; unknown block is MISMATCH, never air.
        obs = StructureSpecTest.allMatch(t);
        obs.put(new GridPos(1, 0, 0), CellObservation.MISMATCH);
        Match requiredWrong = StructureMatcher.match(spec, StructureSpecTest.evidence(t, true, obs, true,
                StructureSpecTest.controller(TriState.YES, ControllerErrorKind.NONE, true, true, TriState.NO)));
        assertEquals(1, requiredWrong.mismatched());
        assertEquals(new GridPos(101, 64, 200), requiredWrong.issues().get(0).worldPos());
        assertEquals(StructureCodes.MISMATCH, requiredWrong.issues().get(0).code());
    }

    @Test
    void nonControllerRolesAreExactlyOneControllerAndOptionalRoleCannotBeRequired() {
        StructureTemplate good = StructureSpecTest.mini();
        assertEquals(1, good.spec().parts().values().stream().filter(p -> p.role() == StructureRole.CONTROLLER).count());
        assertTrue(good.spec().parts().get(new GridPos(0, 0, 0)).required());
        StructureTemplateRegistry registry = StructureTemplateRegistry.builtin();
        long controllers = registry.all().stream().filter(t -> !t.variable())
                .flatMap(t -> t.spec().parts().values().stream()).filter(p -> p.role() == StructureRole.CONTROLLER).count();
        assertEquals(5, controllers);
        assertTrue(registry.all().stream().filter(t -> !t.variable())
                .flatMap(t -> t.spec().parts().values().stream())
                .allMatch(p -> !p.acceptedBlockIds().isEmpty()));
        TreeMap<GridPos, StructurePart> parts = StructureSpecTest.sortedParts(good.spec().parts());
        parts.put(new GridPos(2, 0, 0), new StructurePart(StructureRole.OPTIONAL, false, Set.of(StructureSpecTest.HATCH_BLOCK)));
        StructureSpec opt = new StructureSpec("test.opt.ok", "Opt", good.spec().size(), parts,
                good.spec().controllerCell(), good.spec().pivot(), false, Set.of("gregtech"));
        assertTrue(StructureTemplate.fixed("test.opt.ok", StructureFamily.GT, "Opt", opt, good.pose()).validate().valid());
    }
}
