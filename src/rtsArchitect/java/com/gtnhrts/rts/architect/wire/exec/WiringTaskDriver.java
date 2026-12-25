package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;
import com.gtnhrts.rts.api.build.ProtectionPolicy;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.wire.WiringRouter;
import com.gtnhrts.rts.api.world.WorldQuery;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** C01 architect.wire driver; main-thread callbacks only, no scheduler/timers/threads of its own. */
public final class WiringTaskDriver implements TaskDriver {
    private final WiringRouter router;
    private final WireTypeCatalog catalog;
    private final WorldQuery query;
    private final ProtectionPolicy protection;
    private final WireMaterialPort materials;
    private final WireLoadVerifier loadVerifier;
    private final WireSignalReader signals;
    private final LinkedHashMap<TaskId, WiringExecutor> executions = new LinkedHashMap<>();

    public WiringTaskDriver(WiringRouter router, WireTypeCatalog catalog, WorldQuery query,
            ProtectionPolicy protection, WireMaterialPort materials, WireLoadVerifier loadVerifier,
            WireSignalReader signals) {
        this.router = Objects.requireNonNull(router, "router");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.query = Objects.requireNonNull(query, "query");
        this.protection = Objects.requireNonNull(protection, "protection");
        this.materials = Objects.requireNonNull(materials, "materials");
        this.loadVerifier = Objects.requireNonNull(loadVerifier, "loadVerifier");
        this.signals = Objects.requireNonNull(signals, "signals");
    }
    @Override public TaskKind kind() { return WiringTaskKinds.TASK_KIND; }
    public Optional<WiringExecutor> executor(TaskId id) { return Optional.ofNullable(executions.get(id)); }

    @Override public void onStart(TaskContext c) {
        Objects.requireNonNull(c, "context");
        if (executions.containsKey(c.taskId())) {
            c.fail(new TaskFailure(WireExecCodes.INVALID, WireExecMessages.PARTIAL,
                    Map.of("reason", "duplicate-active-wiring-task"), false));
            return;
        }
        WireExecRequest request;
        try {
            request = WireSpecCodec.decode(c.spec(), 0L);
        } catch (WireSpecCodec.Invalid invalid) {
            c.fail(new TaskFailure(invalid.code, WireExecMessages.PARTIAL,
                    Map.of("reason", "invalid-wiring-parameters"), false));
            return;
        }
        WiringExecutor executor = new WiringExecutor(router, catalog, query, protection, materials, loadVerifier,
                signals);
        executions.put(c.taskId(), executor);
        executor.start(c, request);
    }
    @Override public void onTick(TaskContext c) {
        WiringExecutor executor = executions.get(c.taskId());
        if (executor != null) executor.onTick(c);
    }
    @Override public void onInstructionResult(TaskContext c, InstructionResult r) {
        WiringExecutor executor = executions.get(c.taskId());
        if (executor != null) executor.onInstructionResult(c, r);
    }
    @Override public void onPause(TaskContext c) {
        WiringExecutor executor = executions.get(c.taskId());
        if (executor != null) executor.onPause();
    }
    @Override public void onResume(TaskContext c) {
        WiringExecutor executor = executions.get(c.taskId());
        if (executor != null) executor.onResume();
    }
    @Override public void onCancel(TaskContext c) {
        WiringExecutor executor = executions.get(c.taskId());
        if (executor != null) executor.onCancel(c);
    }
    @Override public void onRecover(TaskContext c, RecoveryReport report) {
        WiringExecutor executor = executions.get(c.taskId());
        if (executor == null) {
            WireExecRequest request;
            try {
                request = WireSpecCodec.decode(c.spec(), 0L);
            } catch (WireSpecCodec.Invalid invalid) {
                return;
            }
            executor = new WiringExecutor(router, catalog, query, protection, materials, loadVerifier, signals);
            executions.put(c.taskId(), executor);
            executor = executor.recoveryOnly(request);
        }
        WireExecReceipt receipt = executor.reconcile(c, report);
        if (receipt != null && WireExecOutcome.COMPLETED.name().equals(receipt.evidence().get("outcome"))) {
            c.complete();
        }
    }
}
