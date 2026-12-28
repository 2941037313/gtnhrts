package com.gtnhrts.rts.ui.page.build;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

/** P112 read-only multiblock guide placeholders/acceptance; no MM/NBT/world/input implementation. */
final class MmGuideTest {
    private static BuildPage.BuildData withGuide(MmGuideView.Guide guide) {
        BuildPage.BuildData base = BlueprintLibraryTest.sampleData();
        return new BuildPage.BuildData(base.blueprints(), base.projections(), base.routings(), base.plans(), guide);
    }

    @Test
    void absentOrUnsupportedGuideShowsExplicitPlaceholderAndNeverFormed() {
        BlueprintLibraryTest.Fx absent = new BlueprintLibraryTest.Fx(() -> withGuide(MmGuideView.Guide.absent()));
        absent.page.viewState().setTab(BuildTabs.BUILD);
        absent.page.persistState();
        String absentScene = BlueprintLibraryTest.sceneText(absent.scene(1280, 720));
        assertTrue(absentScene.contains("rts.ui.build.mm.detected"));
        assertFalse(absentScene.contains("FORMED"));
        MmGuideView.Guide unsupported = new MmGuideView.Guide(true, false, false, List.of("step-1"),
                List.of("check-1"), "FORMED", false, 1L);
        BlueprintLibraryTest.Fx bad = new BlueprintLibraryTest.Fx(() -> withGuide(unsupported));
        bad.page.viewState().setTab(BuildTabs.BUILD);
        bad.page.persistState();
        String unsupportedScene = BlueprintLibraryTest.sceneText(bad.scene(1280, 720));
        assertTrue(unsupportedScene.contains("rts.ui.build.mm.unsupported"));
        assertFalse(unsupportedScene.contains("FORMED"), "unsupported guide never proves formation");
    }

    @Test
    void readOnlyGuideStepsChecksOnlyShowFormedAfterConfirmedAcceptance() {
        MmGuideView.Guide pendingAcceptance = new MmGuideView.Guide(true, true, true,
                List.of("guide:place", "guide:build"), List.of("guide:check"), "FORMED", false, 2L);
        BlueprintLibraryTest.Fx f = new BlueprintLibraryTest.Fx(() -> withGuide(pendingAcceptance));
        f.page.viewState().setTab(BuildTabs.BUILD);
        f.page.persistState();
        String scene = BlueprintLibraryTest.sceneText(f.scene(1280, 720));
        assertTrue(scene.contains("rts.ui.build.mm.readonly"));
        assertTrue(scene.contains("rts.ui.build.mm.steps"));
        assertTrue(scene.contains("rts.ui.build.mm.confirm"));
        assertFalse(scene.contains("FORMED"), "unconfirmed acceptance is never shown as formed");
        int before = f.bus.calls;
        f.page.input().handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE,
                new com.gtnhrts.rts.api.ui.UiInputEvent(com.gtnhrts.rts.api.ui.UiInputKind.KEY_DOWN, 1, '\0', 0, 0,
                        0, 0, 0, false, ""), null);
        assertEquals(before, f.bus.calls, "read-only guide never emits commands or world/NBT input");

        MmGuideView.Guide accepted = new MmGuideView.Guide(true, true, true,
                List.of("guide:place"), List.of("guide:check"), "FORMED", true, 3L);
        BlueprintLibraryTest.Fx formed = new BlueprintLibraryTest.Fx(() -> withGuide(accepted));
        formed.page.viewState().setTab(BuildTabs.BUILD);
        formed.page.persistState();
        String formedScene = BlueprintLibraryTest.sceneText(formed.scene(1280, 720));
        assertTrue(formedScene.contains("FORMED"), "confirmed acceptance may render the read-only state");
        assertThrows(IllegalArgumentException.class, () -> new MmGuideView.Guide(true, true, true, List.of(),
                List.of(), "PENDING", true, 0L));
    }
}
