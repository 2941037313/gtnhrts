package com.gtnhrts.rts.automation.storage.flow;

import com.gtnhrts.rts.api.storage.TransferPlan;
import com.gtnhrts.rts.api.storage.TransferReceipt;
import com.gtnhrts.rts.api.storage.TransferResult;
import com.gtnhrts.rts.automation.storage.transfer.TransferExecutor;
import com.gtnhrts.rts.automation.storage.transfer.TransferRun;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Narrow execution port over P042 TransferExecutor for P043 tests and wiring. P043 never
 * clicks/opens windows; the runner owns all plan/step execution and receipts.
 */
public interface TransferStepRunner {
    Object start(TransferPlan plan, long tick);

    void advance(Object run, long tick);

    List<TransferReceipt> receipts(Object run);

    Optional<TransferResult> result(Object run);

    TransferResult cancel(Object run, String reasonKey, long tick);

    /** Production adapter to P042; injected executor/ports remain caller-owned. */
    static TransferStepRunner forExecutor(TransferExecutor executor) {
        Objects.requireNonNull(executor, "executor");
        return new TransferStepRunner() {
            @Override
            public Object start(TransferPlan plan, long tick) {
                return executor.start(plan, tick);
            }

            @Override
            public void advance(Object run, long tick) {
                run(run, executor).advance(tick);
            }

            @Override
            public List<TransferReceipt> receipts(Object run) {
                return run(run, executor).receipts();
            }

            @Override
            public Optional<TransferResult> result(Object run) {
                return run(run, executor).result();
            }

            @Override
            public TransferResult cancel(Object run, String reasonKey, long tick) {
                return run(run, executor).cancel(reasonKey, tick);
            }

            private TransferRun run(Object handle, TransferExecutor owner) {
                if (!(handle instanceof TransferRun transferRun)) {
                    throw new IllegalArgumentException("unknown P042 transfer run handle");
                }
                return transferRun;
            }
        };
    }
}
