package com.gtnhrts.rts.architect.structure;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.archcore.structure.ControllerErrorKind;
import org.junit.jupiter.api.Test;

final class ControllerErrorMapperTest {
    @Test
    void knownFixtureIdsMapByVersionAndUnknownValuesStayUnknown() {
        assertEquals(ControllerErrorKind.NONE, ControllerErrorMapper.map(0, "5.09.46.0"));
        assertEquals(ControllerErrorKind.STRUCTURE_MISSING, ControllerErrorMapper.map(1, "5.09.46.0"));
        assertEquals(ControllerErrorKind.STRUCTURE_MISMATCH, ControllerErrorMapper.map(2, "5.09.46.0"));
        assertEquals(ControllerErrorKind.MAINTENANCE, ControllerErrorMapper.map(3, "5.09.46.0"));
        assertEquals(ControllerErrorKind.STRUCTURE_MISSING, ControllerErrorMapper.map(1, "5.09.45.2"));
        for (int raw : new int[]{-1, 4, 99, Integer.MIN_VALUE}) {
            assertEquals(ControllerErrorKind.UNKNOWN, ControllerErrorMapper.map(raw, "5.09.46.0"));
            assertEquals(ControllerErrorKind.UNKNOWN, ControllerErrorMapper.map(raw, "9.9.9"));
        }
        assertEquals(ControllerErrorKind.UNKNOWN, ControllerErrorMapper.map(1, "9.9.9"));
        assertEquals(ControllerErrorKind.UNKNOWN, ControllerErrorMapper.map(1, null));
        assertEquals(ControllerErrorKind.NONE, ControllerErrorMapper.map(0, "unverified-version"));
    }

    @Test
    void onlyFrozenVersionsAreSupported() {
        assertTrue(ControllerErrorMapper.SUPPORTED_GT_VERSIONS.contains("5.09.46.0"));
        assertFalse(ControllerErrorMapper.SUPPORTED_GT_VERSIONS.contains("9.9.9"));
        assertEquals(2, ControllerErrorMapper.SUPPORTED_GT_VERSIONS.size());
        assertEquals(2, ControllerErrorMapper.RAW_STRUCTURE_MISMATCH);
    }
}
