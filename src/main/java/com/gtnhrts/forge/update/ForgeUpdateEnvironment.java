package com.gtnhrts.forge.update;

import com.gtnhrts.rts.core.update.UpdateService;
import com.gtnhrts.rts.core.update.Version;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Main-side read-only version facts; no download, no file writes, no player/save identifiers. */
public final class ForgeUpdateEnvironment implements UpdateService.Environment {
    private final Version currentVersion;
    private final String mcVersion;
    private final String gtnhVersion;
    private final int coreApiVersion;
    private final String manifestUrl;
    private final long checkedAt;
    public ForgeUpdateEnvironment(Version currentVersion, String mcVersion, String gtnhVersion,
            int coreApiVersion, String manifestUrl, long checkedAt) {
        this.currentVersion = java.util.Objects.requireNonNull(currentVersion, "currentVersion");
        this.mcVersion = mcVersion == null ? "" : mcVersion;
        this.gtnhVersion = gtnhVersion == null ? "" : gtnhVersion;
        this.coreApiVersion = coreApiVersion;
        this.manifestUrl = manifestUrl == null ? "" : manifestUrl;
        this.checkedAt = checkedAt;
    }
    /** Reads only already-loaded mod container versions and Minecraft's version string. */
    public static ForgeUpdateEnvironment current(String manifestUrl, int coreApiVersion) {
        Version version;
        try {
            ModContainer own = Loader.instance().getIndexedModList().get("gtnhrts");
            version = own == null ? new Version(0, 0, 0, 0) : Version.parse(own.getVersion());
        } catch (RuntimeException unavailable) { version = new Version(0, 0, 0, 0); }
        String mc;
        try { mc = Loader.instance().getMCVersionString(); } catch (RuntimeException unavailable) { mc = ""; }
        String gtnh = "";
        try {
            ModContainer core = Loader.instance().getIndexedModList().get("GTNH-Core");
            if (core == null) core = Loader.instance().getIndexedModList().get("GT5-Unofficial");
            if (core != null && core.getVersion() != null) gtnh = core.getVersion();
        } catch (RuntimeException unavailable) { gtnh = ""; }
        return new ForgeUpdateEnvironment(version, mc, gtnh, coreApiVersion, manifestUrl, System.currentTimeMillis());
    }
    @Override public Version currentVersion() { return currentVersion; }
    @Override public String mcVersion() { return mcVersion; }
    @Override public String gtnhVersion() { return gtnhVersion; }
    @Override public int coreApiVersion() { return coreApiVersion; }
    @Override public String manifestUrl() { return manifestUrl; }
    @Override public long checkedAt() { return checkedAt; }
    @Override public UpdateService.Fetch fetchManifest(String url) {
        if (url == null || !url.startsWith("https://") || url.contains("@") || url.length() > 512)
            return new UpdateService.Fetch(false, "", "RTS-UPD-002");
        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                    .followRedirects(HttpClient.Redirect.NEVER).build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).GET().build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200 || response.body() == null || response.body().length() > 64 * 1024)
                return new UpdateService.Fetch(false, "", "RTS-UPD-002");
            return new UpdateService.Fetch(true, response.body(), "");
        } catch (Exception failure) { return new UpdateService.Fetch(false, "", "RTS-UPD-002"); }
    }
}
