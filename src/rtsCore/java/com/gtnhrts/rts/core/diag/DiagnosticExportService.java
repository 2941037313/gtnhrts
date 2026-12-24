package com.gtnhrts.rts.core.diag;

import java.nio.file.Path;

public interface DiagnosticExportService {
    ExportResult export(Path targetZip);
}
