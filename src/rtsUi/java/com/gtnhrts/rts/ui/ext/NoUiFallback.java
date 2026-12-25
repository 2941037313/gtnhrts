package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.diag.*;
import java.util.Map;

/** Report-only fallback for missing/unavailable backend; never registers or intercepts core input. */
public final class NoUiFallback {
    public static final String CODE = "RTS-UI-001";
    public static final String MESSAGE_KEY = "rts.ui.ext.backend.unavailable";
    private final String reason;
    private final boolean reported;
    private NoUiFallback(String reason, boolean reported) { this.reason = reason; this.reported = reported; }
    public static NoUiFallback report(DiagnosticSink sink, String reason) {
        String safe = reason == null || reason.isBlank() ? "backendMissing" : reason;
        boolean reported = false;
        if (sink != null) {
            try { sink.emit(new DiagnosticEvent(0L, 0L, "ui.ext", CODE, Severity.WARN, MESSAGE_KEY, "ui-ext",
                    Map.of("reason", safe), null, null)); reported = true; }
            catch (RuntimeException ignored) { }
        }
        return new NoUiFallback(safe, reported);
    }
    public String code() { return CODE; }
    public String reason() { return reason; }
    public String messageKey() { return MESSAGE_KEY; }
    public boolean reported() { return reported; }
    public boolean available() { return false; }
    @Override public String toString() { return "NoUiFallback[" + reason + "]"; }
}
