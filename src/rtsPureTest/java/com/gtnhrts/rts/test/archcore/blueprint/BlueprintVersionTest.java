package com.gtnhrts.rts.test.archcore.blueprint;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.BlueprintFormat;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import org.junit.jupiter.api.Test;

class BlueprintVersionTest {
    @Test void versionMatrixReadWriteTooNewUnsupported() {
        assertReadWrite(BlueprintFormat.R2_JSON,1); assertTooNew(BlueprintFormat.R2_JSON,2); assertUnsupported(BlueprintFormat.R2_JSON,0); assertUnsupported(BlueprintFormat.R2_JSON,-1);
        assertReadOnly(BlueprintFormat.VANILLA_NBT,0); assertReadWrite(BlueprintFormat.VANILLA_NBT,1); assertTooNew(BlueprintFormat.VANILLA_NBT,2); assertUnsupported(BlueprintFormat.VANILLA_NBT,-1);
        assertReadOnly(BlueprintFormat.SPONGE_SCHEM,2); assertReadOnly(BlueprintFormat.SPONGE_SCHEM,3); assertTooNew(BlueprintFormat.SPONGE_SCHEM,4); assertUnsupported(BlueprintFormat.SPONGE_SCHEM,1);
        for (int v : new int[]{4,5,6}) assertReadOnly(BlueprintFormat.LITEMATIC,v);
        assertTooNew(BlueprintFormat.LITEMATIC,7); assertUnsupported(BlueprintFormat.LITEMATIC,3);
        assertReadOnly(BlueprintFormat.BUILDING_GADGETS_JSON,0); assertReadOnly(BlueprintFormat.BUILDING_GADGETS_JSON,1); assertTooNew(BlueprintFormat.BUILDING_GADGETS_JSON,2); assertUnsupported(BlueprintFormat.BUILDING_GADGETS_JSON,-1);
    }
    @Test void onlyR2AndVanillaAreExportTargetsAndValidatorMapsMetaVersionToStableCodes() {
        assertTrue(BlueprintVersion.canWrite(BlueprintFormat.R2_JSON,1)); assertTrue(BlueprintVersion.canWrite(BlueprintFormat.VANILLA_NBT,1));
        for (BlueprintFormat f : new BlueprintFormat[]{BlueprintFormat.SPONGE_SCHEM,BlueprintFormat.LITEMATIC,BlueprintFormat.BUILDING_GADGETS_JSON}) {
            assertFalse(BlueprintVersion.canWrite(f,BlueprintVersion.classify(f,5).version())); assertThrows(IllegalArgumentException.class, () -> BlueprintVersion.currentWriteVersion(f));
        }
        assertEquals(1,BlueprintVersion.currentWriteVersion(BlueprintFormat.R2_JSON)); assertEquals(1,BlueprintVersion.currentWriteVersion(BlueprintFormat.VANILLA_NBT));
        assertEquals("RTS-BLD-008",BlueprintVersion.code(null,1));
        assertEquals("RTS-BLD-008", BlueprintModelTest.base(1,1,1).formatVersion(0).cell(BlueprintModelTest.cell(new com.gtnhrts.rts.api.blueprint.GridPos(0,0,0),"a")).build().issues().stream().filter(i -> i.code().equals("RTS-BLD-008")).findFirst().orElseThrow().code());
        assertTrue(BlueprintModelTest.hasAny(BlueprintModelTest.base(1,1,1).formatVersion(2).cell(BlueprintModelTest.cell(new com.gtnhrts.rts.api.blueprint.GridPos(0,0,0),"a")).build(),"RTS-BLD-010"));
        boolean nbtLegacy = BlueprintVersion.canRead(BlueprintFormat.VANILLA_NBT,0) && !BlueprintVersion.canWrite(BlueprintFormat.VANILLA_NBT,0);
        assertTrue(nbtLegacy);
    }
    private static void assertReadWrite(BlueprintFormat f,int v) { var c=BlueprintVersion.classify(f,v); assertEquals(BlueprintVersion.Compatibility.READ_WRITE,c.compatibility()); assertTrue(c.readable()); assertTrue(c.writable()); assertNull(c.code()); assertTrue(BlueprintVersion.canRead(f,v)); }
    private static void assertReadOnly(BlueprintFormat f,int v) { var c=BlueprintVersion.classify(f,v); assertEquals(BlueprintVersion.Compatibility.READ_ONLY,c.compatibility()); assertTrue(c.readable()); assertFalse(c.writable()); assertNull(c.code()); assertTrue(BlueprintVersion.canRead(f,v)); assertFalse(BlueprintVersion.canWrite(f,v)); }
    private static void assertTooNew(BlueprintFormat f,int v) { var c=BlueprintVersion.classify(f,v); assertEquals(BlueprintVersion.Compatibility.TOO_NEW,c.compatibility()); assertFalse(c.readable()); assertFalse(c.writable()); assertEquals("RTS-BLD-010",c.code()); }
    private static void assertUnsupported(BlueprintFormat f,int v) { var c=BlueprintVersion.classify(f,v); assertEquals(BlueprintVersion.Compatibility.UNSUPPORTED,c.compatibility()); assertFalse(c.readable()); assertFalse(c.writable()); assertEquals("RTS-BLD-008",c.code()); }
}
