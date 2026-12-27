package com.gtnhrts.ai;

import com.google.gson.JsonObject;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.world.StorageAccessConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AiStorageStatusTest {
    @Test
    void reportsTheActiveSwitchEvenWhenLegacyModeDisagrees(@TempDir Path dir) {
        var cfg = StorageAccessConfig.createIsolatedForTest(dir.resolve("storage.properties").toFile());
        for (boolean enabled : List.of(true, false)) {
            cfg.setFilterMode(enabled ? StorageAccessConfig.StorageFilterMode.BLACKLIST
                    : StorageAccessConfig.StorageFilterMode.WHITELIST);
            assertNotEquals(enabled, cfg.onlyListedStorage());
            assertTrue(cfg.setOnlyListedStorage(enabled));
            int revision = cfg.getRevision();
            var status = new JsonObject();
            AiToolExecutor.addStorageStatus(status, cfg);
            assertEquals(cfg.getStatusSummary(), status.get("storageConfig").getAsString());
            assertEquals(enabled, status.get("onlyListedStorage").getAsBoolean());
            assertEquals(revision, cfg.getRevision());
        }
    }

    @Test
    void playerTermsAreTranslatedAndLegacyParametersRemainAvailable() {
        String previous = RtsI18n.getLanguageOverrideForTest();
        try {
            for (String lang : List.of("zh_CN", "en_US")) {
                RtsI18n.setLanguageOverrideForTest(lang);
                var prompt = AiToolSchema.buildDefaultSystemPrompt("", "");
                assertTrue(prompt.contains(lang.equals("zh_CN") ? "解除拉黑" : "unblock"));
                String setting = lang.equals("zh_CN") ? "只用指定仓储" : "Use only designated storage";
                assertTrue(prompt.contains(setting));
                int checked = 0;
                for (var tool : AiToolSchema.buildOpenAiToolsJson()) {
                    var fn = tool.getAsJsonObject().getAsJsonObject("function");
                    String name = fn.get("name").getAsString();
                    if (!name.equals("get_status") && !name.equals("configure_storage")) continue;
                    assertTrue(fn.get("description").getAsString().contains(setting));
                    var props = fn.getAsJsonObject("parameters").getAsJsonObject("properties");
                    assertFalse(props.has("onlyListedStorage"), "The effective switch is read-only");
                    if (name.equals("configure_storage")) {
                        assertTrue(props.has("addWhitelistPos") && props.has("clearBlacklist"));
                        String mode = props.getAsJsonObject("mode").get("description").getAsString();
                        assertTrue(mode.contains("BLACKLIST / WHITELIST / HYBRID"));
                    }
                    checked++;
                }
                assertEquals(2, checked);
            }
        } finally {
            RtsI18n.setLanguageOverrideForTest(previous);
        }
    }
}
