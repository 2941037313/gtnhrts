package com.gtnhrts.rts.ui.page.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

final class StorageCatalogTest {
    @Test
    void catalogDisplaysAvailabilityWithoutGuessingAndFiltersByReadOnlyFields() {
        StorageTestFixture f = new StorageTestFixture();
        f.refresh();
        assertEquals(3, f.catalogView.visible(f.state).size());
        assertEquals("", StorageCatalogView.availabilityKey(f.catalogView.find("storage:drawer")));
        assertEquals("rts.ui.storage.catalog.unknown",
                StorageCatalogView.availabilityKey(f.catalogView.find("storage:chest")));
        assertEquals("rts.ui.storage.catalog.unavailable",
                StorageCatalogView.availabilityKey(f.catalogView.find("storage:mod")));
        f.state.setFilter(StorageViewState.FILTER_SOURCE, "drawer", 0L);
        assertEquals(List.of("storage:drawer"), f.catalogView.visible(f.state).stream().map(StorageCatalogView.Entry::key).toList());
        f.state.setFilter(StorageViewState.FILTER_SOURCE, "", 0L);
        f.state.setFilter(StorageViewState.FILTER_AVAILABILITY, "UNKNOWN", 0L);
        assertEquals(List.of("storage:chest"), f.catalogView.visible(f.state).stream().map(StorageCatalogView.Entry::key).toList());
        f.state.setFilter(StorageViewState.FILTER_AVAILABILITY, "", 0L);
        f.state.setFilter(StorageViewState.FILTER_CONFIDENCE, "CONFIRMED", 0L);
        assertEquals(List.of("storage:drawer"), f.catalogView.visible(f.state).stream().map(StorageCatalogView.Entry::key).toList());
        f.state.setFilter(StorageViewState.FILTER_CONFIDENCE, "", 0L);
        f.state.setFilter(StorageViewState.FILTER_QUERY, "missing-mod", 0L);
        // The query matches key/source/scope only, never invented fields.
        assertTrue(f.catalogView.visible(f.state).isEmpty());
        f.state.setFilter(StorageViewState.FILTER_QUERY, "", 0L);
        f.state.select(StorageViewState.SELECT_CATALOG, "storage:drawer", 0L);
        assertEquals("storage:drawer", f.state.selectedCatalogKey());
        assertEquals("", f.catalogView.placeholderKey());

        f.catalogSnapshot = new StorageCatalogView.Snapshot("r2", List.of(
                new StorageCatalogView.Entry("storage:chest", "chest", "warehouse",
                        StorageCatalogView.Availability.UNKNOWN, "OBSERVED", true, "")), true, "");
        f.refresh();
        assertEquals("", f.state.selectedCatalogKey(), "disappeared catalog selection is cleared");
        assertTrue(f.page.catalogView().visible(f.state).stream().noneMatch(e -> e.key().equals("storage:drawer")));
    }

    @Test
    void unavailableUnknownAndMissingModStayPlaceholdersNeverZeroOrEmptySuccess() {
        StorageTestFixture f = new StorageTestFixture();
        f.state.select(StorageViewState.SELECT_CATALOG, "storage:drawer", 0L);
        f.catalogSnapshot = new StorageCatalogView.Snapshot("r2", f.catalogSnapshot.entries(), false,
                "rts.ui.storage.catalog.unavailable");
        f.refresh();
        assertTrue(f.catalogView.unavailable());
        assertTrue(f.catalogView.visible(f.state).isEmpty());
        assertEquals("rts.ui.storage.catalog.unavailable", f.catalogView.placeholderKey());
        assertEquals("", f.state.selectedCatalogKey());
        List<String> text = f.renderText(StorageTabs.CATALOG, 480, 270);
        assertTrue(text.contains("rts.ui.storage.catalog.unavailable"));
        assertTrue(text.stream().noneMatch(s -> s.contains("0 items")));

        f.catalogSnapshot = new StorageCatalogView.Snapshot("r3", List.of(
                new StorageCatalogView.Entry("storage:mod", "mod-storage", "warehouse",
                        StorageCatalogView.Availability.MISSING_MOD, "UNKNOWN", false, "")), true, "");
        f.refresh();
        assertFalse(f.catalogView.unavailable());
        assertEquals(1, f.catalogView.visible(f.state).size());
        assertTrue(f.catalogView.visible(f.state).get(0).readOnly() == false);
        assertEquals("rts.ui.storage.catalog.unavailable",
                StorageCatalogView.availabilityKey(f.catalogView.visible(f.state).get(0)));
    }

    @Test
    void workspaceSelectionAndPermissionFactsAreNeverInferred() {
        StorageTestFixture f = new StorageTestFixture();
        f.refresh();
        f.state.select(StorageViewState.SELECT_WORKSPACE, "ws-a", 0L);
        assertEquals("ws-a", f.workspaceView.selected(f.state).id());
        assertEquals(StoragePermissionView.Status.ALLOWED,
                f.permissionView.statusFor("ws-a", StoragePage.PERM_WORKSPACE_MANAGE));
        assertTrue(f.permissionView.allows("ws-a", StoragePage.PERM_WORKSPACE_MANAGE));
        assertTrue(f.page.canInvoke("ws-a", StoragePage.PERM_WORKSPACE_MANAGE));
        assertEquals(StoragePermissionView.Status.DENIED,
                f.permissionView.statusFor("ws-b", StoragePage.PERM_WORKSPACE_MANAGE));
        assertFalse(f.permissionView.allows("ws-b", StoragePage.PERM_WORKSPACE_MANAGE));
        assertFalse(f.page.canInvoke("ws-b", StoragePage.PERM_WORKSPACE_MANAGE));
        // Absent permission key is unknown, never allowed.
        assertEquals(StoragePermissionView.Status.UNKNOWN, f.permissionView.statusFor("ws-a", "unknown.permission"));
        assertFalse(f.permissionView.allows("ws-a", "unknown.permission"));
        assertFalse(f.page.canInvoke("ws-hidden", StoragePage.PERM_WORKSPACE_MANAGE));

        f.permissionSnapshot = new StoragePermissionView.Snapshot("r2", List.of(
                new StoragePermissionView.Permission("p1", "ws-a", "team", StoragePage.PERM_WORKSPACE_MANAGE,
                        StoragePermissionView.Status.ALLOWED, "", false, true, true),
                new StoragePermissionView.Permission("p2", "ws-a", "team", StoragePage.PERM_REGION_MANAGE,
                        StoragePermissionView.Status.ALLOWED, "policy", true, true, true)
        ), true);
        f.refresh();
        assertEquals(StoragePermissionView.Status.UNKNOWN,
                f.permissionView.statusFor("ws-a", StoragePage.PERM_WORKSPACE_MANAGE),
                "allowed with missing source is unknown, never default allow");
        assertFalse(f.permissionView.allows("ws-a", StoragePage.PERM_REGION_MANAGE),
                "pending permission is not allowed");
        assertFalse(f.page.canInvoke("ws-a", StoragePage.PERM_WORKSPACE_MANAGE));
        assertEquals("rts.ui.storage.permission.unknown",
                StoragePermissionView.permissionStatusKey(f.permissionView.find("ws-a", "team", StoragePage.PERM_WORKSPACE_MANAGE)));

        f.workspaceSnapshot = new StorageWorkspaceView.Snapshot("r3", List.of(), "", true);
        f.refresh();
        assertEquals("", f.state.selectedWorkspaceId(), "unreadable/disappeared workspace selection cleared");
        f.state.select(StorageViewState.SELECT_WORKSPACE, "ws-a", 0L);
        assertTrue(f.page.workspaceView().visible(f.state).stream().noneMatch(w -> !w.readable()));
        List<String> hiddenText = f.renderText(StorageTabs.WORKSPACE, 1200, 600);
        assertTrue(hiddenText.contains("rts.ui.storage.workspace.none"));
    }

    @Test
    void pageStateAndDraftStoreMirrorSurvivesReopenAndCorruptPortFallsBackSafely() {
        StorageViewState.MemoryPort port = new StorageViewState.MemoryPort();
        StorageViewState first = new StorageViewState(port);
        first.setTab(StorageTabs.POLICY);
        first.setFilter(StorageViewState.FILTER_SOURCE, "drawer", 1L);
        first.setFilter(StorageViewState.FILTER_QUERY, "iron", 1L);
        first.select(StorageViewState.SELECT_WORKSPACE, "ws-a", 1L);
        first.select(StorageViewState.SELECT_REGION, "region-home", 1L);
        first.toggleCollapsed("policy.lists");
        first.setScrollAnchor("region-home");
        first.setDraft(StorageViewState.DRAFT_RENAME, "Renamed draft", 1L);
        StorageViewState reopened = new StorageViewState(port);
        assertFalse(reopened.degraded());
        assertEquals(StorageTabs.POLICY, reopened.activeTab());
        assertEquals("drawer", reopened.filter(StorageViewState.FILTER_SOURCE));
        assertEquals("iron", reopened.filter(StorageViewState.FILTER_QUERY));
        assertEquals("ws-a", reopened.selectedWorkspaceId());
        assertEquals("region-home", reopened.selectedRegionId());
        assertTrue(reopened.collapsed("policy.lists"));
        assertEquals("region-home", reopened.scrollAnchor());
        assertEquals("Renamed draft", reopened.draft(StorageViewState.DRAFT_RENAME));

        StorageViewState.StatePort broken = new StorageViewState.StatePort() {
            @Override public String read(String key) { throw new IllegalStateException("damaged ui-state"); }
            @Override public void write(String key, String value, long tick) { throw new IllegalStateException("readonly"); }
        };
        StorageViewState fallback = new StorageViewState(broken);
        assertTrue(fallback.degraded());
        assertEquals(StorageTabs.CATALOG, fallback.activeTab());
        assertEquals("", fallback.filter(StorageViewState.FILTER_SOURCE));
        assertTrue(fallback.drafts().isEmpty());
        fallback.setTab(StorageTabs.LINE);
        fallback.setDraft(StorageViewState.DRAFT_RENAME, "still local", 0L);
        assertEquals(StorageTabs.LINE, fallback.activeTab(), "write failures do not break the local page");
        assertEquals("still local", fallback.draft(StorageViewState.DRAFT_RENAME));
    }
}
