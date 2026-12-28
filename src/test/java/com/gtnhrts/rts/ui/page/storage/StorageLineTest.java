package com.gtnhrts.rts.ui.page.storage;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.LineMode;
import com.gtnhrts.rts.api.ui.UiCommand;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class StorageLineTest {
    private static UiCommand last(StorageTestFixture f) { return f.commands.get(f.commands.size() - 1); }
    private static void release(StorageTestFixture f, String revision) { f.actions.observeRevision(f.state, revision); }

    @Test
    void linesShowModeQueueAndExternalBindingsReadOnlyWithoutCoordinates() {
        StorageTestFixture f = new StorageTestFixture().refresh();
        List<StorageLineView.Line> lines = f.lineView.visible(f.state);
        assertEquals(List.of("line-proxy", "line-blackbox", "line-passive"),
                lines.stream().map(StorageLineView.Line::lineId).toList());
        assertEquals("rts.ui.storage.line.mode.proxy", StorageLineView.modeKey(LineMode.PROXY));
        assertEquals("rts.ui.storage.line.mode.blackbox", StorageLineView.modeKey(LineMode.BLACK_BOX));
        assertEquals("rts.ui.storage.line.mode.passive", StorageLineView.modeKey(LineMode.PASSIVE));
        assertTrue(lines.get(2).passive());
        assertTrue(StorageLineView.passiveObservationOnly(lines.get(2)));
        assertFalse(StorageLineView.passiveObservationOnly(lines.get(0)));
        StorageLineView.Line proxy = f.lineView.find("line-proxy");
        assertEquals(3, proxy.queue().entries());
        assertEquals(1, proxy.queue().confirmedDone());
        assertEquals(10, proxy.queue().targetCount());
        assertEquals("out-endpoint", proxy.bindings().get(0).endpointId());
        assertEquals("chest-ref-a", proxy.bindings().get(0).containerRef());
        assertEquals("", StorageLineView.bindingPlaceholder(proxy.bindings().get(0)));
        assertEquals("rts.ui.storage.line.unbound", StorageLineView.bindingPlaceholder(proxy.bindings().get(1)));
        assertEquals("rts.ui.storage.line.unbound", StorageLineView.bindingPlaceholder(null));
        assertTrue(f.lineView.find("line-blackbox").bindings().isEmpty());
        assertTrue(f.lineView.find("line-passive").queue().unknown());
        assertTrue(f.lineView.find("line-passive").queue().outputBlocked());

        f.state.setFilter(StorageViewState.FILTER_MODE, "PASSIVE", 0L);
        assertEquals(List.of("line-passive"),
                f.lineView.visible(f.state).stream().map(StorageLineView.Line::lineId).toList());
        f.state.setFilter(StorageViewState.FILTER_MODE, "BLACK_BOX", 0L);
        assertEquals(List.of("line-blackbox"),
                f.lineView.visible(f.state).stream().map(StorageLineView.Line::lineId).toList());
        f.state.setFilter(StorageViewState.FILTER_MODE, "", 0L);
        f.state.select(StorageViewState.SELECT_LINE, "line-proxy", 0L);
        List<String> text = f.renderText(StorageTabs.LINE, 1200, 600);
        assertTrue(text.stream().anyMatch(s -> s.contains("line-proxy") && s.contains("rts.ui.storage.line.mode.proxy")));
        assertTrue(text.stream().anyMatch(s -> s.contains("rts.ui.storage.line.unbound")));
        f.state.select(StorageViewState.SELECT_LINE, "line-passive", 0L);
        List<String> passiveText = f.renderText(StorageTabs.LINE, 1200, 600);
        assertTrue(passiveText.stream().anyMatch(s -> s.contains("rts.ui.storage.policy.passive")));
        assertTrue(passiveText.stream().anyMatch(s -> s.contains("rts.ui.storage.state.outcomeUnknown")));
        assertTrue(text.stream().noneMatch(s -> s.contains("pos=") || s.contains("GridPos") || s.contains("NBT")));
    }

    @Test
    void lineBindingChangesUseWhitelistedCommandsAndPendingNeverResends() {
        StorageTestFixture f = new StorageTestFixture().refresh();
        assertTrue(f.actions.line(f.state, "bind", "line-proxy", "out-endpoint-2", "chest-ref-c", null).submitted());
        UiCommand bind = last(f);
        assertEquals(StorageActions.LINE, bind.type());
        assertEquals(Map.of("action", "bind", "lineId", "line-proxy", "endpointId", "out-endpoint-2",
                "containerRef", "chest-ref-c"), bind.args());
        assertNull(bind.confirmToken());
        assertFalse(bind.dryRun());
        int count = f.commands.size();
        StorageActions.Outcome duplicate = f.actions.line(f.state, "bind", "line-proxy", "out-endpoint-2", "chest-ref-c", null);
        assertFalse(duplicate.submitted());
        assertEquals(StorageActions.CODE_UNCERTAIN, duplicate.code());
        assertEquals(count, f.commands.size(), "pending bind not resent");
        release(f, "r2");
        assertTrue(f.actions.line(f.state, "mode", "line-proxy", null, null, LineMode.PASSIVE).submitted());
        assertEquals(Map.of("action", "mode", "lineId", "line-proxy", "mode", "PASSIVE"), last(f).args());
        release(f, "r3");
        assertEquals(StorageActions.CODE_REJECTED,
                f.actions.line(f.state, "mode", "line-proxy", null, null, null).code());
        assertEquals(StorageActions.CODE_REJECTED,
                f.actions.line(f.state, "mode", "", null, null, LineMode.PROXY).code());
        assertEquals(StorageActions.CODE_REJECTED,
                f.actions.line(f.state, "bind", "line-proxy", "", "chest", null).code());
        assertEquals(StorageActions.CODE_REJECTED,
                f.actions.line(f.state, "bind", "line-proxy", "endpoint", "", null).code());
        assertEquals(StorageActions.CODE_REJECTED,
                f.actions.line(f.state, "collect", "line-proxy", null, null, null).code());
        assertTrue(f.commands.stream().allMatch(c -> c.type().equals(StorageActions.LINE)),
                "only storage.line commands are possible; no queue/collect/edit command type");
    }

    @Test
    void unbindRequiresConfirmationCancelSendsNothingAndFailureKeepsOriginalBinding() {
        StorageTestFixture f = new StorageTestFixture().refresh();
        int before = f.commands.size();
        StorageActions.Outcome wait = f.actions.line(f.state, "unbind", "line-proxy", null, null, null);
        assertTrue(wait.awaitingConfirmation());
        assertFalse(wait.submitted());
        assertEquals(before, f.commands.size());
        assertEquals(1, f.confirms.requests.size());
        assertEquals("rts.ui.storage.confirm.delete", f.confirms.requests.get(0).messageKey());
        f.actions.cancelConfirmation();
        assertEquals(before, f.commands.size(), "cancel never sends unbind");
        assertEquals(2, f.lineView.find("line-proxy").bindings().size(), "view binding remains until readback");

        StorageActions.Outcome wait2 = f.actions.line(f.state, "unbind", "line-proxy", null, null, null);
        f.confirms.approve(wait2.dialogId());
        StorageActions.Outcome confirmed = f.actions.pollConfirmation(f.state);
        assertTrue(confirmed.submitted());
        UiCommand unbind = last(f);
        assertEquals(Map.of("action", "unbind", "lineId", "line-proxy"), unbind.args());
        assertEquals(wait2.dialogId(), unbind.confirmToken());
        f.actions.pollConfirmation(f.state);
        assertEquals(before + 1, f.commands.size(), "confirmation only once");
        release(f, "r4");
        f.rejectNext("RTS-UI-003");
        int rejectedBefore = f.commands.size();
        StorageActions.Outcome rejected = f.actions.line(f.state, "bind", "line-proxy", "new-endpoint", "new-chest", null);
        assertFalse(rejected.submitted());
        assertEquals(StorageActions.CODE_REJECTED, rejected.code());
        assertEquals(rejectedBefore + 1, f.commands.size(), "rejected source still records its submitted attempt; no optimistic state");
        assertEquals(2, f.lineView.find("line-proxy").bindings().size(), "failed bind keeps original binding view");
        assertFalse(f.actions.anyPending(), "rejection releases pending for retry");
        release(f, "r5");
        f.acceptNext();
        assertTrue(f.actions.line(f.state, "mode", "line-blackbox", null, null, LineMode.PROXY).submitted());
        assertEquals("PROXY", last(f).args().get("mode"));
    }

    @Test
    void unavailableOrEmptyLinesUsePlaceholderAndNeverImplyZeroStockOrPrediction() {
        StorageTestFixture f = new StorageTestFixture().refresh();
        f.state.select(StorageViewState.SELECT_LINE, "line-proxy", 0L);
        f.lineSnapshot = new StorageLineView.Snapshot("r2", List.of(), false, "rts.ui.storage.catalog.unavailable");
        f.refresh();
        assertTrue(f.lineView.unavailable());
        assertEquals("rts.ui.storage.catalog.unavailable", f.lineView.placeholderKey());
        assertEquals("", f.state.selectedLineId());
        List<String> unavailable = f.renderText(StorageTabs.LINE, 480, 270);
        assertTrue(unavailable.contains("rts.ui.storage.catalog.unavailable"));
        f.lineSnapshot = new StorageLineView.Snapshot("r3", List.of(), true, "");
        f.refresh();
        assertFalse(f.lineView.unavailable());
        assertEquals("rts.ui.storage.empty.noLines", f.lineView.placeholderKey());
        assertTrue(f.renderText(StorageTabs.LINE, 480, 270).contains("rts.ui.storage.empty.noLines"));
        assertEquals(0, f.commands.size());
    }
}
