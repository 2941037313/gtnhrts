package com.gtnhrts.rts.architect.projection;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.archcore.projection.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ProjectionPaletteTest {
    @Test
    void frozenArgbTableCoversSixStatesAndStaleOverrideForEveryState() {
        assertEquals(0x8022CC55, ProjectionPalette.argb(ProjectionStatus.PLACEABLE, false));
        assertEquals(0x60A0A0A0, ProjectionPalette.argb(ProjectionStatus.ALREADY_MATCHED, false));
        assertEquals(0x80FFCC33, ProjectionPalette.argb(ProjectionStatus.MISSING_MATERIAL, false));
        assertEquals(0x80FF4444, ProjectionPalette.argb(ProjectionStatus.BLOCKED, false));
        assertEquals(0x80FF8800, ProjectionPalette.argb(ProjectionStatus.CONFIG_MISMATCH, false));
        assertEquals(0x40FFFFFF, ProjectionPalette.argb(ProjectionStatus.OUT_OF_RANGE, false));
        assertEquals(0x80AA5555, ProjectionPalette.staleArgb());
        Set<Integer> colors = new HashSet<>();
        for (ProjectionStatus status : ProjectionStatus.values()) {
            colors.add(ProjectionPalette.argb(status, false));
            assertEquals(ProjectionPalette.STALE, ProjectionPalette.argb(status, true));
            assertEquals(ProjectionPalette.staleArgb(), ProjectionPalette.argb(status, true));
        }
        assertEquals(6, colors.size());
        assertEquals(0x80, (ProjectionPalette.argb(ProjectionStatus.PLACEABLE, false) >>> 24) & 0xFF);
        assertEquals(0x60, (ProjectionPalette.argb(ProjectionStatus.ALREADY_MATCHED, false) >>> 24) & 0xFF);
        assertEquals(0x40, (ProjectionPalette.argb(ProjectionStatus.OUT_OF_RANGE, false) >>> 24) & 0xFF);
        assertEquals(0x80, (ProjectionPalette.staleArgb() >>> 24) & 0xFF);
    }

    @Test
    void geometryFacesUseOnlyPaletteColorsStaleOverridesAllAndSwitchesOnlyHideTwoStates() {
        List<GridPos> positions = List.of(new GridPos(0, 0, 2), new GridPos(2, 0, 2), new GridPos(-2, 0, 2),
                new GridPos(0, 0, 4), new GridPos(2, 0, 4), new GridPos(-2, 0, 4));
        Map<ProjectionStatus, ProjectionReason> reasons = new EnumMap<>(ProjectionStatus.class);
        reasons.put(ProjectionStatus.PLACEABLE, ProjectionReason.ACTIONABLE);
        reasons.put(ProjectionStatus.ALREADY_MATCHED, ProjectionReason.ALREADY_MATCHED);
        reasons.put(ProjectionStatus.MISSING_MATERIAL, ProjectionReason.MISSING_MATERIAL);
        reasons.put(ProjectionStatus.BLOCKED, ProjectionReason.TARGET_OCCUPIED);
        reasons.put(ProjectionStatus.CONFIG_MISMATCH, ProjectionReason.CONFIG_MISMATCH);
        reasons.put(ProjectionStatus.OUT_OF_RANGE, ProjectionReason.OUT_OF_RANGE);
        List<ProjectionCell> cells = new ArrayList<>();
        ProjectionStatus[] statuses = ProjectionStatus.values();
        for (int i = 0; i < statuses.length; i++)
            cells.add(ProjectionFramePlannerTest.cell(positions.get(i), statuses[i], reasons.get(statuses[i])));
        ProjectionModel fresh = ProjectionFramePlannerTest.model("mh-palette", 0, 7L, false, cells);
        Map<GridPos, ProjectionRenderCache.CachedCell> geometry = ProjectionFramePlanner.buildGeometry(fresh);
        assertEquals(6, geometry.size());
        for (ProjectionCell cell : cells) {
            ProjectionRenderCache.CachedCell cached = geometry.get(cell.target());
            assertEquals(cell.target(), cached.target());
            assertEquals(6, cached.faces().size());
            for (int i = 0; i < Face.values().length; i++) {
                ProjectionFace face = cached.faces().get(i);
                assertEquals(Face.values()[i], face.face());
                assertEquals(cell.target(), face.target());
                assertEquals(cell.status(), face.status());
                assertEquals(ProjectionPalette.argb(cell.status(), false), face.argb());
                assertEquals(((face.argb() >>> 24) & 0xFF) / 255.0f, face.alpha(), 1e-7f);
            }
        }
        ProjectionModel stale = ProjectionFramePlannerTest.model("mh-palette-stale", 0, 7L, true, cells);
        Map<GridPos, ProjectionRenderCache.CachedCell> staleGeometry = ProjectionFramePlanner.buildGeometry(stale);
        for (ProjectionCell cell : cells) {
            for (ProjectionFace face : staleGeometry.get(cell.target()).faces()) {
                assertEquals(ProjectionPalette.STALE, face.argb());
                assertEquals(cell.status(), face.status());
                assertEquals(0x80 / 255.0f, face.alpha(), 1e-7f);
            }
        }
        ProjectionRenderConfig hiddenMatchedAndRange = new ProjectionRenderConfig(100, 1000, -1, 4, 65536, false, false);
        ProjectionCamera cam = ProjectionFramePlannerTest.frontCamera();
        ProjectionRenderBatch filtered = new ProjectionFramePlanner().plan(fresh, cam, hiddenMatchedAndRange,
                ProjectionFramePlannerTest.key(fresh, hiddenMatchedAndRange, 0), ProjectionFrameCursor.initial(),
                new ProjectionRenderCache());
        Set<ProjectionStatus> drawn = new HashSet<>();
        for (ProjectionFace face : filtered.faces()) drawn.add(face.status());
        assertEquals(Set.of(ProjectionStatus.PLACEABLE, ProjectionStatus.MISSING_MATERIAL, ProjectionStatus.BLOCKED,
                ProjectionStatus.CONFIG_MISMATCH), drawn);
        ProjectionRenderConfig showAll = new ProjectionRenderConfig(100, 1000, -1, 4, 65536, true, true);
        ProjectionRenderBatch all = new ProjectionFramePlanner().plan(fresh, cam, showAll,
                ProjectionFramePlannerTest.key(fresh, showAll, 0), ProjectionFrameCursor.initial(), new ProjectionRenderCache());
        Set<ProjectionStatus> allDrawn = new HashSet<>();
        for (ProjectionFace face : all.faces()) {
            allDrawn.add(face.status());
            assertEquals(ProjectionPalette.argb(face.status(), false), face.argb());
        }
        assertEquals(EnumSet.allOf(ProjectionStatus.class), allDrawn);
        ProjectionRenderBatch staleBatch = new ProjectionFramePlanner().plan(stale, cam, showAll,
                ProjectionFramePlannerTest.key(stale, showAll, 0), ProjectionFrameCursor.initial(), new ProjectionRenderCache());
        assertTrue(staleBatch.stats().stale());
        assertFalse(staleBatch.faces().isEmpty());
        assertTrue(staleBatch.faces().stream().allMatch(f -> f.argb() == ProjectionPalette.staleArgb()));
        assertTrue(staleBatch.faces().stream().allMatch(f -> f.alpha() == 0x80 / 255.0f));
        // A single cell never contributes more than the six canonical faces.
        assertTrue(staleBatch.faces().size() <= stale.cells().size() * 6);
    }
}
