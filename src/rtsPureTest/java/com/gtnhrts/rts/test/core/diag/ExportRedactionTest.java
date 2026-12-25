package com.gtnhrts.rts.test.core.diag;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.core.diag.*;
import com.gtnhrts.rts.core.log.NioLogFileOps;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;

final class ExportRedactionTest {
    @Test
    void exportedEventsFailuresConfigAndModulesNeverContainRawSensitiveValues() throws Exception {
        Path base = Files.createTempDirectory("rts-p010-redact-");
        Clock clock = Clock.fixed(Instant.parse("2026-12-23T15:20:00Z"), ZoneOffset.UTC);
        NioLogFileOps ops = new NioLogFileOps();
        Redactor redactor = new Redactor();
        DiagnosticService service = new DiagnosticService(base.resolve("logs"), clock, redactor, ops, "session");
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("token", "Bearer top-secret-token");
        fields.put("secret_password", "hunter2-password");
        fields.put("provider_url", "https://api.provider.invalid:8443/v1");
        fields.put("player", "PrivatePlayer");
        fields.put("chat", "private chat");
        fields.put("seed", "987654321");
        fields.put("stack_ref", "C:\\Users\\private\\crash.log");
        fields.put("operation", "fetch");
        fields.put("player.name", "PrivateExportPlayer");
        fields.put("chat_message", "PrivateExportChat");
        fields.put("seed_words", "PrivateExportSeed");
        fields.put("api_key", "PrivateExportApiKey");
        fields.put("coords_x", "PrivateExportCoord");
        fields.put("server_name", "mc.private-export.example");
        fields.put("description", "mc.private-host.example");
        service.emit(new DiagnosticEvent(0, 0, "ai", "RTS-AI-007", Severity.ERROR, "op-1", "", fields,
                "java.lang.RuntimeException", "relative/stack.log"));
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("rts.ai.apiKey", "plain-api-key");
        config.put("rts.ai.httpToken", "bearer-token-2");
        config.put("rts.ai.providerUrl", "https://private.example.com");
        config.put("rts.ai.server_name", "mc.private-export.example");
        config.put("rts.ai.nested", new LinkedHashMap<>(Map.of("hostname", "nested.private-export.example", "label", "kept")));
        List<ModuleExport> modules = List.of(new ModuleExport("ai", "1.0", com.gtnhrts.rts.api.module.ModuleState.FAILED,
                "RTS-MOD-007", List.of("optional-mod")));
        ExportEnvironment env = new ExportEnvironment("0.2.0.0", List.of("global"), 1L, config, modules);
        Path target = base.resolve("redacted.zip");
        ExportResult result = new DiagnosticExporter(service, redactor, clock, ops, base.resolve("data"), () -> env).export(target);
        assertTrue(result.accepted());
        try (ZipFile zip = new ZipFile(target.toFile(), StandardCharsets.UTF_8)) {
            for (String name : new String[] {"version.json", "events.jsonl", "failures.jsonl", "config.json", "modules.json", "manifest.json"}) {
                String content = new String(zip.getInputStream(zip.getEntry(name)).readAllBytes(), StandardCharsets.UTF_8);
                for (String raw : List.of("top-secret-token", "hunter2-password", "api.provider.invalid", "PrivatePlayer",
                        "private chat", "987654321", "C:\\\\Users", "plain-api-key", "bearer-token-2", "private.example.com",
                        "PrivateExportPlayer", "PrivateExportChat", "PrivateExportSeed", "PrivateExportApiKey", "PrivateExportCoord",
                        "private-export.example", "private-host.example", "nested.private-export.example")) {
                    assertFalse(content.contains(raw), name + " leaked " + raw);
                }
            }
            String failures = new String(zip.getInputStream(zip.getEntry("failures.jsonl")).readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(failures.contains("\"reasonCode\":\"RTS-AI-007\""));
            assertTrue(failures.contains("\"exceptionClass\":\"java.lang.RuntimeException\""));
            assertTrue(failures.contains("\"***\""));
            String configContent = new String(zip.getInputStream(zip.getEntry("config.json")).readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(configContent.contains("\"label\":\"kept\""), "benign nested value survives export");
        }
    }
}
