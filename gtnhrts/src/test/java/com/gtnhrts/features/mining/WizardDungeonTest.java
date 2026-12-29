package com.gtnhrts.features.mining;

import com.gtnhrts.features.mining.ExplorationIndex.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;
import java.util.Set;

import static com.gtnhrts.features.mining.ExplorationIndex.ENCHANT;
import static org.junit.jupiter.api.Assertions.*;

class WizardDungeonTest {
    @Test void regionsAndAttemptsFollowForgeAtNegativeCoordinates() {
        long seed = -1324188872331L;
        WizardDungeon dungeon = WizardDungeon.fromFrequency(16);
        assertEquals(51, dungeon.spacing());
        assertEquals(39, dungeon.range());
        Random region = new Random(-2L * 341873128712L - 132897987541L + seed + 10387312L);
        int cx = -102 + region.nextInt(39), cz = -51 + region.nextInt(39);
        var center = dungeon.center(seed, -2, -1);
        assertEquals(new WizardDungeon.Area(cx * 16 + 4, cz * 16 + 4), center);
        var attempts = new WizardDungeon.Attempts(seed, center);
        Random forge = new Random(seed);
        long a = forge.nextLong() >> 3, b = forge.nextLong() >> 3;
        forge.setSeed((a * cx + b * cz) ^ seed);
        for (int i = 0; i < 50; i++) {
            int radius = 40 + forge.nextInt(60);
            double angle = forge.nextDouble() * 2 * Math.PI;
            assertEquals(new WizardDungeon.Area(center.x() + (int) (radius * Math.cos(angle)),
                    center.z() + (int) (radius * Math.sin(angle))), attempts.next());
        }
        assertNull(attempts.next());
    }

    @Test void searchAreaIsNotATableAndMultipleHeightsAreDistinct() {
        Point area = new Point(ENCHANT, "地牢候选区", "巫师塔", -2, -8, Evidence.CANDIDATE);
        assertTrue(area.searchArea());
        assertFalse(area.knownHeight());
        Point table = new Point(ENCHANT, "地下附魔台", "巫师塔", -2, -8, Evidence.OBSERVED);
        var lower = table.at(-2, 30, -8);
        var upper = table.at(-2, 40, -8);
        assertFalse(lower.searchArea());
        assertTrue(upper.knownHeight());
        var results = ExplorationIndex.nearest(List.of(area, lower, upper, lower), false, "巫师塔",
                new Filter(Set.of(ENCHANT), Source.OBSERVED), 0, 0, 512);
        assertEquals(List.of(lower, upper), results);
        var goal = new Approach(upper.x(), upper.y(), upper.z());
        assertFalse(goal.isInGoal(-2, 85, -8));
        assertTrue(goal.isInGoal(-1, 40, -8));
        assertTrue(goal.heuristic(-2, 85, -8) > 0);
    }
}
