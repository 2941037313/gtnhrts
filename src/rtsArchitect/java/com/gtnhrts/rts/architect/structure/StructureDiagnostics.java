package com.gtnhrts.rts.architect.structure;

import com.gtnhrts.rts.api.build.FormationIssue;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.archcore.structure.ControllerErrorKind;
import java.util.*;

/** Sanitized P010 event projection: only ids/versions/counts/codes, coordinates omitted by default. */
public record StructureDiagnostics(String templateId, String machineId, String state, ControllerErrorKind errorKind,
        int rawErrorCode, int missing, int mismatch, int unknown, long revision, String gtVersion,
        String structureLibVersion, List<FormationIssue> issues) {
    public StructureDiagnostics {
        templateId = templateId == null ? "" : templateId; machineId = machineId == null ? "" : machineId;
        state = state == null ? "" : state;
        Objects.requireNonNull(errorKind, "errorKind");
        gtVersion = gtVersion == null ? "" : gtVersion; structureLibVersion = structureLibVersion == null ? "" : structureLibVersion;
        issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
    }
    public void emit(DiagnosticSink sink, long seq, long atMs, String sessionId) {
        Objects.requireNonNull(sink, "sink");
        LinkedHashMap<String, String> fields = new LinkedHashMap<>();
        fields.put("templateId", templateId); fields.put("machineId", machineId); fields.put("state", state);
        fields.put("errorKind", errorKind.name()); fields.put("rawErrorCode", Integer.toString(rawErrorCode));
        fields.put("missing", Integer.toString(missing)); fields.put("mismatch", Integer.toString(mismatch));
        fields.put("unknown", Integer.toString(unknown)); fields.put("revision", Long.toString(revision));
        fields.put("gtVersion", gtVersion); fields.put("structureLibVersion", structureLibVersion);
        sink.emit(new DiagnosticEvent(seq, atMs, "architect-structure", "RTS-STR-VALIDATION", Severity.INFO,
                "", sessionId == null ? "" : sessionId, fields, "", ""));
    }
}
