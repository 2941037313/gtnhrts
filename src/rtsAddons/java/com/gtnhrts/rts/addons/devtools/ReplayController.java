package com.gtnhrts.rts.addons.devtools;
import com.gtnhrts.rts.core.replay.*;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** Explicit export/replay orchestration; export requires confirmation and size cap, never uploads. */
public final class ReplayController {
    private final DevtoolsModule module; private final ReplayPlayer player; private final int maxExportBytes;
    public ReplayController(DevtoolsModule module) { this(module, new ReplayPlayer(), 1_048_576); }
    public ReplayController(DevtoolsModule module, ReplayPlayer player, int maxExportBytes) {
        this.module = Objects.requireNonNull(module, "module"); this.player = Objects.requireNonNull(player, "player");
        if (maxExportBytes <= 0) throw new IllegalArgumentException("invalid export cap"); this.maxExportBytes = maxExportBytes;
    }
    public String export(String traceId, boolean confirmed) {
        TraceRecorder recorder = module.recorder().orElseThrow(() -> new IllegalStateException("devtools-disabled"));
        if (!confirmed) throw new IllegalArgumentException("export-confirmation-required");
        String jsonl = recorder.snapshot(traceId).toJsonl();
        if (jsonl.getBytes(StandardCharsets.UTF_8).length > maxExportBytes) throw new IllegalArgumentException("export-too-large");
        return jsonl;
    }
    public ReplayPlayer.Result replay(String traceId, ReplayPlan plan) {
        TraceRecorder recorder = module.recorder().orElseThrow(() -> new IllegalStateException("devtools-disabled"));
        return player.replay(recorder.snapshot(traceId), plan);
    }
    public int maxExportBytes() { return maxExportBytes; }
}
