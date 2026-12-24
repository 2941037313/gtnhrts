package com.gtnhrts.rts.api.migrate;

import com.gtnhrts.rts.api.diag.Severity;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public record ImportDiagnostic(String code, Severity severity, String messageKey, String sourceFile,
        String recordKey, Map<String, String> args) {
    public ImportDiagnostic {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(messageKey, "messageKey");
        args = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(args, "args")));
    }
    public static ImportDiagnostic error(String code, String messageKey, String sourceFile, String detail) {
        return new ImportDiagnostic(code, Severity.ERROR, messageKey, sourceFile, null,
                detail == null ? Map.of() : Map.of("detail", detail));
    }
    public static ImportDiagnostic warn(String code, String messageKey, String sourceFile, String detail) {
        return new ImportDiagnostic(code, Severity.WARN, messageKey, sourceFile, null,
                detail == null ? Map.of() : Map.of("detail", detail));
    }
}
