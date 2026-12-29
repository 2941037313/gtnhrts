package com.gtnhrts.building.topdown.client.screen.blueprint;

import org.junit.jupiter.api.Test;

import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BlueprintLibraryWorkflowTest {
    @Test
    void staleScanCannotBringBackDeletedEntry() {
        BlueprintLibraryRepository repo = new BlueprintLibraryRepository();
        BlueprintEntry a = BlueprintEntry.error(Paths.get("a.nbt"), "a.nbt", "invalid");
        assertTrue(repo.publish(repo.copyEntries(), Collections.singletonList(a)));
        List<BlueprintEntry> snapshot = repo.copyEntries();
        repo.remove(a);
        assertFalse(repo.publish(snapshot, snapshot));
        assertTrue(repo.isEmpty());
        assertEquals(1, snapshot.size());
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
    }

    @Test
    void placeholderCannotPinOrReportASuccessfulRotation() {
        BlueprintEntry invalid = BlueprintEntry.error(Paths.get("bad.nbt"), "bad.nbt", "invalid");
        BlueprintPlacementSession session = new BlueprintPlacementSession(
                () -> invalid, (status, key, detail) -> {});
        assertFalse(session.hasSelection());
        assertFalse(session.rotateY(1));
        assertFalse(session.confirmPinnedPreview());
        assertEquals(0, session.yRotationSteps());
    }
}
