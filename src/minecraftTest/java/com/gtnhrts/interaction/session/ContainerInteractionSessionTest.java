package com.gtnhrts.interaction.session;

import com.gtnhrts.interaction.IInteractionSession;
import com.gtnhrts.interaction.InteractionFailure;
import com.gtnhrts.interaction.InteractionResult;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.interaction.open.IBlockOpener;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ContainerInteractionSessionTest {
    private static final BlockPos3 CHEST_POS = new BlockPos3(1, 64, 2);
    private static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot");

    private static Container fakeWindow() {
        Container c = new Container() {
            @Override
            public boolean canInteractWith(EntityPlayer player) { return true; }
        };
        c.windowId = 7;
        return c;
    }

    private static final class StubOpener implements IBlockOpener {
        int ticksUntilDone = 1;
        Container opened;
        InteractionFailure failCode;
        String failMsg = "";
        boolean canceled;

        @Override
        public Status tick(Minecraft mc) {
            if (--ticksUntilDone > 0) return Status.RUNNING;
            return failCode != null ? Status.FAILED : Status.OPENED;
        }

        @Override public Container openedContainer(Minecraft mc) { return opened; }
        @Override public InteractionFailure failure() { return failCode; }
        @Override public String failureDetail() { return failMsg; }
        @Override public String statusText() { return "opening"; }
        @Override public void cancel(Minecraft mc) { canceled = true; }
    }

    private static final class StubRuntime implements ContainerInteractionSession.RuntimeBridge {
        boolean windowValid = true;
        boolean waitingSync = false;
        boolean unsettledReceipts = false;
        boolean cursorHasItem = false;
        boolean closedCalled = false;

        @Override public boolean isWindowStillValid(Minecraft mc, Container expected) { return windowValid; }
        @Override public boolean isWaitingWindowSync(Container window) { return waitingSync; }
        @Override public boolean hasUnsettledReceipts() { return unsettledReceipts; }
        @Override public boolean hasCursorItem(Minecraft mc) { return cursorHasItem; }
        @Override public boolean tickClicks(Minecraft mc, GuiClickDriver clicks) { return clicks.tick(mc); }
        @Override public void closeWindowSafely(Minecraft mc) { closedCalled = true; }
    }

    @Test
    void fullHappyPathProgressesThroughAllSixPhasesAndClosesWindow() {
        var opener = new StubOpener();
        opener.opened = fakeWindow();
        var runtime = new StubRuntime();
        runtime.waitingSync = true;
        boolean[] readyCalled = {false};

        ContainerInteractionScript script = new ContainerInteractionScript() {
            @Override
            public void onWindowReady(Minecraft mc, Container window, GuiClickDriver clicks) {
                readyCalled[0] = true;
            }

            @Override
            public StepState tickOpen(Minecraft mc, Container window, GuiClickDriver clicks) {
                return StepState.COMPLETE;
            }

            @Override
            public InteractionResult buildSuccessResult(BlockPos3 targetPos) {
                return InteractionResult.success(targetPos).took(IRON, 16).build();
            }
        };

        var session = new ContainerInteractionSession(CHEST_POS, opener, script, runtime, 10, 10);
        assertEquals(ContainerInteractionSession.Phase.OPENING, session.phase());

        assertEquals(IInteractionSession.State.RUNNING, session.tick(null));
        assertEquals(ContainerInteractionSession.Phase.WAITING_SYNC, session.phase());

        // Still syncing for 1 tick
        assertEquals(IInteractionSession.State.RUNNING, session.tick(null));
        assertEquals(ContainerInteractionSession.Phase.WAITING_SYNC, session.phase());

        // Sync finishes -> OPERATING
        runtime.waitingSync = false;
        assertEquals(IInteractionSession.State.RUNNING, session.tick(null));
        assertTrue(readyCalled[0]);
        assertEquals(ContainerInteractionSession.Phase.OPERATING, session.phase());

        // Script completes -> SETTLING_RECEIPTS
        assertEquals(IInteractionSession.State.RUNNING, session.tick(null));
        assertEquals(ContainerInteractionSession.Phase.SETTLING_RECEIPTS, session.phase());

        // Receipts clear -> CLOSING
        assertEquals(IInteractionSession.State.RUNNING, session.tick(null));
        assertEquals(ContainerInteractionSession.Phase.CLOSING, session.phase());

        // Window closes -> FINISHED
        assertEquals(IInteractionSession.State.FINISHED, session.tick(null));
        assertTrue(runtime.closedCalled);
        assertNotNull(session.result());
        assertTrue(session.result().isOk());
        assertEquals(16, session.result().itemsTakenFromTarget().get(IRON));
    }

    @Test
    void receiptHoldTransitionsCleanlyToReceiptUncertainWithoutClosingWindow() {
        var opener = new StubOpener();
        opener.opened = fakeWindow();
        var runtime = new StubRuntime();

        ContainerInteractionScript script = new ContainerInteractionScript() {
            @Override
            public StepState tickOpen(Minecraft mc, Container window, GuiClickDriver clicks) {
                throw new ClickReceipts.Hold("服务器重同步后槽位不符");
            }

            @Override
            public InteractionResult buildSuccessResult(BlockPos3 targetPos) {
                throw new AssertionError("Should not build success result");
            }
        };

        var session = new ContainerInteractionSession(CHEST_POS, opener, script, runtime, 10, 10);
        session.tick(null); // OPENING -> WAITING_SYNC
        session.tick(null); // WAITING_SYNC -> OPERATING
        assertEquals(IInteractionSession.State.FINISHED, session.tick(null));
        assertFalse(session.result().isOk());
        assertEquals(InteractionFailure.RECEIPT_UNCERTAIN, session.result().failure());
        assertTrue(session.result().failure().requiresManualCheck());
        assertFalse(runtime.closedCalled, "Must not auto-close window when receipt is uncertain");
    }

    @Test
    void cursorItemLeftAfterSettlingReportsCursorStuckAndKeepsWindowOpen() {
        var opener = new StubOpener();
        opener.opened = fakeWindow();
        var runtime = new StubRuntime();
        runtime.cursorHasItem = true;

        ContainerInteractionScript script = new ContainerInteractionScript() {
            @Override public StepState tickOpen(Minecraft mc, Container window, GuiClickDriver clicks) { return StepState.COMPLETE; }
            @Override public InteractionResult buildSuccessResult(BlockPos3 targetPos) { return InteractionResult.success(targetPos).build(); }
        };

        var session = new ContainerInteractionSession(CHEST_POS, opener, script, runtime, 10, 10);
        session.tick(null); // -> WAITING_SYNC
        session.tick(null); // -> OPERATING
        session.tick(null); // -> SETTLING_RECEIPTS
        assertEquals(IInteractionSession.State.FINISHED, session.tick(null));
        assertEquals(InteractionFailure.CURSOR_STUCK, session.result().failure());
        assertFalse(runtime.closedCalled);
    }

    @Test
    void windowSyncTimeoutFailsWithRetryableOpenTimeout() {
        var opener = new StubOpener();
        opener.opened = fakeWindow();
        var runtime = new StubRuntime();
        runtime.waitingSync = true;

        ContainerInteractionScript script = new ContainerInteractionScript() {
            @Override public StepState tickOpen(Minecraft mc, Container window, GuiClickDriver clicks) { return StepState.COMPLETE; }
            @Override public InteractionResult buildSuccessResult(BlockPos3 targetPos) { return InteractionResult.success(targetPos).build(); }
        };

        var session = new ContainerInteractionSession(CHEST_POS, opener, script, runtime, 2, 10);
        session.tick(null); // OPENING -> WAITING_SYNC
        assertEquals(IInteractionSession.State.RUNNING, session.tick(null)); // tick 1
        assertEquals(IInteractionSession.State.FINISHED, session.tick(null)); // tick 2 -> timeout
        assertEquals(InteractionFailure.OPEN_TIMEOUT, session.result().failure());
        assertTrue(session.result().failure().retryable());
        assertTrue(runtime.closedCalled);
    }

    @Test
    void targetInvalidatedMidPendingTransferEscalatesToReceiptUncertainWithoutClosing() {
        var opener = new StubOpener();
        opener.opened = fakeWindow();
        var runtime = new StubRuntime();
        boolean[] targetValid = {true};
        boolean[] pendingTransfer = {true};

        ContainerInteractionScript script = new ContainerInteractionScript() {
            @Override public boolean isTargetStillValid(Minecraft mc, Container window) { return targetValid[0]; }
            @Override public boolean hasPendingTransfer() { return pendingTransfer[0]; }
            @Override public StepState tickOpen(Minecraft mc, Container window, GuiClickDriver clicks) { return StepState.CONTINUE; }
            @Override public InteractionResult buildSuccessResult(BlockPos3 targetPos) { return InteractionResult.success(targetPos).build(); }
        };

        var session = new ContainerInteractionSession(CHEST_POS, opener, script, runtime, 10, 10);
        session.tick(null); // OPENING -> WAITING_SYNC
        session.tick(null); // WAITING_SYNC -> OPERATING
        targetValid[0] = false;
        assertEquals(IInteractionSession.State.FINISHED, session.tick(null));
        assertEquals(InteractionFailure.RECEIPT_UNCERTAIN, session.result().failure());
        assertTrue(session.result().failure().requiresManualCheck());
        assertFalse(runtime.closedCalled);
    }

    @Test
    void prepareCloseCanWaitMultipleTicksBeforeClosingWindow() {
        var opener = new StubOpener();
        opener.opened = fakeWindow();
        var runtime = new StubRuntime();
        int[] closeWaits = {2};

        ContainerInteractionScript script = new ContainerInteractionScript() {
            @Override public StepState tickOpen(Minecraft mc, Container window, GuiClickDriver clicks) { return StepState.COMPLETE; }
            @Override
            public StepState prepareClose(Minecraft mc, Container window, GuiClickDriver clicks) {
                return --closeWaits[0] > 0 ? StepState.CONTINUE : StepState.COMPLETE;
            }
            @Override public InteractionResult buildSuccessResult(BlockPos3 targetPos) { return InteractionResult.success(targetPos).build(); }
        };

        var session = new ContainerInteractionSession(CHEST_POS, opener, script, runtime, 10, 10);
        session.tick(null); // OPENING -> WAITING_SYNC
        session.tick(null); // WAITING_SYNC -> OPERATING
        session.tick(null); // OPERATING -> SETTLING_RECEIPTS
        session.tick(null); // SETTLING_RECEIPTS -> CLOSING
        assertEquals(ContainerInteractionSession.Phase.CLOSING, session.phase());
        assertEquals(IInteractionSession.State.RUNNING, session.tick(null)); // prepareClose returns CONTINUE
        assertFalse(runtime.closedCalled);
        assertEquals(IInteractionSession.State.FINISHED, session.tick(null)); // prepareClose returns COMPLETE
        assertTrue(runtime.closedCalled);
        assertTrue(session.result().isOk());
    }

    @Test
    void customClickDispatchHookCanConsumeTicksAndCancelNotifiesScript() {
        var opener = new StubOpener();
        opener.opened = fakeWindow();
        var runtime = new StubRuntime();
        int[] tickOpenCalls = {0};
        boolean[] cancelNotified = {false};

        ContainerInteractionScript script = new ContainerInteractionScript() {
            @Override
            public ClickDispatch handlePendingClicks(Minecraft mc, Container window, GuiClickDriver clicks) {
                return ClickDispatch.CONSUMED;
            }
            @Override
            public StepState tickOpen(Minecraft mc, Container window, GuiClickDriver clicks) {
                tickOpenCalls[0]++;
                return StepState.COMPLETE;
            }
            @Override public void onCancel(Minecraft mc) { cancelNotified[0] = true; }
            @Override public InteractionResult buildSuccessResult(BlockPos3 targetPos) { return InteractionResult.success(targetPos).build(); }
        };

        var session = new ContainerInteractionSession(CHEST_POS, opener, script, runtime, 10, 10);
        session.tick(null); // -> WAITING_SYNC
        session.tick(null); // -> OPERATING
        assertEquals(IInteractionSession.State.RUNNING, session.tick(null));
        assertEquals(0, tickOpenCalls[0], "CONSUMED click dispatch must pause tickOpen for that tick");

        session.cancel(null);
        assertTrue(cancelNotified[0]);
        assertEquals(InteractionFailure.CANCELED, session.result().failure());
        assertTrue(runtime.closedCalled);
    }

    private ContainerInteractionSession newSession(StubRuntime runtime, boolean finishWithCooldown) {
        var opener = new StubOpener();
        opener.opened = fakeWindow();
        var script = new ContainerInteractionScript() {
            @Override public StepState tickOpen(Minecraft mc, Container window, GuiClickDriver clicks) {
                if (finishWithCooldown) clicks.setCooldown(2);
                return StepState.COMPLETE;
            }
            @Override public InteractionResult buildSuccessResult(BlockPos3 targetPos) {
                return InteractionResult.success(targetPos).build();
            }
        };
        var session = new ContainerInteractionSession(CHEST_POS, opener, script, runtime, 10, 10);
        session.tick(null);
        session.tick(null);
        assertEquals(ContainerInteractionSession.Phase.OPERATING, session.phase());
        return session;
    }

    @Test void immediateDispatchRechecksWindowAndReceiptsAfterTheScriptQueues() {
        for (int mode = 0; mode < 4; mode++) {
            var opener = new StubOpener();
            opener.opened = fakeWindow();
            var runtime = new StubRuntime();
            int scenario = mode;
            var script = new ContainerInteractionScript() {
                @Override public StepState tickOpen(Minecraft mc, Container window, GuiClickDriver clicks) {
                    clicks.enqueueLeftClick(window, 0);
                    if (scenario == 1) runtime.unsettledReceipts = true;
                    if (scenario == 2) clicks.setCooldown(1);
                    if (scenario == 3) window.windowId++;
                    return StepState.CONTINUE;
                }
                @Override public InteractionResult buildSuccessResult(BlockPos3 targetPos) {
                    return InteractionResult.success(targetPos).build();
                }
            };
            var session = new ContainerInteractionSession(CHEST_POS, opener, script, runtime, 10, 10);
            session.tick(null);
            session.tick(null);
            session.tick(null);
            if (mode == 1 || mode == 2) {
                assertTrue(session.clicks().hasQueuedOps());
                assertEquals(ContainerInteractionSession.Phase.OPERATING, session.phase());
            } else {
                // Without a client an attempted dispatch fails immediately. A changed window aborts before it.
                assertEquals(InteractionFailure.RECEIPT_UNCERTAIN, session.result().failure());
                assertEquals(mode == 0, session.result().detail().contains("dispatch aborted"));
            }
        }
    }

    @Test void normalAndFinalCooldownDoNotCountAsFailedClicks() {
        var runtime = new StubRuntime();
        var session = newSession(runtime, true);
        session.clicks().setCooldown(2);
        for (int i = 0; i < 2; i++) assertEquals(IInteractionSession.State.RUNNING, session.tick(null));
        assertTrue(session.clicks().isIdle());
        session.tick(null);
        assertEquals(ContainerInteractionSession.Phase.SETTLING_RECEIPTS, session.phase());
        for (int i = 0; i < 4; i++) session.tick(null);
        assertTrue(session.result().isOk());
        assertTrue(runtime.closedCalled);
    }

    @Test void queuedClickSurvivesCooldownButActualDispatchFailureStillStops() {
        var session = newSession(new StubRuntime(), false);
        session.clicks().enqueueLeftClick(session.window(), 0);
        session.clicks().setCooldown(1);
        assertEquals(IInteractionSession.State.RUNNING, session.tick(null));
        assertTrue(session.clicks().hasQueuedOps());
        // No Minecraft client is attached, so a real dispatch must fail.
        assertEquals(IInteractionSession.State.FINISHED, session.tick(null));
        assertEquals(InteractionFailure.RECEIPT_UNCERTAIN, session.result().failure());
    }

    @Test void cancelDoesNotCloseAReplacementWindowOrReusedWindowObject() {
        var runtime = new StubRuntime();
        var session = newSession(runtime, false);
        runtime.windowValid = false;
        session.cancel(null);
        assertFalse(runtime.closedCalled);
        assertEquals(InteractionFailure.CANCELED, session.result().failure());

        runtime.windowValid = true;
        session = newSession(runtime, false);
        session.window().windowId++;
        session.cancel(null);
        assertFalse(runtime.closedCalled);
    }
}
