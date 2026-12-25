package com.gtnhrts.rts.test.ui.core.runtime;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.core.runtime.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class UiStatePersistenceTest {
    static final class MemStore implements UiStateRepository.SliceStore {
        final Map<String, UiStateSnapshot> values = new HashMap<>();
        final Map<String, String> versions = new HashMap<>();
        final Set<String> corrupt = new HashSet<>();
        int seq;
        boolean failSave;
        public UiStateRepository.SliceHandle handle(String name) {
            return new UiStateRepository.SliceHandle() {
                public Optional<UiStateRepository.Versioned> load() {
                    if (corrupt.contains(name)) throw new UiStateRepository.StoreFailure("RTS-DATA-001");
                    UiStateSnapshot value = values.get(name);
                    return value == null ? Optional.empty() : Optional.of(new UiStateRepository.Versioned(value, versions.get(name)));
                }
                public String save(UiStateSnapshot value, String expected) {
                    if (failSave) throw new UiStateRepository.StoreFailure("RTS-DATA-004");
                    if (!Objects.equals(expected, versions.get(name))) throw new UiStateRepository.StoreFailure("RTS-DATA-005");
                    String next = "v" + (++seq);
                    values.put(name, value); versions.put(name, next); return next;
                }
                public void close() { }
            };
        }
    }

    @Test void repositoryPersistsNewSlicesReloadCasUpdatesAndMapsFailuresToUi004() {
        MemStore store = new MemStore(); var sink = new UiInputRoutingTest.Sink();
        UiStateRepository repo = new UiStateRepository(store, ScopeId.global(), sink);
        PageId home = new PageId("home");
        PageState ps = new PageState(home, "tabA", Map.of("q", "x"), Set.of("sec"), "f1");
        ScrollState sc = new ScrollState(home, "list", 10, 50, 100, 150);
        DraftStore.DraftRecord dr = new DraftStore.DraftRecord(home, "name", "draft text", DraftState.FAILED, null, "RTS-UI-001", "rts.ui.runtime.outcomeUnknown", 12);
        UiStateSnapshot slice = UiStateSnapshot.page(ps, List.of(sc), List.of(dr));
        assertTrue(repo.save(UiStateSnapshot.navigation(home, List.of(new PageId("tasks")))));
        assertTrue(repo.save(slice));

        // A fresh repository can read the loaded slice and CAS-update it using the token returned by load.
        UiStateRepository repo2 = new UiStateRepository(store, ScopeId.global(), sink);
        var nav = repo2.load("navigation");
        assertTrue(nav.present()); assertEquals(home, nav.snapshot().currentPage()); assertEquals(List.of(new PageId("tasks")), nav.snapshot().backStack());
        assertEquals(slice, repo2.load("home").snapshot());
        UiStateSnapshot changed = UiStateSnapshot.page(new PageState(home, "tabB", Map.of(), Set.of(), ""), List.of(), List.of());
        assertTrue(repo2.save(changed), "reopen load token must permit CAS update");
        assertEquals(changed, new UiStateRepository(store, ScopeId.global(), sink).load("home").snapshot());
        assertEquals(changed, new UiStateRepository(store, ScopeId.global(), sink).load("home").snapshot());

        var bad = repo2.load("../bad"); assertTrue(bad.readOnly()); assertEquals("RTS-UI-004", bad.code()); assertEquals("RTS-UI-004", sink.events.get(sink.events.size() - 1).reasonCode());
        store.corrupt.add("tasks");
        var broke = repo2.load("tasks"); assertTrue(broke.readOnly()); assertEquals(PageState.defaults(new PageId("tasks")), broke.snapshot().pageState()); assertTrue(repo2.isReadOnly("tasks"));
        List<String> codes = sink.events.stream().map(DiagnosticEvent::reasonCode).toList();
        assertTrue(codes.contains("RTS-UI-004")); assertTrue(codes.contains("RTS-DATA-001")); assertFalse(repo2.save(broke.snapshot()));
        store.failSave = true;
        assertFalse(repo2.save(UiStateSnapshot.navigation(new PageId("home"), List.of())));
        assertEquals("RTS-UI-004", sink.events.get(sink.events.size() - 2).reasonCode()); assertEquals("RTS-DATA-004", sink.events.get(sink.events.size() - 1).reasonCode());
    }

    @Test void strictCodecRoundTripsAndRejectsUnknownOrMissingFields() {
        UiStateCodec codec = new UiStateCodec(); PageId p = new PageId("home");
        UiStateSnapshot v = UiStateSnapshot.page(new PageState(p, "t", Map.of("k", "v"), Set.of("c"), "f"),
                List.of(new ScrollState(p, "r", 1, 2, 3, 5)),
                List.of(new DraftStore.DraftRecord(p, "d", "txt", DraftState.SUBMITTING, "req", null, null, 7)));
        Json j = codec.encode(new EncodeContext("ui-state", "global"), v);
        assertEquals(v, codec.decode(new DecodeContext("ui-state", "global"), j)); assertEquals(1, codec.dataVersion());
        Map<String, Json> f = new LinkedHashMap<>(((Json.Obj) j).fields()); f.put("extra", new Json.Bool(true));
        assertThrows(DataCodecException.class, () -> codec.decode(new DecodeContext("k", "s"), new Json.Obj(f)));
        Map<String, Json> miss = new LinkedHashMap<>(((Json.Obj) j).fields()); miss.remove("drafts");
        assertThrows(DataCodecException.class, () -> codec.decode(new DecodeContext("k", "s"), new Json.Obj(miss)));
    }

    @Test void runtimeFlushAndReopenPreserveTabsFiltersCollapsedScrollDraftsAndSubmittingState() {
        MemStore store = new MemStore(); ScopeId scope = ScopeId.global(); var sink = new UiInputRoutingTest.Sink();
        UiRuntime r = new UiRuntime(UiRuntimeConfig.standard(), UiInputRoutingTest.SESSION, new UiStateRepository(store, scope, sink), sink);
        PageId home = new PageId("home");
        r.registerPage(new PageDescriptor(home, "k", null, 0, true)); r.openPage(home);
        r.pageState().setTab(home, "tab"); r.pageState().setFilter(home, "q", "v"); r.pageState().toggleCollapsed(home, "sec");
        r.measure(home, "list", 50, 200); r.scrollTo(home, "list", 99);
        r.editDraft(home, "d", "unsent", 1); assertTrue(r.beginDraftSubmit(home, "d", "req1", 2).isPresent()); assertTrue(r.flush());
        var sink2 = new UiInputRoutingTest.Sink();
        UiRuntime reopened = new UiRuntime(UiRuntimeConfig.standard(), UiInputRoutingTest.SESSION, new UiStateRepository(store, scope, sink2), sink2);
        reopened.registerPage(new PageDescriptor(home, "k", null, 0, true));
        PageState restored = reopened.pageState().state(home); assertEquals("tab", restored.activeTab()); assertEquals("v", restored.filters().get("q")); assertTrue(restored.collapsed().contains("sec"));
        assertEquals(99, reopened.scroll().find(home, "list").orElseThrow().offset());
        assertEquals(DraftState.SUBMITTING, reopened.drafts().find(home, "d").orElseThrow().state()); assertEquals("unsent", reopened.drafts().find(home, "d").orElseThrow().content());
        assertTrue(reopened.beginDraftSubmit(home, "d", "req2", 3).isEmpty());
        String before = r.revision(); r.updateSession(new SessionView("w2", 1, true, new UUID(2, 2), "p", true, 2));
        assertNotEquals(before, r.revision()); assertEquals(restored, reopened.pageState().state(home));
    }
}
