package com.gtnhrts.rts.test.archcore.blueprint;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class BlueprintModelTest {
    static final String SOURCE = "sha256:" + "a".repeat(64);
    static final GridPos ORIGIN = new GridPos(0, 0, 0);
    static BlueprintBuilder base(int x, int y, int z) {
        return BlueprintModel.builder().name("test").sourceName("fixture").format(BlueprintFormat.R2_JSON).formatVersion(1)
                .sourceHash(SOURCE).size(x, y, z).anchor(new BlueprintAnchor(new Pivot(ORIGIN), Optional.empty()));
    }
    static BlueprintCell cell(GridPos p, String block, StructureRole... roles) {
        return new BlueprintCell(p, block, 0, Map.of(), Map.of(), Map.of(), List.of(roles));
    }
    static boolean has(Blueprint b, String code, Severity severity) {
        return b.issues().stream().anyMatch(i -> i.code().equals(code) && i.severity() == severity);
    }
    static boolean hasAny(Blueprint b, String code) { return b.issues().stream().anyMatch(i -> i.code().equals(code)); }

    @Test void rolesNormalizeDeduplicateAndRejectAnyOptionalCombinations() {
        assertEquals(List.of(StructureRole.ANY), BlueprintRoles.normalize(List.of()));
        assertEquals(List.of(StructureRole.CONTROLLER, StructureRole.CASING), BlueprintRoles.normalize(List.of(StructureRole.CASING, StructureRole.CONTROLLER, StructureRole.CASING)));
        assertEquals(List.of(StructureRole.OPTIONAL), BlueprintRoles.normalize(List.of(StructureRole.OPTIONAL, StructureRole.OPTIONAL)));
        assertTrue(BlueprintRoles.isValid(List.of()));
        assertFalse(BlueprintRoles.isValid(List.of(StructureRole.ANY, StructureRole.CASING)));
        assertFalse(BlueprintRoles.isValid(List.of(StructureRole.OPTIONAL, StructureRole.COIL)));
        assertTrue(BlueprintRoles.validate(List.of(StructureRole.ANY, StructureRole.CASING), ORIGIN).stream().anyMatch(i -> i.code().equals("RTS-BLD-006")));
        Blueprint b = base(1,1,1).cell(new BlueprintCell(ORIGIN, "minecraft:stone", 0, Map.of(), Map.of(), Map.of(), List.of(StructureRole.CASING, StructureRole.CONTROLLER, StructureRole.CASING))).build();
        assertEquals(List.of(StructureRole.CONTROLLER, StructureRole.CASING), b.cells().get(ORIGIN).roles());
        assertTrue(BlueprintRoles.isMultiblock(b));
    }

    @Test void controllerAnchorAndRoleMustAgree() {
        GridPos c = new GridPos(1,0,0);
        BlueprintAnchor anchorC = new BlueprintAnchor(new Pivot(c), Optional.of(c));
        Blueprint noRole = base(2,1,1).anchor(anchorC).cell(cell(ORIGIN,"a")).cell(cell(c,"b")).build();
        assertTrue(hasAny(noRole, "RTS-BLD-006")); assertFalse(BlueprintModel.isValid(noRole));
        Blueprint noCell = base(2,1,1).cell(cell(ORIGIN,"a",StructureRole.CONTROLLER)).cell(cell(c,"b")).build();
        assertTrue(hasAny(noCell,"RTS-BLD-006"));
        Blueprint two = base(2,1,1).anchor(anchorC).cell(cell(ORIGIN,"a",StructureRole.CONTROLLER)).cell(cell(c,"b",StructureRole.CONTROLLER)).build();
        assertTrue(hasAny(two,"RTS-BLD-006"));
        Blueprint good = base(2,1,1).anchor(anchorC).cell(cell(ORIGIN,"a")).cell(cell(c,"b",StructureRole.CONTROLLER)).build();
        assertTrue(BlueprintModel.isValid(good), good.issues().toString()); assertEquals(Optional.of(c), good.anchor().controllerCell());
        assertTrue(BlueprintRoles.isMultiblock(good)); assertFalse(BlueprintRoles.isMultiblock(base(1,1,1).cell(cell(ORIGIN,"a")).build()));
        assertTrue(BlueprintRoles.isMultiblock(base(1,1,1).cell(cell(ORIGIN,"a",StructureRole.CASING)).build()));
        assertTrue(BlueprintRoles.isMultiblock(base(1,1,1).cell(cell(ORIGIN,"a",StructureRole.HATCH)).build()));
        assertTrue(BlueprintRoles.isMultiblock(base(1,1,1).cell(cell(ORIGIN,"a",StructureRole.COIL)).build()));
    }

    @Test void limitsReport007WithoutTruncatingCellsOrDimensions() {
        Blueprint big = BlueprintModel.builder().sourceHash(SOURCE).size(513,1,1).build();
        assertTrue(hasAny(big,"RTS-BLD-007")); assertEquals(513,big.size().x());
        BlueprintLimits small = new BlueprintLimits(100, 1, 512, 32);
        Blueprint tooMany = BlueprintModel.builder(small).sourceHash(SOURCE).size(2,1,1).cell(cell(ORIGIN,"a")).cell(cell(new GridPos(1,0,0),"b")).build();
        assertTrue(hasAny(tooMany,"RTS-BLD-007")); assertEquals(2,tooMany.cells().size()); assertEquals(2,tooMany.meta().cellCount());
        BlueprintLimits shallow = new BlueprintLimits(1000, 100, 512, 2);
        String deep = BeFieldCodec.encode(BeFieldCodec.listValue(List.of(BeFieldCodec.listValue(List.of(BeFieldCodec.intValue(1))))));
        BlueprintCell c = new BlueprintCell(ORIGIN,"a",0,Map.of(),Map.of(),Map.of("signal",deep),List.of());
        Blueprint tooDeep = BlueprintModel.builder(shallow).sourceHash(SOURCE).size(1,1,1).cell(c).build();
        assertTrue(hasAny(tooDeep,"RTS-BLD-007"), tooDeep.issues().toString()); assertTrue(tooDeep.cells().containsKey(ORIGIN));
        assertFalse(BlueprintLimitsSupport.withinCells(262145, BlueprintLimitsSupport.standard()));
        assertEquals(BlueprintLimitsSupport.standard(), new BlueprintLimits(16777216,262144,512,32));
    }

    @Test void unknownBlocksArePreservedWithWarningMissingCountAndNoRename() {
        String unknown = "unknown:fluid_reactor";
        Blueprint b = base(1,1,1).cell(cell(ORIGIN,unknown)).issue(BlueprintIssues.warning("RTS-BLD-011", ORIGIN, "unknown block")).build();
        assertTrue(BlueprintModel.isValid(b), b.issues().toString());
        assertEquals(unknown, b.cells().get(ORIGIN).blockId()); assertEquals(1,b.meta().missingCount()); assertEquals(1,b.meta().cellCount());
        assertTrue(has(b,"RTS-BLD-011",Severity.WARNING)); assertTrue(b.meta().warnings().contains("RTS-BLD-011"));
        BlueprintIssue duplicate = BlueprintIssues.warning("RTS-BLD-011", ORIGIN, "missing again");
        Blueprint two = new BlueprintBuilder().from(b).issue(duplicate).build();
        assertEquals(1,two.meta().missingCount(),"same local counts once");
        Blueprint badCount = new Blueprint(b.blueprintId(), b.name(), new BlueprintMeta(b.meta().sourceName(),b.meta().format(),b.meta().formatVersion(),b.meta().sourceHash(),1,0,b.meta().warnings()), b.size(),b.cells(),b.anchor(),b.issues());
        assertTrue(BlueprintValidator.validate(badCount).stream().anyMatch(i -> i.code().equals("RTS-BLD-009")), BlueprintValidator.validate(badCount).toString());
    }

    @Test void metadataKeysBoundsAndPropertyWhitelistAreValidatedAndDefaultIdUsesDigest() {
        Blueprint b = base(1,1,1).cell(cell(ORIGIN,"minecraft:stone")).build();
        assertTrue(BlueprintModel.isValid(b)); assertEquals("bp_"+BlueprintDigest.contentHash(b).substring(0,16), b.blueprintId());
        assertTrue(BlueprintModel.isValid(BlueprintModel.normalize(b)));
        Blueprint wrongCount = new Blueprint(b.blueprintId(),b.name(),new BlueprintMeta("fixture",BlueprintFormat.R2_JSON,1,SOURCE,2,0,List.of()),b.size(),b.cells(),b.anchor(),b.issues());
        assertTrue(BlueprintValidator.validate(wrongCount).stream().anyMatch(i -> i.code().equals("RTS-BLD-009")), BlueprintValidator.validate(wrongCount).toString());
        GridPos otherKey = new GridPos(0,1,0);
        Blueprint mismatchedKey = new Blueprint(b.blueprintId(),b.name(),b.meta(),b.size(),Map.of(otherKey,b.cells().get(ORIGIN)),b.anchor(),b.issues());
        assertTrue(BlueprintValidator.validate(mismatchedKey).stream().anyMatch(i -> i.code().equals("RTS-BLD-009")));
        Blueprint zero = BlueprintModel.builder().sourceHash(SOURCE).size(0,1,1).build(); assertTrue(hasAny(zero,"RTS-BLD-006"));
        BlueprintCell outside = new BlueprintCell(new GridPos(5,0,0),"a",0,Map.of(),Map.of(),Map.of(),List.of());
        Blueprint outOfBounds = BlueprintModel.builder().sourceHash(SOURCE).size(1,1,1).cell(outside).build(); assertTrue(hasAny(outOfBounds,"RTS-BLD-006"));
        BlueprintCell badProps = new BlueprintCell(ORIGIN,"a",0,Map.of("secretBlob","x"),Map.of(),Map.of(),List.of());
        Blueprint badProp = BlueprintModel.builder().sourceHash(SOURCE).size(1,1,1).cell(badProps).build(); assertTrue(has(badProp,"RTS-BLD-002",Severity.BLOCKER));
        Blueprint noSource = base(1,1,1).sourceHash("").cell(cell(ORIGIN,"a")).build(); assertTrue(hasAny(noSource,"RTS-BLD-009"));
        Blueprint warnd = base(1,1,1).cell(cell(ORIGIN,"a")).issue(BlueprintIssues.warning(BlueprintIssues.WARN_MATERIAL_IGNORED,null,"materials ignored")).build();
        assertTrue(BlueprintModel.isValid(warnd)); assertTrue(warnd.meta().warnings().contains(BlueprintIssues.WARN_MATERIAL_IGNORED));
    }

    @Test void captureSpecDefaultsOriginForSingleAndRequiresControllerForMultiblock() {
        BlueprintCaptureSpec spec = BlueprintCaptureSpec.standard();
        assertEquals(BlueprintLimitsSupport.standard(), spec.limits()); assertEquals(PivotRule.ORIGIN, spec.ruleFor(false)); assertEquals(PivotRule.CONTROLLER, spec.ruleFor(true));
        assertEquals(BlueprintKeys.BE_FIELDS, spec.allowedBeFields()); assertEquals(BlueprintKeys.FORBIDDEN_ROOTS, spec.forbiddenRoots());
        GridPos size = new GridPos(3,4,5); GridPos c = new GridPos(1,2,3);
        AnchorResolver.DefaultResult single = AnchorResolver.defaultAnchor(size, spec.ruleFor(false), Optional.of(c));
        assertTrue(single.valid()); assertEquals(new Pivot(ORIGIN), single.anchor().pivot()); assertEquals(Optional.empty(), single.anchor().controllerCell());
        AnchorResolver.DefaultResult badMulti = AnchorResolver.defaultAnchor(size, spec.ruleFor(true), Optional.empty());
        assertFalse(badMulti.valid()); assertTrue(badMulti.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-006")));
        AnchorResolver.DefaultResult multi = AnchorResolver.defaultAnchor(size, spec.ruleFor(true), Optional.of(c));
        assertTrue(multi.valid()); assertEquals(new Pivot(c), multi.anchor().pivot()); assertEquals(Optional.of(c), multi.anchor().controllerCell());
        Blueprint blueprint = base(1,1,1).cell(cell(ORIGIN,"a")).build();
        assertEquals(PivotRule.ORIGIN, spec.ruleFor(blueprint));
        Blueprint multiBlueprint = base(1,1,1).anchor(new BlueprintAnchor(new Pivot(ORIGIN),Optional.of(ORIGIN)))
                .cell(cell(ORIGIN,"a",StructureRole.CONTROLLER)).build();
        assertEquals(PivotRule.CONTROLLER, spec.ruleFor(multiBlueprint));
    }
}
