package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.util.LinkedHashMap;
import java.util.Map;

/** P010 diagnostic adapter with the frozen whitelist: code/action/dimension/revision/source/occupancyKind/ownerRef/counts. */
public final class SafetyDiagnostics {
    private SafetyDiagnostics() { }
    public static void emit(DiagnosticSink sink, String operationId, SafetyVerdict verdict, SafetyAction action, int dimension,
            String occupancyKind, String ownerRef, int counts) {
        if (sink == null || verdict == null) return;
        LinkedHashMap<String,String> f = new LinkedHashMap<>();
        f.put("code", verdict.code()); f.put("action", action == null ? "UNKNOWN" : action.name());
        f.put("dimension", Integer.toString(dimension)); f.put("revision", Long.toString(verdict.checkedRevision()));
        if (verdict.source() != null) f.put("source", verdict.source().name());
        if (occupancyKind != null) f.put("occupancyKind", occupancyKind);
        if (ownerRef != null) f.put("ownerRef", ownerRef); f.put("counts", Integer.toString(counts));
        try { sink.emit(new DiagnosticEvent(0L,0L,"archcore.safety",verdict.code().isEmpty() ? "RTS-BLD-032" : verdict.code(),
                verdict.allowed() ? Severity.INFO : Severity.ERROR, operationId == null ? "safety" : operationId, "safety", f, null, null)); }
        catch (Throwable ignored) { }
    }
}
