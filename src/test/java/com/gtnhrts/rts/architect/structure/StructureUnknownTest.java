package com.gtnhrts.rts.architect.structure;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.archcore.structure.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class StructureUnknownTest {
    private static BuildWorldView view(GtFormationVerifierTest.Fixture f, BuildSite site, WorldSnapshot snapshot) {
        return StructureWorldAdapter.adapt(f.spec, site, snapshot, new ControllerFacts("gt.ebf", true, true,
                TriState.YES, ControllerErrorKind.NONE, "0", TriState.NO, snapshot.tick(), snapshot.revision()), true, List.of()).view();
    }
    private static FormationResult run(GtFormationVerifierTest.Fixture f) {
        WorldSnapshot s = f.snapshot();
        return f.verifier().verify(f.spec, f.site(), 0, view(f, f.site(), s));
    }
    @Test
    void unknownEnvironmentVersionRevisionAndControllerStatesNeverForm() {
        GtFormationVerifierTest.Fixture f = new GtFormationVerifierTest.Fixture();
        f.probe = GtCompatProbe.VersionProbe.unavailable();
        assertEquals(FormationState.UNKNOWN, run(f).state());
        assertTrue(run(f).evidence().contains("RTS-STR-012"));
        f = new GtFormationVerifierTest.Fixture();
        f.probe = GtCompatProbe.VersionProbe.of("9.9.9", false, "");
        assertEquals(FormationState.UNKNOWN, run(f).state());
        f = new GtFormationVerifierTest.Fixture();
        final GtFormationVerifierTest.Fixture boomFixture = f;
        WorldQuery boom = new WorldQuery() {
            @Override public WorldSnapshot snapshot(ViewScope scope) { throw new IllegalStateException("snapshot boom"); }
            @Override public long revision() { return 7L; }
        };
        GtFormationVerifier throwingQuery = new GtFormationVerifier(boom,
                boomFixture.reader(), null, () -> boomFixture.probe, MachineTemplateResolver.builtin(), null);
        assertEquals(FormationState.UNKNOWN, throwingQuery.verify(f.spec, f.site(), 0, view(f, f.site(), f.snapshot())).state());
        f = new GtFormationVerifierTest.Fixture();
        BuildSite wrongDim = f.site(1, GtFormationVerifierTest.MIN, GtFormationVerifierTest.MAX, 7L);
        FormationResult dim = f.verifier().verify(f.spec, wrongDim, 0, view(f, f.site(), f.snapshot()));
        assertEquals(FormationState.UNKNOWN, dim.state());
        assertTrue(dim.evidence().contains("RTS-BLD-015"));
        f = new GtFormationVerifierTest.Fixture();
        BuildSite wrongRev = f.site(0, GtFormationVerifierTest.MIN, GtFormationVerifierTest.MAX, 8L);
        FormationResult rev = f.verifier().verify(f.spec, wrongRev, 0, view(f, f.site(), f.snapshot()));
        assertEquals(FormationState.UNKNOWN, rev.state());
        assertTrue(rev.evidence().contains("RTS-BLD-035"));
        f = new GtFormationVerifierTest.Fixture();
        f.controller = FixtureState.unreadable();
        assertEquals(FormationState.UNKNOWN, run(f).state());
        f = new GtFormationVerifierTest.Fixture();
        f.controller = GtFormationVerifierTest.Fixture.state(TriState.YES, ControllerErrorKind.NONE, 99, true, true, TriState.NO, List.of());
        FormationResult rawUnknown = run(f);
        assertEquals(FormationState.UNKNOWN, rawUnknown.state());
        assertTrue(rawUnknown.evidence().contains("unknown_controller_error"));
        f = new GtFormationVerifierTest.Fixture();
        f.controller = new GtControllerState("gt.unknown_machine", true, true, TriState.YES, ControllerErrorKind.NONE, 0, TriState.NO, List.of(), "5.09.46.0", false);
        FormationResult binding = run(f);
        assertEquals(FormationState.UNKNOWN, binding.state());
        assertTrue(binding.evidence().contains("template_binding_missing"));
    }
    private static final class FixtureState {
        static GtControllerState unreadable() {
            return new GtControllerState("gt.ebf", false, true, TriState.UNKNOWN, ControllerErrorKind.UNKNOWN, -1,
                    TriState.UNKNOWN, List.of(), "5.09.46.0", false);
        }
    }
    @Test
    void invalidBoundsUnloadedWorldAndControllerNotFormedMapToFrozenCodes() {
        GtFormationVerifierTest.Fixture f = new GtFormationVerifierTest.Fixture();
        BuildSite small = f.site(0, GtFormationVerifierTest.MIN, new GridPos(11, 67, 22), 7L);
        FormationResult bounds = f.verifier().verify(f.spec, small, 0, view(f, small, f.snapshot()));
        assertEquals(FormationState.UNKNOWN, bounds.state());
        assertTrue(bounds.issues().stream().anyMatch(i -> i.code().equals(StructureCodes.BOUNDS_INVALID)));
        GtFormationVerifierTest.Fixture h = new GtFormationVerifierTest.Fixture();
        BuildSite unloadedSite = new BuildSite("site", 0, GtFormationVerifierTest.CTRL, GtFormationVerifierTest.MIN,
                GtFormationVerifierTest.MAX, 7L, 42L, false);
        FormationResult unloaded = h.verifier().verify(h.spec, unloadedSite, 0, view(h, unloadedSite, h.snapshot()));
        assertEquals(FormationState.UNKNOWN, unloaded.state());
        assertTrue(unloaded.evidence().contains("UNKNOWN:016"));
        GtFormationVerifierTest.Fixture n = new GtFormationVerifierTest.Fixture();
        n.controller = GtFormationVerifierTest.Fixture.state(TriState.NO, ControllerErrorKind.NONE, 0, true, true, TriState.NO, List.of());
        FormationResult notFormed = run(n);
        assertEquals(FormationState.INCOMPLETE, notFormed.state());
        assertTrue(notFormed.issues().stream().anyMatch(i -> i.code().equals(StructureCodes.MISSING)));
        GtFormationVerifierTest.Fixture stale = new GtFormationVerifierTest.Fixture();
        stale.controller = GtFormationVerifierTest.Fixture.state(TriState.YES, ControllerErrorKind.STRUCTURE_MISSING, 1, true, true, TriState.NO, List.of());
        FormationResult staleController = run(stale);
        assertEquals(FormationState.INCOMPLETE, staleController.state());
        assertTrue(staleController.issues().stream().anyMatch(i -> i.code().equals(StructureCodes.MISSING)));
    }
    @Test
    void missingRequiredWrongOptionalAndStructureLibConflictAreDistinguished() {
        GtFormationVerifierTest.Fixture f = new GtFormationVerifierTest.Fixture();
        f.put(new GridPos(0, 1, 2), "minecraft:air", true); // optional hatch position
        FormationResult optionalMissing = run(f);
        assertEquals(FormationState.FORMED, optionalMissing.state());
        f.put(new GridPos(0, 1, 0), "minecraft:air", true); // required hatch position
        FormationResult missing = run(f);
        assertEquals(FormationState.INCOMPLETE, missing.state());
        assertTrue(missing.issues().stream().anyMatch(i -> i.code().equals(StructureCodes.MISSING)));
        f = new GtFormationVerifierTest.Fixture();
        f.put(new GridPos(0, 1, 0), "mod:wrong_block", true);
        FormationResult mismatch = run(f);
        assertEquals(FormationState.INCOMPLETE, mismatch.state());
        assertTrue(mismatch.issues().stream().anyMatch(i -> i.code().equals(StructureCodes.MISMATCH)));
        GtFormationVerifierTest.Fixture sl = new GtFormationVerifierTest.Fixture();
        WorldSnapshot s = sl.snapshot();
        BuildWorldView v = view(sl, sl.site(), s);
        assertEquals(FormationState.FORMED, sl.verifier().verify(sl.spec, sl.site(), 0, v).state());
        FormationResult conflict = sl.verifier((sn, site, spec, pr) -> Optional.of(FormationState.UNKNOWN), null)
                .verify(sl.spec, sl.site(), 0, v);
        assertEquals(FormationState.UNKNOWN, conflict.state());
        assertTrue(conflict.evidence().contains("structurelib_conflict"));
        // Throwing optional StructureLib reader is treated as unavailable, not as forged FORMED.
        FixtureThrow throwF = new FixtureThrow();
        assertEquals(FormationState.FORMED, throwF.result().state());
    }
    private static final class FixtureThrow {
        final GtFormationVerifierTest.Fixture f = new GtFormationVerifierTest.Fixture();
        FormationResult result() {
            WorldSnapshot s = f.snapshot();
            BuildWorldView v = view(f, f.site(), s);
            return f.verifier((sn, site, spec, pr) -> { throw new IllegalStateException("sl read failed"); }, null)
                    .verify(f.spec, f.site(), 0, v);
        }
    }
}
