package com.gtnhrts.rts.ui.compat.nei;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class NeiBridgeTest {
    private static final class RecordingSink implements DiagnosticSink {
        final List<DiagnosticEvent> events = new ArrayList<>();

        @Override
        public void emit(DiagnosticEvent event) {
            events.add(event);
        }
    }

    private static NeiRecipeActions.Selection selection() {
        return new NeiRecipeActions.Selection("handler-1", 0, "recipe:1", "node:1",
                "item:out", "Output", NeiEntry.Kind.ITEM, 1L);
    }

    @Test
    void absentProbeHidesEveryEntryAndRecordsOnlyUnavailableDiagnostic() {
        RecordingSink sink = new RecordingSink();
        NeiBridge bridge = new NeiBridge(() -> NeiBridge.Detection.absent(), sink);

        assertFalse(bridge.available());
        assertEquals(NeiBridge.State.ABSENT, bridge.state());
        assertEquals("", bridge.version());
        assertEquals(1, sink.events.size());
        DiagnosticEvent event = sink.events.get(0);
        assertEquals(NeiBridge.CODE_NEI_UNAVAILABLE, event.reasonCode());
        assertEquals(Severity.INFO, event.severity());
        assertEquals(NeiBridge.MODULE_ID, event.moduleId());
        assertEquals(NeiBridge.PROBE_OPERATION, event.operationId());
        assertEquals("ABSENT", event.fields().get("state"));

        assertFalse(bridge.registerButton("r2.recipe", "rts.ui.nei.button.recipe"));
        assertTrue(bridge.buttons().isEmpty(), "absent NEI must not keep a registered button/listener");
        assertTrue(bridge.selectedRecipe().isEmpty());
        NeiFavorites.Snapshot favorites = bridge.readFavorites();
        assertEquals(NeiFavorites.SourceStatus.UNAVAILABLE, favorites.status());
        assertEquals("nei-unavailable", favorites.detailCode());
    }

    @Test
    void versionMismatchThrowsAndNullProbeAllFailClosedWithDiagnostic() {
        RecordingSink sink = new RecordingSink();
        NeiBridge old = new NeiBridge(() -> NeiBridge.Detection.available("2.7.9-GTNH"), sink);
        assertEquals(NeiBridge.State.INCOMPATIBLE, old.state());
        assertEquals("2.7.9-GTNH", old.version());
        assertEquals("version-unsupported", old.detailCode());
        assertEquals(Severity.WARN, sink.events.get(sink.events.size() - 1).severity());
        assertFalse(old.available());
        assertFalse(old.registerButton("x", "rts.ui.nei.button.recipe"));

        NeiBridge bootom = new NeiBridge(() -> {
            throw new IllegalStateException("reflection broke");
        }, new RecordingSink());
        assertEquals(NeiBridge.State.FAILED, bootom.state());
        assertTrue(bootom.detailCode().startsWith("probe-failed:"));
        assertFalse(bootom.available());
        assertNotNull(bootom.detection());

        NeiBridge empty = new NeiBridge(() -> null, new RecordingSink());
        assertEquals(NeiBridge.State.FAILED, empty.state());
        assertFalse(empty.available());
    }

    @Test
    void supportedVersionEnablesButtonsFavoritesAndSelectionAndClearsOnClose() {
        NeiFavorites.Snapshot snapshot = new NeiFavorites.Snapshot(NeiFavorites.SourceStatus.READY, "rev-7",
                List.of(NeiEntry.item("item:a", "A", 1L)), "");
        NeiFavorites favorites = new NeiFavorites(() -> snapshot);
        RecordingSink sink = new RecordingSink();
        NeiBridge bridge = new NeiBridge(() -> NeiBridge.Detection.available("2.8.171-GTNH"), sink,
                favorites, NeiBridgeTest::selection);

        assertTrue(bridge.available());
        assertEquals(NeiBridge.State.AVAILABLE, bridge.state());
        assertEquals("2.8.171-GTNH", bridge.version());
        assertTrue(sink.events.isEmpty(), "available NEI is not an error condition");
        assertTrue(bridge.registerButton("r2.recipe", "rts.ui.nei.button.recipe"));
        assertTrue(bridge.registerButton("r2.recipe", "rts.ui.nei.button.recipe"), "idempotent by id");
        assertEquals(1, bridge.buttons().size());
        assertEquals("r2.recipe", bridge.buttons().get(0).id());
        assertTrue(bridge.onNeiClosed());
        assertTrue(bridge.buttons().isEmpty());
        assertFalse(bridge.onNeiClosed());
        assertTrue(bridge.readFavorites().readable());
        assertEquals("rev-7", bridge.readFavorites().revision());
        assertEquals("recipe:1", bridge.selectedRecipe().orElseThrow().recipeKey());
    }

    @Test
    void versionGateAcceptsOnlySupportedFamily() {
        assertEquals(NeiBridge.State.AVAILABLE, NeiBridge.classifyVersion("2.8.171-GTNH").state());
        assertEquals(NeiBridge.State.AVAILABLE, NeiBridge.classifyVersion("2.8.1").state());
        assertFalse(NeiBridge.supportsVersion("2.9.0-GTNH"));
        assertFalse(NeiBridge.supportsVersion("1.8.171-GTNH"));
        assertFalse(NeiBridge.supportsVersion("2.8.171-GTNH-extra"));
        assertFalse(NeiBridge.supportsVersion(""));
        assertFalse(NeiBridge.supportsVersion(null));
        assertEquals("version-unreadable", NeiBridge.classifyVersion("").detailCode());
    }

    @Test
    void readFavoritesOnlyCallsReaderWhenAvailableAndContainsReaderFailures() {
        AtomicInteger calls = new AtomicInteger();
        NeiFavorites throwing = new NeiFavorites(() -> {
            calls.incrementAndGet();
            throw new IllegalStateException("reader down");
        });
        NeiBridge absent = new NeiBridge(() -> NeiBridge.Detection.absent(), new RecordingSink(),
                throwing, NeiBridgeTest::selection);
        assertEquals(NeiFavorites.SourceStatus.UNAVAILABLE, absent.readFavorites().status());
        assertEquals(0, calls.get(), "absent NEI must never touch the favorites port");
        assertTrue(absent.selectedRecipe().isEmpty());

        NeiBridge available = new NeiBridge(() -> NeiBridge.Detection.available("2.8.171-GTNH"),
                new RecordingSink(), throwing, null);
        assertEquals(NeiFavorites.SourceStatus.UNREADABLE, available.readFavorites().status());
        assertEquals(1, calls.get());
        assertEquals("read-failed", available.readFavorites().detailCode());
        assertTrue(available.selectedRecipe().isEmpty());
    }
}
