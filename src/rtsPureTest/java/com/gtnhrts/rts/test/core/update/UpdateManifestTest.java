package com.gtnhrts.rts.test.core.update;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.core.update.*;
import java.util.Set;
import org.junit.jupiter.api.Test;
final class UpdateManifestTest {
    static final String SHA = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    static String json(String version, String url, String sha, String range, String mc, long api) {
        return "{\"version\":\"" + version + "\",\"mcVersion\":\"" + mc + "\",\"gtnhRange\":\"" + range
                + "\",\"url\":\"" + url + "\",\"sha256\":\"" + sha + "\",\"notesUrl\":\"https://example.invalid/notes\""
                + ",\"publishedAt\":1700000000,\"minCoreApi\":" + api + "}";
    }
    @Test void validManifestParsesStrictly() {
        UpdateManifest m = UpdateManifest.fromJson(json("0.2.0.0", "https://example.invalid/gtnhrts-0.2.0.0.jar", SHA,
                "0.1.0.0..0.3.0.0", "1.7.10", 1));
        assertEquals("0.2.0.0", m.version().canonical());
        assertEquals("1.7.10", m.mcVersion());
        assertTrue(m.gtnhRange().contains(Version.parse("0.2.0.0")));
        assertTrue(m.url().startsWith("https://"));
    }
    @Test void missingFieldsAndBadNetworkOrShaAreRejected() {
        assertThrows(RuntimeException.class, () -> UpdateManifest.fromJson("{}"));
        assertThrows(RuntimeException.class, () -> UpdateManifest.fromJson("not json"));
        assertThrows(RuntimeException.class, () -> UpdateManifest.fromJson(json("0.2.0.0", "http://example.invalid/a.jar", SHA, "0.1.0.0..0.3.0.0", "1.7.10", 1)));
        assertThrows(RuntimeException.class, () -> UpdateManifest.fromJson(json("0.2.0.0", "https://example.invalid/a.jar", "abc", "0.1.0.0..0.3.0.0", "1.7.10", 1)));
        assertThrows(RuntimeException.class, () -> UpdateManifest.fromJson(json("0.2.0.0", "https://example.invalid/a.jar", SHA, "0.1.0.0..0.3.0.0", "1.7.10", 1)
                .replace("\"version\":\"0.2.0.0\",", "")));
        assertThrows(RuntimeException.class, () -> UpdateManifest.fromJson(json("0.2.0.0", "https://user:pass@example.invalid/a.jar", SHA, "0.1.0.0..0.3.0.0", "1.7.10", 1)));
    }
    @Test void policyDefaultsManualDisabledAndAutoDownloadImpossible() {
        UpdatePolicy p = UpdatePolicy.defaults();
        assertFalse(p.enabled()); assertEquals(UpdatePolicy.CheckMode.MANUAL, p.mode());
        assertTrue(p.ignored().isEmpty()); assertFalse(p.autoDownload());
        assertThrows(IllegalArgumentException.class, () -> new UpdatePolicy(true, UpdatePolicy.CheckMode.MANUAL, Set.of(), true));
        UpdatePolicy ignored = p.withIgnored(Version.parse("0.2.0.0"));
        assertTrue(ignored.ignored().contains(Version.parse("0.2.0.0")));
        assertFalse(ignored.autoDownload());
    }
}
