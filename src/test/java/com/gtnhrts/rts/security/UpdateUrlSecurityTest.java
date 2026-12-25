package com.gtnhrts.rts.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.ai.provider.ProviderConfig;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * P150 update/download and provider-URL boundary. P148/P149 are not present on the audited
 * baseline, so this class records (a) the absence of any updater/download-execute surface in R2
 * sources and (b) the URL rules enforced by the only R2 outbound HTTP provider client. It does
 * not claim a future update channel is certified.
 */
final class UpdateUrlSecurityTest {

    private static List<String> r2ProductionSources() throws IOException {
        List<String> relative = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(Path.of("src"))) {
            stream.filter(path -> path.toString().replace('\\', '/').matches("src/rts[^/]*/.*\\.java"))
                    .filter(path -> !path.toString().replace('\\', '/').matches("src/rts[^/]*Test/.*"))
                    .filter(path -> !path.toString().replace('\\', '/').contains("/rtsPureTest/"))
                    .filter(path -> !path.toString().replace('\\', '/').contains("/test/"))
                    .forEach(path -> relative.add(path.toString().replace('\\', '/')));
        }
        relative.sort(String::compareTo);
        assertFalse(relative.isEmpty(), "expected R2 source roots under src/rts*");
        return relative;
    }

    @Test
    void r2ProductionHasNoProcessExecutionOrAutomaticUpdateDownloader() throws Exception {
        List<String> hits = new ArrayList<>();
        for (String file : r2ProductionSources()) {
            String text = Files.readString(Path.of(file), StandardCharsets.UTF_8);
            String lower = text.toLowerCase(Locale.ROOT);
            for (String forbidden : List.of("processbuilder", "runtime.getruntime().exec", "taskkill", "stop-process",
                    "start-process", "invoke-webrequest", "start-bitstransfer", "expand-archive", "sha256 mismatch ignored",
                    "followredirects.always", "automaticupdate", "autoupdater")) {
                if (lower.contains(forbidden)) hits.add(file + ":" + forbidden);
            }
        }
        assertTrue(hits.isEmpty(), "unexpected process/auto-update primitive: " + hits);
    }

    @Test
    void onlyProviderTransportUsesHttpClientAndItDisablesRedirects() throws Exception {
        List<String> httpClientFiles = new ArrayList<>();
        for (String file : r2ProductionSources()) {
            String text = Files.readString(Path.of(file), StandardCharsets.UTF_8);
            if (text.contains("HttpClient.newBuilder") || text.contains("HttpURLConnection")
                    || text.contains("ServerSocket")) {
                httpClientFiles.add(file);
            }
        }
        assertEqualsList(List.of("src/rtsAddons/java/com/gtnhrts/rts/addons/ai/provider/JdkProviderTransport.java"),
                httpClientFiles);
        String transport = Files.readString(Path.of(httpClientFiles.get(0)), StandardCharsets.UTF_8);
        assertTrue(transport.contains("Redirect.NEVER"));
        assertFalse(transport.contains("HttpURLConnection"));
        String client = Files.readString(Path.of("src/rtsAddons/java/com/gtnhrts/rts/addons/ai/provider/OpenAiCompatibleClient.java"),
                StandardCharsets.UTF_8);
        // ProviderConfig validates the user-supplied URL before a provider request is made.
        assertTrue(Files.readString(Path.of("src/rtsAddons/java/com/gtnhrts/rts/addons/ai/provider/ProviderConfig.java"),
                StandardCharsets.UTF_8).contains("validateUrl(url)"));
        assertTrue(ProviderConfig.defaults().url().isEmpty());
        assertFalse(ProviderConfig.defaults().enabled());
        assertFalse(client.isBlank());
    }

    private static void assertEqualsList(List<String> expected, List<String> actual) {
        org.junit.jupiter.api.Assertions.assertEquals(expected, actual);
    }

    @Test
    void providerUrlRequiresHttpsOrExactLoopbackAndRefusesCredentialsFragmentsAndBadPorts() {
        for (String valid : List.of("https://api.example.invalid/v1", "http://127.0.0.1:11434/v1",
                "http://localhost:8080/v1", "http://[::1]:8080/v1", "https://api.example.invalid")) {
            assertDoesNotThrow(() -> ProviderConfig.validateUrl(valid), valid);
        }
        for (String invalid : List.of("", " ", "http://api.example.invalid/v1", "http://127.0.0.2:8080/v1",
                "http://localhost.evil.example/v1", "ftp://localhost/v1", "file:///etc/passwd",
                "https://user:pass@api.example.invalid/v1", "https://api.example.invalid/v1#fragment",
                "https://api.example.invalid:0/v1", "https://api.example.invalid:65536/v1", "//api.example.invalid/v1",
                "https:///v1", "not a uri")) {
            assertThrows(IllegalArgumentException.class, () -> ProviderConfig.validateUrl(invalid), invalid);
        }
    }

    @Test
    void packageScriptDoesNotInstallKillProcessesOrDownloadFromTheNetwork() throws Exception {
        Path script = Path.of("package.ps1");
        assertTrue(Files.isRegularFile(script), "package.ps1 must be present in repository root");
        String text = Files.readString(script, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
        for (String forbidden : List.of("stop-process", "taskkill", "invoke-webrequest", "start-bitstransfer",
                "downloadfile", "expand-archive", "mods\\", "mods/")) {
            assertFalse(text.contains(forbidden), "package.ps1 must not install/kill/download: " + forbidden);
        }
        assertTrue(text.contains("reobfjar"));
        assertFalse(text.contains("http://"));
        assertFalse(text.contains("https://"));
    }
}
