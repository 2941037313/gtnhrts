package com.gtnhrts.rts.api.module;

import com.gtnhrts.rts.api.config.ConfigService;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.ext.ExtensionRegistry;

public interface RtsContext {

    ModuleId moduleId();

    ServiceRegistry services();

    ConfigService config();

    DiagnosticSink diagnostics();

    ExtensionRegistry extensions();
}
