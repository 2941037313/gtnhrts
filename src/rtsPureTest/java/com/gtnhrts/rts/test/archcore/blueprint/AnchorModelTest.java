package com.gtnhrts.rts.test.archcore.blueprint;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class AnchorModelTest {
    static final GridPos SIZE = new GridPos(3,4,5);
    @Test void defaultsAreOriginForSingleAndControllerForMultiblockWithoutClamping() {
        AnchorResolver.DefaultResult single = AnchorResolver.defaultAnchor(SIZE, PivotRule.ORIGIN, Optional.of(new GridPos(99,0,0)));
        assertTrue(single.valid()); assertEquals(new Pivot(new GridPos(0,0,0)), single.anchor().pivot()); assertTrue(single.anchor().controllerCell().isEmpty());
        GridPos c = new GridPos(2,3,4);
        AnchorResolver.DefaultResult multi = AnchorResolver.defaultAnchor(SIZE, PivotRule.CONTROLLER, Optional.of(c));
        assertTrue(multi.valid()); assertEquals(new Pivot(c), multi.anchor().pivot()); assertEquals(Optional.of(c), multi.anchor().controllerCell());
        AnchorResolver.DefaultResult missing = AnchorResolver.defaultAnchor(SIZE, PivotRule.CONTROLLER, Optional.empty());
        assertFalse(missing.valid()); assertTrue(missing.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-006")));
        GridPos outside = new GridPos(3,0,0);
        AnchorResolver.DefaultResult bad = AnchorResolver.defaultAnchor(SIZE, PivotRule.CONTROLLER, Optional.of(outside));
        assertFalse(bad.valid()); assertTrue(bad.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-001")));
        assertEquals(Optional.of(outside), bad.anchor().controllerCell(), "not clamped or guessed");
    }

    @Test void pivotAndControllerCellOutOfBoundsAre001IncludingBoundaryEdges() {
        assertFalse(AnchorResolver.inBounds(SIZE, new GridPos(-1,0,0)));
        assertTrue(AnchorResolver.inBounds(SIZE, new GridPos(2,3,4)));
        assertFalse(AnchorResolver.inBounds(SIZE, new GridPos(2,3,5)));
        BlueprintAnchor pivotBad = new BlueprintAnchor(new Pivot(new GridPos(0,4,0)), Optional.empty());
        List<BlueprintIssue> pi = AnchorResolver.validate(SIZE, pivotBad, List.of());
        assertTrue(pi.stream().anyMatch(i -> i.code().equals("RTS-BLD-001")));
        BlueprintCell controller = BlueprintModelTest.cell(new GridPos(2,3,4),"controller",StructureRole.CONTROLLER);
        BlueprintAnchor controllerBad = new BlueprintAnchor(new Pivot(new GridPos(0,0,0)), Optional.of(new GridPos(0,0,5)));
        List<BlueprintIssue> ci = AnchorResolver.validate(SIZE, controllerBad, List.of(controller));
        assertTrue(ci.stream().anyMatch(i -> i.code().equals("RTS-BLD-001")));
        assertFalse(AnchorResolver.defaultAnchor(new GridPos(0,1,1), PivotRule.ORIGIN, Optional.empty()).valid());
    }

    @Test void controllerRoleMustBeUniqueAndExactlyAtControllerCell() {
        GridPos c = new GridPos(1,0,0), d = new GridPos(2,0,0);
        BlueprintAnchor anchorC = new BlueprintAnchor(new Pivot(c), Optional.of(c));
        BlueprintCell roleC = BlueprintModelTest.cell(c,"controller",StructureRole.CONTROLLER);
        BlueprintCell roleD = BlueprintModelTest.cell(d,"controller",StructureRole.CONTROLLER);
        BlueprintCell plainC = BlueprintModelTest.cell(c,"plain");
        assertTrue(AnchorResolver.validate(SIZE,anchorC,List.of(plainC)).stream().anyMatch(i -> i.code().equals("RTS-BLD-006")));
        assertTrue(AnchorResolver.validate(SIZE,new BlueprintAnchor(new Pivot(new GridPos(0,0,0)),Optional.empty()),List.of(roleC)).stream().anyMatch(i -> i.code().equals("RTS-BLD-006")));
        assertTrue(AnchorResolver.validate(SIZE,anchorC,List.of(roleC,roleD)).stream().anyMatch(i -> i.code().equals("RTS-BLD-006")));
        assertTrue(AnchorResolver.validate(SIZE,anchorC,List.of(roleC)).isEmpty());
        // A pivot distinct from the controller is legal for an explicit anchor; only defaults tie them together.
        assertTrue(AnchorResolver.validate(SIZE,new BlueprintAnchor(new Pivot(new GridPos(0,0,0)),Optional.of(c)),List.of(roleC)).isEmpty());
    }
}
