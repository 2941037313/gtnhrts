package com.gtnhrts.building.power;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** P1：PowerPortProbe 的零 MC 纯逻辑部分（GT 面元数据读取本身需实机验证）。 */
class PowerPortProbeTest {
    @Test
    void maskOfUsesForgeDirectionOrdinalBits() {
        boolean[] faces = new boolean[PowerDirs.COUNT];
        faces[PowerDirs.UP] = true;
        assertEquals(1 << PowerDirs.UP, PowerPortProbe.maskOf(faces));

        faces[PowerDirs.NORTH] = true;
        assertEquals((1 << PowerDirs.UP) | (1 << PowerDirs.NORTH), PowerPortProbe.maskOf(faces));

        for (int d = 0; d < PowerDirs.COUNT; d++) faces[d] = true;
        assertEquals(PowerDirs.ALL, PowerPortProbe.maskOf(faces));
    }

    @Test
    void unknownOrEmptyFacesFallBackToAllSix() {
        assertEquals(PowerDirs.ALL, PowerPortProbe.maskOf(new boolean[PowerDirs.COUNT]));
        assertEquals(PowerDirs.ALL, PowerPortProbe.maskOf(null));
        assertEquals(PowerDirs.ALL, PowerPortProbe.maskOf(new boolean[0]), "short arrays count as unknown");
    }

    @Test
    void shortArrayOnlyReadsPresentDirections() {
        boolean[] faces = new boolean[]{true, false, false}; // only DOWN
        assertEquals(1 << PowerDirs.DOWN, PowerPortProbe.maskOf(faces));
    }
}
