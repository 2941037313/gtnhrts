package com.gtnhrts.rts.ui.page.build;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import org.junit.jupiter.api.Test;

final class PreviewControlsTest {
    @Test void previewOnlyHostExposesNoLibraryWritesAndSendsOnlyIdentifiers() {
        BuildPage.BuildSource source = new BuildPage.BuildSource() {
            @Override public BuildPage.BuildData read() { return BlueprintLibraryTest.sampleData(); }
            @Override public boolean previewEnabled() { return true; }
        };
        var f = new BlueprintLibraryTest.Fx(source, null, false);
        f.scene(480, 270);
        assertTrue(f.click("build:blueprint-row:bp-1").handled());
        f.scene(480, 270);
        assertTrue(f.page.hitRegions().stream().noneMatch(r -> r.id().startsWith("build:blueprint-action:")));
        f.page.activate("build:preview:start:bp-2");
        assertEquals(0, f.bus.calls);
        assertTrue(f.click("build:preview:start:bp-1").handled());
        assertEquals("build.project", f.bus.last.name());
        assertEquals(Map.of("action", "start", "blueprintId", "bp-1", "anchorRef", "crosshair"), f.bus.last.args());
        assertTrue(f.click("build:tab:projection").handled());
        f.scene(480, 270);
        assertTrue(f.click("build:preview:rotate:proj-1").handled());
        assertEquals(Map.of("action", "start", "blueprintId", "bp-1", "anchorRef", "rotate", "projectionId", "proj-1"),
                f.bus.last.args());
        assertTrue(f.click("build:preview:stop:proj-1").handled());
        assertEquals(Map.of("action", "stop", "projectionId", "proj-1"), f.bus.last.args());
        assertEquals(3, f.bus.calls);
    }
}
