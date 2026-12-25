package com.gtnhrts.rts.architect.structure;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.archcore.structure.*;
import java.util.List;
import org.junit.jupiter.api.Test;

final class StructureWorldAdapterTest {
    private static ControllerFacts facts() {
        return new ControllerFacts("gt.ebf", true, true, TriState.YES, ControllerErrorKind.NONE, "0", TriState.NO, 42L, 7L);
    }
    @Test
    void adaptsLoadedSnapshotToReadOnlyViewAndAllMatchedEvidence() {
        GtFormationVerifierTest.Fixture f = new GtFormationVerifierTest.Fixture();
        StructureWorldAdapter.Adaptation a = StructureWorldAdapter.adapt(f.spec, f.site(), f.snapshot(), facts(), true, List.of());
        assertFalse(a.dimensionMismatch());
        assertFalse(a.revisionMismatch());
        assertTrue(a.evidence().chunksLoaded());
        assertEquals(34, a.evidence().cells().size());
        assertTrue(a.evidence().cells().values().stream().allMatch(c -> c.observation() == CellObservation.MATCH));
        assertEquals(new GridPos(11, 64, 20), a.evidence().cells().get(new GridPos(1, 0, 0)).worldPos());
        BlockIdentity controller = a.view().blockAt(GtFormationVerifierTest.CTRL);
        assertNotNull(controller);
        assertEquals(BuiltinTemplates.GT_EBF_CONTROLLER, controller.blockId());
        assertEquals(0, controller.meta());
        assertTrue(a.view().chunkLoaded(GtFormationVerifierTest.CTRL));
        assertEquals(7L, a.view().revision());
        assertNull(a.view().blockAt(new GridPos(99, 99, 99)));
        assertFalse(a.view().chunkLoaded(new GridPos(99, 99, 99)));
        assertFalse(a.view().isReplaceable(GtFormationVerifierTest.CTRL));
        assertEquals("", a.view().cableIdAt(GtFormationVerifierTest.CTRL));
        assertEquals(0, a.view().connectionsAt(GtFormationVerifierTest.CTRL));
    }
    @Test
    void unloadedMissingAirWrongAndDimensionOrRevisionMismatchAreDistinct() {
        GtFormationVerifierTest.Fixture f = new GtFormationVerifierTest.Fixture();
        f.remove(new GridPos(0, 1, 1));
        StructurePart part = f.spec.parts().get(new GridPos(0, 1, 1));
        assertNotNull(part);
        StructureWorldAdapter.Adaptation missingView = StructureWorldAdapter.adapt(f.spec, f.site(), f.snapshot(), facts(), true, List.of());
        assertEquals(CellObservation.UNKNOWN, missingView.evidence().cells().get(new GridPos(0, 1, 1)).observation());
        f.put(new GridPos(0, 1, 1), "minecraft:air", true);
        assertEquals(CellObservation.MISSING, StructureWorldAdapter.adapt(f.spec, f.site(), f.snapshot(), facts(), true, List.of())
                .evidence().cells().get(new GridPos(0, 1, 1)).observation());
        f.put(new GridPos(0, 1, 1), "mod:wrong_block", true);
        assertEquals(CellObservation.MISMATCH, StructureWorldAdapter.adapt(f.spec, f.site(), f.snapshot(), facts(), true, List.of())
                .evidence().cells().get(new GridPos(0, 1, 1)).observation());
        f.unload(new GridPos(0, 1, 1));
        StructureWorldAdapter.Adaptation unloaded = StructureWorldAdapter.adapt(f.spec, f.site(), f.snapshot(), facts(), true, List.of());
        assertEquals(CellObservation.UNKNOWN, unloaded.evidence().cells().get(new GridPos(0, 1, 1)).observation());
        assertFalse(unloaded.view().chunkLoaded(new GridPos(10, 65, 21)));
        f.confidence = Confidence.UNKNOWN;
        StructureWorldAdapter.Adaptation unreadable = StructureWorldAdapter.adapt(f.spec, f.site(), f.snapshot(), facts(), true, List.of());
        assertFalse(unreadable.evidence().chunksLoaded());
        assertTrue(unreadable.evidence().cells().values().stream().allMatch(c -> c.observation() == CellObservation.UNKNOWN));
        GtFormationVerifierTest.Fixture h = new GtFormationVerifierTest.Fixture();
        BuildSite wrongDim = h.site(1, GtFormationVerifierTest.MIN, GtFormationVerifierTest.MAX, 7L);
        assertTrue(StructureWorldAdapter.adapt(h.spec, wrongDim, h.snapshot(), facts(), true, List.of()).dimensionMismatch());
        BuildSite wrongRev = h.site(0, GtFormationVerifierTest.MIN, GtFormationVerifierTest.MAX, 8L);
        assertTrue(StructureWorldAdapter.adapt(h.spec, wrongRev, h.snapshot(), facts(), true, List.of()).revisionMismatch());
    }
}
