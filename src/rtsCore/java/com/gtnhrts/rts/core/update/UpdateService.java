package com.gtnhrts.rts.core.update;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;

/** Read-only update checker; it never downloads or replaces a jar. RTS-UPD-* are internal P148 codes. */
public final class UpdateService {
    public record Fetch(boolean ok, String body, String reasonCode) { }
    public interface Environment {
        Version currentVersion();
        String mcVersion();
        String gtnhVersion();
        int coreApiVersion();
        String manifestUrl();
        long checkedAt();
        Fetch fetchManifest(String url);
    }
    private long lastDailyAt = Long.MIN_VALUE;
    private UpdateCheckResult lastDailyResult;
    public UpdateCheckResult check(UpdatePolicy policy, Environment environment) {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(environment, "environment");
        long now = environment.checkedAt();
        if (!policy.enabled()) return new UpdateCheckResult(UpdateState.IDLE, null, "", "rts.core.update.state.idle", now);
        if (policy.mode() == UpdatePolicy.CheckMode.DAILY && lastDailyAt != Long.MIN_VALUE) return lastDailyResult;
        UpdateCheckResult result = checkFresh(policy, environment, now);
        if (policy.mode() == UpdatePolicy.CheckMode.DAILY) { lastDailyAt = now; lastDailyResult = result; }
        return result;
    }
    private UpdateCheckResult checkFresh(UpdatePolicy policy, Environment env, long now) {
        Fetch fetched = env.fetchManifest(env.manifestUrl());
        if (fetched == null || !fetched.ok()) return failed(UpdateState.FAILED, "RTS-UPD-002", "rts.core.update.failed.network", now);
        UpdateManifest manifest;
        try { manifest = UpdateManifest.fromJson(fetched.body()); }
        catch (RuntimeException invalid) { return failed(UpdateState.FAILED, "RTS-UPD-001", "rts.core.update.failed.manifest", now); }
        if (!manifest.mcVersion().equals(env.mcVersion())
                || env.gtnhVersion() == null || env.gtnhVersion().isBlank()
                || !manifest.gtnhRange().contains(Version.parse(env.gtnhVersion())))
            return result(UpdateState.UNSUPPORTED, manifest, "RTS-UPD-004", "rts.core.update.state.unsupported", now);
        if (env.coreApiVersion() < manifest.minCoreApi())
            return result(UpdateState.UNSUPPORTED, manifest, "RTS-UPD-004", "rts.core.update.state.unsupported", now);
        if (policy.ignored().contains(manifest.version()))
            return result(UpdateState.IGNORED, manifest, "RTS-UPD-006", "rts.core.update.state.ignored", now);
        if (manifest.version().compareTo(env.currentVersion()) <= 0)
            return result(UpdateState.UP_TO_DATE, manifest, "", "rts.core.update.state.upToDate", now);
        return result(UpdateState.AVAILABLE, manifest, "", "rts.core.update.state.available", now);
    }
    private static UpdateCheckResult failed(UpdateState state, String code, String key, long now) {
        return new UpdateCheckResult(state, null, code, key, now);
    }
    private static UpdateCheckResult result(UpdateState state, UpdateManifest manifest, String code, String key, long now) {
        return new UpdateCheckResult(state, manifest, code, key, now);
    }
    public UpdatePolicy ignore(UpdatePolicy policy, Version version) { return policy.withIgnored(version); }
    public static Fetch httpsGet(String url, int timeoutSeconds) {
        if (url == null || !url.startsWith("https://") || timeoutSeconds <= 0 || timeoutSeconds > 30)
            return new Fetch(false, "", "RTS-UPD-002");
        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(timeoutSeconds)).build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(timeoutSeconds)).GET().build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200 || response.body() == null || response.body().length() > 64 * 1024)
                return new Fetch(false, "", "RTS-UPD-002");
            return new Fetch(true, response.body(), "");
        } catch (Exception failure) {
            return new Fetch(false, "", "RTS-UPD-002");
        }
    }
}
