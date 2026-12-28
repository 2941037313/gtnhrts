package com.gtnhrts.rts.test.core.update;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.core.update.*;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
final class UpdateServiceTest {
    static final class FakeEnv implements UpdateService.Environment {
        Version current = Version.parse("0.1.15.0");
        String mc = "1.7.10", gtnh = "2.7.3.0", url = "https://example.invalid/update.json";
        int api = 1; long now = 100; UpdateService.Fetch fetch;
        int fetches;
        public Version currentVersion() { return current; }
        public String mcVersion() { return mc; }
        public String gtnhVersion() { return gtnh; }
        public int coreApiVersion() { return api; }
        public String manifestUrl() { return url; }
        public long checkedAt() { return now; }
        public UpdateService.Fetch fetchManifest(String ignored) { fetches++; return fetch; }
    }
    static UpdateService.Fetch good(String version) {
        return new UpdateService.Fetch(true, UpdateManifestTest.json(version, "https://example.invalid/gtnhrts-" + version + ".jar",
                UpdateManifestTest.SHA, "0.1.0.0..9.0.0.0", "1.7.10", 1), "");
    }
    static UpdatePolicy enabled() { return new UpdatePolicy(true, UpdatePolicy.CheckMode.MANUAL, Set.of(), false); }
    @Test void defaultDisabledDoesNotFetchOrDownloadAndEnabledAvailableOnlyOffers() {
        FakeEnv e = new FakeEnv(); e.fetch = good("0.2.0.0");
        UpdateService service = new UpdateService();
        UpdateCheckResult off = service.check(UpdatePolicy.defaults(), e);
        assertEquals(UpdateState.IDLE, off.state()); assertEquals(0, e.fetches); assertFalse(off.offersUpdate());
        UpdateCheckResult available = service.check(enabled(), e);
        assertEquals(UpdateState.AVAILABLE, available.state()); assertTrue(available.offersUpdate());
        assertEquals("0.2.0.0", available.manifest().version().canonical()); assertEquals(1, e.fetches);
        assertFalse(e.fetch.body().contains("player"));
    }
    @Test void sameOlderIgnoredAndUnsupportedVersionsNeverOfferDownload() {
        UpdateService service = new UpdateService();
        FakeEnv e = new FakeEnv(); e.fetch = good("0.1.15.0");
        assertEquals(UpdateState.UP_TO_DATE, service.check(enabled(), e).state());
        e.fetch = good("0.1.14.0"); assertEquals(UpdateState.UP_TO_DATE, service.check(enabled(), e).state());
        e.fetch = good("0.2.0.0");
        UpdateCheckResult ignored = service.check(enabled().withIgnored(Version.parse("0.2.0.0")), e);
        assertEquals(UpdateState.IGNORED, ignored.state()); assertFalse(ignored.offersUpdate());
        e.mc = "1.20.1"; UpdateCheckResult wrongMc = service.check(enabled(), e);
        assertEquals(UpdateState.UNSUPPORTED, wrongMc.state()); assertFalse(wrongMc.offersUpdate());
        e.mc = "1.7.10"; e.gtnh = "0.0.1.0"; assertEquals(UpdateState.UNSUPPORTED, service.check(enabled(), e).state());
        e.gtnh = "2.7.3.0"; e.api = 0; assertEquals(UpdateState.UNSUPPORTED, service.check(enabled(), e).state());
        assertFalse(UpdateManifestTest.SHA.isEmpty());
    }
    @Test void networkTimeoutOrMalformedManifestIsFailedWithoutExceptionOrDownload() {
        UpdateService service = new UpdateService(); FakeEnv e = new FakeEnv();
        e.fetch = new UpdateService.Fetch(false, "", "RTS-UPD-002");
        UpdateCheckResult failed = service.check(enabled(), e);
        assertEquals(UpdateState.FAILED, failed.state()); assertEquals("RTS-UPD-002", failed.reasonCode());
        assertFalse(failed.offersUpdate());
        e.fetch = new UpdateService.Fetch(true, "{\"version\":\"0.2.0.0\"}", "");
        UpdateCheckResult bad = service.check(enabled(), e);
        assertEquals(UpdateState.FAILED, bad.state()); assertEquals("RTS-UPD-001", bad.reasonCode());
        assertFalse(bad.offersUpdate());
        e.fetch = new UpdateService.Fetch(false, "", "");
        assertEquals(UpdateState.FAILED, service.check(enabled(), e).state());
    }
    @Test void dailyChecksAtMostOncePerServiceSessionWhileManualCanRepeat() {
        UpdateService daily = new UpdateService(); FakeEnv e = new FakeEnv(); e.fetch = good("0.2.0.0");
        UpdatePolicy p = new UpdatePolicy(true, UpdatePolicy.CheckMode.DAILY, Set.of(), false);
        assertEquals(UpdateState.AVAILABLE, daily.check(p, e).state());
        e.now = 999999; assertEquals(UpdateState.AVAILABLE, daily.check(p, e).state());
        assertEquals(1, e.fetches, "daily mode checks once per startup/session");
        UpdateService manual = new UpdateService();
        manual.check(enabled(), e); manual.check(enabled(), e);
        assertEquals(3, e.fetches);
    }
    @Test void ignoreOnlyChangesPreferenceForThatVersion() {
        UpdateService service = new UpdateService(); UpdatePolicy p = enabled();
        UpdatePolicy changed = service.ignore(p, Version.parse("0.2.0.0"));
        assertTrue(changed.ignored().contains(Version.parse("0.2.0.0")));
        assertFalse(p.ignored().contains(Version.parse("0.2.0.0")));
        assertFalse(changed.autoDownload());
        assertTrue(changed.enabled());
    }
}
