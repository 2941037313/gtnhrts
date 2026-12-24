package com.gtnhrts.rts.api.diag;

public interface DiagnosticSink {

    void emit(DiagnosticEvent event);
}
