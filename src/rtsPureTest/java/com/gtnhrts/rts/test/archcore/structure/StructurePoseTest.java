package com.gtnhrts.rts.test.archcore.structure;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.structure.*;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class StructurePoseTest {
    @Test
    void fourHorizontalYawsAreAllowedAndPitchRollOrMirrorAreRejected() {
        StructureTemplateRegistry registry = StructureTemplateRegistry.builtin();
        StructurePose pose = registry.byId(BuiltinTemplates.GT_EBF).orElseThrow().pose();
        assertEquals(Face.SOUTH, pose.canonicalForward());
        assertEquals(Face.UP, pose.canonicalUp());
        assertTrue(pose.allowedYawOnly());
        assertFalse(pose.mirrorAllowed());
        assertEquals(new Transform(Face.SOUTH, Face.UP, 0), pose.canonicalTransform());
        for (Face forward : new Face[]{Face.NORTH, Face.SOUTH, Face.EAST, Face.WEST}) {
            StructureValidation v = pose.validateTransform(new Transform(forward, Face.UP, 0));
            assertTrue(v.valid(), () -> "yaw " + forward + " should be allowed: " + v);
        }
        for (Face badUp : new Face[]{Face.NORTH, Face.SOUTH, Face.EAST, Face.WEST, Face.DOWN}) {
            StructureValidation v = pose.validateTransform(new Transform(Face.SOUTH, badUp, 0));
            assertFalse(v.valid());
            assertEquals(StructureCodes.TRANSFORM_UNSUPPORTED, v.codes().get(0));
        }
        StructureValidation roll = pose.validateTransform(new Transform(Face.UP, Face.UP, 0));
        assertFalse(roll.valid());
        assertEquals(StructureCodes.TRANSFORM_UNSUPPORTED, roll.codes().get(0));
        assertFalse(pose.validateTransform(null).valid());
        for (int mask : new int[]{1, 2, 4, 7}) {
            StructureValidation mirror = pose.validateTransform(new Transform(Face.SOUTH, Face.UP, mask));
            assertFalse(mirror.valid());
            assertEquals(StructureCodes.MIRROR_FORBIDDEN, mirror.codes().get(0));
        }
        assertFalse(registry.byId(BuiltinTemplates.RAILCRAFT_COKE_OVEN).orElseThrow().pose().mirrorAllowed());
        assertFalse(registry.byId(BuiltinTemplates.RAILCRAFT_BLAST_FURNACE).orElseThrow().pose().mirrorAllowed());
        assertFalse(BuiltinTemplates.tinkersRuleSet().mirrorAllowed());
    }

    @Test
    void poseBoundsAndPivotInvariantsAreValidated() {
        StructureTemplate ebf = StructureTemplateRegistry.builtin().byId(BuiltinTemplates.GT_EBF).orElseThrow();
        StructurePose pose = ebf.pose();
        assertTrue(pose.validateBounds().valid());
        assertTrue(pose.inBounds(new GridPos(-1, 0, 0)));
        assertTrue(pose.inBounds(new GridPos(1, 3, 2)));
        assertFalse(pose.inBounds(new GridPos(2, 3, 2)));
        assertFalse(pose.inBounds(new GridPos(-2, 0, 0)));
        StructurePose badPivot = new StructurePose(new GridPos(0, 0, 0), new Pivot(new GridPos(1, 0, 0)),
                new GridPos(-1, 0, 0), new GridPos(3, 4, 3), Face.SOUTH, Face.UP, true, false);
        StructureValidation bad = badPivot.validateBounds();
        assertFalse(bad.valid());
        assertEquals(StructureCodes.POSE_INVALID, bad.codes().get(0));
        StructurePose outOfBounds = new StructurePose(new GridPos(5, 0, 0), new Pivot(new GridPos(5, 0, 0)),
                new GridPos(0, 0, 0), new GridPos(2, 2, 2), Face.SOUTH, Face.UP, true, false);
        assertFalse(outOfBounds.validateBounds().valid());
        assertEquals(StructureCodes.POSE_INVALID, outOfBounds.validateBounds().codes().get(0));
        assertThrows(IllegalArgumentException.class, () -> new StructurePose(new GridPos(0, 0, 0), new Pivot(new GridPos(0, 0, 0)),
                new GridPos(0, 0, 0), new GridPos(0, 1, 1), Face.SOUTH, Face.UP, true, false));
        assertThrows(IllegalArgumentException.class, () -> new StructurePose(new GridPos(0, 0, 0), new Pivot(new GridPos(0, 0, 0)),
                new GridPos(0, 0, 0), new GridPos(1, 1, 1), Face.SOUTH, Face.NORTH, true, false));
        assertEquals(new GridPos(1, 0, 0), ebf.toSpec().controllerCell().orElseThrow());
        assertEquals(new GridPos(1, 0, 0), ebf.toSpec().pivot().local());
    }
}
