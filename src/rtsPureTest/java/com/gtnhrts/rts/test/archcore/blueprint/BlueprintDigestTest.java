package com.gtnhrts.rts.test.archcore.blueprint;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class BlueprintDigestTest {
    static Blueprint base() {
        GridPos a = new GridPos(0,0,0), b = new GridPos(0,0,1);
        return BlueprintModelTest.base(1,1,2).cell(new BlueprintCell(a,"stone",0,Map.of("facing","north"),Map.of("machineId","m"),Map.of("signal","{\"int\":1}"),List.of(StructureRole.CASING)))
                .cell(new BlueprintCell(b,"gt:hatch",3,Map.of(),Map.of(),Map.of("tier","{\"int\":2}"),List.of()))
                .build();
    }
    @Test void sha256KnownVectorsAndContentIdFormat() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", BlueprintDigest.sha256("abc".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", BlueprintDigest.sha256(new byte[0]));
        Blueprint b = base();
        assertTrue(BlueprintDigest.contentHash(b).matches("[0-9a-f]{64}")); assertEquals("bp_"+BlueprintDigest.contentHash(b).substring(0,16), BlueprintDigest.contentId(b));
        assertEquals(BlueprintDigest.contentHash(b), BlueprintDigest.contentHash(b), "deterministic");
    }
    @Test void nameIdsSourcesIssuesWarningsAndInsertionOrderDoNotAffectHash() {
        Blueprint b = base();
        Blueprint changed = new BlueprintBuilder().from(b).blueprintId("another-id").name("another name").sourceName("other-source").sourceHash("sha256:"+"b".repeat(64))
                .declaredWarnings(List.of(BlueprintIssues.WARN_MATERIAL_IGNORED)).build();
        assertNotEquals(b.blueprintId(),changed.blueprintId()); assertNotEquals(b.name(),changed.name()); assertNotEquals(b.meta().sourceHash(),changed.meta().sourceHash());
        assertEquals(BlueprintDigest.contentHash(b),BlueprintDigest.contentHash(changed));
        List<BlueprintCell> reversed = new ArrayList<>(b.cells().values()); Collections.reverse(reversed);
        Blueprint reordered = new BlueprintBuilder().from(b).cells(reversed).build();
        assertEquals(BlueprintDigest.contentHash(b),BlueprintDigest.contentHash(reordered));
        Blueprint unknown = new BlueprintBuilder().from(b).issue(BlueprintIssues.warning("RTS-BLD-011",new GridPos(0,0,1),"unknown block"))
                .issue(BlueprintIssues.info(BlueprintIssues.WARN_ENTITIES_IGNORED,null,"entities ignored")).build();
        assertEquals(BlueprintDigest.contentHash(b),BlueprintDigest.contentHash(unknown));
    }
    @Test void anyContentChangeChangesHashIncludingRolesAndAnchorOrSize() {
        Blueprint b = base(); String h = BlueprintDigest.contentHash(b);
        Blueprint mention = new BlueprintBuilder().from(b).issue(BlueprintIssues.warning("RTS-BLD-011",new GridPos(0,0,0),"x")).build();
        assertEquals(h,BlueprintDigest.contentHash(mention));
        GridPos key = new GridPos(0,0,0); BlueprintCell old = b.cells().get(key);
        Blueprint changedProps = new BlueprintBuilder().from(b).cell(new BlueprintCell(key,old.blockId(),old.meta(),Map.of("facing","south"),old.config(),old.beFields(),old.roles())).build();
        Blueprint changedRoles = new BlueprintBuilder().from(b).cell(new BlueprintCell(key,old.blockId(),old.meta(),old.props(),old.config(),old.beFields(),List.of(StructureRole.HATCH))).build();
        Blueprint changedBlock = new BlueprintBuilder().from(b).cell(new BlueprintCell(key,"gt:other",old.meta(),old.props(),old.config(),old.beFields(),old.roles())).build();
        Blueprint changedPivot = new BlueprintBuilder().from(b).pivot(new GridPos(0,0,1)).build();
        assertNotEquals(h,BlueprintDigest.contentHash(changedProps)); assertNotEquals(h,BlueprintDigest.contentHash(changedRoles));
        assertNotEquals(h,BlueprintDigest.contentHash(changedBlock)); assertNotEquals(h,BlueprintDigest.contentHash(changedPivot));
        // Same content with reverse-selection geometry already normalized to size/cells has identical hash.
        Blueprint same = new BlueprintBuilder().from(b).cell(b.cells().get(new GridPos(0,0,1))).cell(b.cells().get(new GridPos(0,0,0))).build();
        assertEquals(h,BlueprintDigest.contentHash(same));
    }
}
