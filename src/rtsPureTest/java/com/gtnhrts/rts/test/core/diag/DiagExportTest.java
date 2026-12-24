package com.gtnhrts.rts.test.core.diag;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.core.diag.*;
import com.gtnhrts.rts.core.log.NioLogFileOps;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;

final class DiagExportTest {
    @Test
    void boundedRingExportIsReopenableDeterministicAndFailsClosed() throws Exception {
        Path base = Files.createTempDirectory("rts-p010-export-");
        Path logs = base.resolve("logs");
        Path data = base.resolve("config/gtnhrts/r2");
        Clock clock = Clock.fixed(Instant.parse("2026-12-23T15:20:00Z"), ZoneOffset.UTC);
        NioLogFileOps ops = new NioLogFileOps();
        Redactor redactor = new Redactor();
        DiagnosticService service = new DiagnosticService(logs, clock, redactor, ops, "session-1", 3);
        for (int i = 1; i <= 5; i++) {
            service.emit(new DiagnosticEvent(0, 0, "core", "RTS-TEST-" + i, i == 4 ? Severity.ERROR : Severity.INFO,
                    null, "", Map.of("index", String.valueOf(i)), null, null));
        }
        service.emit(new DiagnosticEvent(0, 0, "core", "", Severity.INFO, null, "", Map.of(), null, null));
        service.emit(new DiagnosticEvent(0, 0, "core", "RTS-X", Severity.INFO, null, "", Map.of("bad key", "v"), null, null));
        List<DiagnosticEvent> ring = service.events();
        assertEquals(3, ring.size());
        assertEquals(List.of(4L, 5L, 6L), ring.stream().map(DiagnosticEvent::seq).toList());
        assertEquals(3, service.droppedCount());
        assertEquals(1, service.rejectedCount());
        assertEquals(clock.millis(), ring.get(0).atMs());
        assertEquals("session-1", ring.get(0).sessionId());

        ExportEnvironment env = new ExportEnvironment("0.2.0.0", List.of("global"), 7L,
                Map.of("rts.ai.apiKey", "sk-live-secret", "rts.core.log.level", "INFO"),
                List.of(new ModuleExport("core", "1.0.0", ModuleState.ENABLED, null, List.of())));
        DiagnosticExporter exporter = new DiagnosticExporter(service, redactor, clock, ops, data, () -> env);
        Path first = base.resolve("out/first.zip");
        ExportResult ok = exporter.export(first);
        assertTrue(ok.accepted(), ok.toString());
        assertNull(ok.code());
        assertEquals(6, ok.entries());
        assertEquals(3, ok.events());
        assertEquals(1, ok.failures());
        assertEquals(Files.size(first), ok.bytes());
        assertEquals(64, ok.sha256().length());
        Path second = base.resolve("out/second.zip");
        assertTrue(exporter.export(second).accepted());
        assertArrayEquals(Files.readAllBytes(first), Files.readAllBytes(second));
        try (ZipFile zip = new ZipFile(first.toFile(), StandardCharsets.UTF_8)) {
            List<String> names = zip.stream().map(ZipEntry::getName).toList();
            assertEquals(List.of("version.json", "events.jsonl", "failures.jsonl", "config.json", "modules.json", "manifest.json"), names);
            String manifest = new String(zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes(), StandardCharsets.UTF_8);
            String events = new String(zip.getInputStream(zip.getEntry("events.jsonl")).readAllBytes(), StandardCharsets.UTF_8);
            String failures = new String(zip.getInputStream(zip.getEntry("failures.jsonl")).readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(3, events.lines().count());
            assertEquals(1, failures.lines().count());
            assertTrue(manifest.contains("\"formatVersion\":1"));
            assertTrue(manifest.contains("\"redactionLevel\":\"STRICT\""));
            assertTrue(manifest.contains("\"generatedAt\":\"2026-12-23T15:20:00Z\""));
            assertTrue(manifest.contains("\"bytes\":"));
            for (String name : names.subList(0, 5)) {
                byte[] bytes = zip.getInputStream(zip.getEntry(name)).readAllBytes();
                String hash = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
                assertTrue(manifest.contains("\"sha256\":\"" + hash + "\""));
                assertTrue(manifest.contains("\"name\":\"" + name + "\""));
                assertFalse(new String(bytes, StandardCharsets.UTF_8).contains("sk-live-secret"));
            }
        }
        long timestamp = Files.getLastModifiedTime(first).toMillis();
        ExportResult exists = exporter.export(first);
        assertFalse(exists.accepted());
        assertEquals("RTS-UI-009", exists.code());
        assertNull(exists.sha256());
        assertEquals(0, exists.bytes());
        assertEquals(timestamp, Files.getLastModifiedTime(first).toMillis());
        ExportResult inside = exporter.export(data.resolve("leak.zip"));
        assertFalse(inside.accepted());
        assertFalse(Files.exists(data.resolve("leak.zip")));
        Redactor broken = new Redactor() {
            @Override public DiagnosticEvent redactEvent(DiagnosticEvent raw, long seq, long atMs, String session) {
                throw new IllegalStateException("forced redaction failure");
            }
        };
        Path rejected = base.resolve("rejected.zip");
        ExportResult failClosed = new DiagnosticExporter(service, broken, clock, ops, data, () -> env).export(rejected);
        assertFalse(failClosed.accepted());
        assertEquals("RTS-DIAG-002", failClosed.code());
        assertNull(failClosed.sha256());
        assertFalse(Files.exists(rejected));
        service.close();
        service.close();
        assertEquals(3, service.events().size());
    }
}
