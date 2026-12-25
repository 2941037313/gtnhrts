package com.gtnhrts.rts.addons.devtools;
import com.gtnhrts.rts.core.replay.*;
import java.util.*;

/** Pure command parser for `/rts2 dev ...`; no Forge registration or world mutation in this package. */
public final class DevtoolsCommand {
    public record Result(boolean accepted, boolean confirmationRequired, String code, String messageKey, String output) {
        public Result { code = code == null ? "" : code; messageKey = messageKey == null ? "" : messageKey; output = output == null ? "" : output; }
    }
    private final DevtoolsModule module; private final ReplayController replay;
    public DevtoolsCommand(DevtoolsModule module) { this.module = Objects.requireNonNull(module, "module"); this.replay = new ReplayController(module); }
    public Result execute(String... args) {
        if (args == null || args.length == 0) return new Result(false, false, "USAGE", "rts.devtools.usage", "");
        if (!module.enabled()) return new Result(false, false, "DEVTOOLS_DISABLED", "rts.devtools.disabled", "");
        String sub = args[0];
        switch (sub) {
            case "record": return new Result(true, false, "RECORDING", "rts.devtools.recording", "");
            case "stop": { module.disable(); return new Result(true, false, "STOPPED", "rts.devtools.stopped", ""); }
            case "export": {
                boolean confirmed = args.length > 1 && args[1].equals("confirm");
                if (!confirmed) return new Result(false, true, "CONFIRM_REQUIRED", "rts.devtools.export.confirm", "");
                try { return new Result(true, false, "EXPORTED", "rts.devtools.exported", replay.export("devtools-trace", true)); }
                catch (IllegalArgumentException tooLarge) { return new Result(false, false, "EXPORT_TOO_LARGE", "rts.devtools.export.tooLarge", ""); }
            }
            case "replay": {
                if (args.length < 2 || !args[1].matches("[A-Za-z0-9._-]{1,64}")) return new Result(false, false, "INVALID_SCENARIO", "rts.devtools.replay.invalid", "");
                ReplayPlayer.Result result = replay.replay("devtools-trace", new ReplayPlan(args[1], 1L, List.of(), 0L));
                return new Result(true, false, "REPLAYED", "rts.devtools.replayed", result.resultDigest());
            }
            case "fault": {
                if (args.length < 4) return new Result(false, false, "USAGE", "rts.devtools.fault.usage", "");
                try { FaultKind kind = FaultKind.valueOf(args[1]); int count = Integer.parseInt(args[3]); FaultInjector injector = new FaultInjector(List.of(new FaultSpec(0, kind, args[2], count))); return new Result(true, false, "FAULT_ARMED", "rts.devtools.fault.armed", injector.take(0, args[2]).map(Enum::name).orElse("NONE")); }
                catch (IllegalArgumentException invalid) { return new Result(false, false, "INVALID_FAULT", "rts.devtools.fault.invalid", ""); }
            }
            default: return new Result(false, false, "UNKNOWN_COMMAND", "rts.devtools.unknown", "");
        }
    }
}
