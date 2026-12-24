package com.gtnhrts.rts.test.core.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.config.ConfigOption;
import com.gtnhrts.rts.api.config.ConfigSchema;
import com.gtnhrts.rts.api.config.ConfigScope;
import com.gtnhrts.rts.api.config.ConfigType;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.module.config.ConfigSchemaRegistry;
import com.gtnhrts.rts.core.module.config.ConfigServiceImpl;
import com.gtnhrts.rts.core.module.config.FileSecretStore;
import com.gtnhrts.rts.core.module.config.ModuleConfigView;
import com.gtnhrts.rts.test.core.module.testkit.MemoryConfigFileOps;
import com.gtnhrts.rts.test.core.module.testkit.RecordingSink;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ConfigSecretTest {

    private static final ModuleId ALPHA = new ModuleId("alpha");

    private record Schema(ModuleId owner, int version, List<ConfigOption> options) implements ConfigSchema {}

    @Test
    void secretUsesSeparateStoreMaskedSnapshotAndNeverEntersCfg() throws Exception {
        MemoryConfigFileOps files = new MemoryConfigFileOps();
        RecordingSink sink = new RecordingSink();
        ConfigSchemaRegistry schemas = new ConfigSchemaRegistry(sink);
        ConfigOption apiKey = new ConfigOption("rts.alpha.test.apiKey", ConfigType.SECRET, "unset", null, null,
                Set.of(ConfigScope.GLOBAL), true, false, ALPHA, "rts.alpha.test.apiKey.label");
        ConfigOption name = new ConfigOption("rts.alpha.test.name", ConfigType.STRING, "x", null, null,
                Set.of(ConfigScope.GLOBAL), false, false, ALPHA, "rts.alpha.test.name.label");
        assertTrue(schemas.register(new Schema(ALPHA, 1, List.of(apiKey, name))));
        ConfigServiceImpl config = new ConfigServiceImpl(schemas, files, new FileSecretStore(files), sink);
        config.reload();
        assertEquals("***", config.value("rts.alpha.test.apiKey", String.class));
        assertFalse(config.secretConfigured("rts.alpha.test.apiKey"));
        long revision = config.snapshot().revision();

        String token = "s3cr3t-token-value";
        var stored = config.set("rts.alpha.test.apiKey", token);
        assertTrue(stored.accepted());
        assertEquals(revision + 1L, stored.revision());
        assertFalse(stored.restartRequired());
        assertTrue(config.secretConfigured("rts.alpha.test.apiKey"));
        assertEquals("***", config.snapshot().values().get("rts.alpha.test.apiKey"));
        assertFalse(config.snapshot().toString().contains(token));
        String secretPath = "config/gtnhrts/r2/secrets/alpha/rts.alpha.test.apiKey.secret";
        assertEquals(token, files.files().get(secretPath));
        assertTrue(files.files().getOrDefault(ConfigServiceImpl.CFG_PATH, "").isEmpty());

        assertTrue(config.set("rts.alpha.test.name", "visible").accepted());
        String cfg = files.files().get(ConfigServiceImpl.CFG_PATH);
        assertFalse(cfg.contains(token));
        assertFalse(cfg.contains("apiKey"));
        assertTrue(cfg.contains("rts.alpha.test.name=visible"));
        assertTrue(sink.events().stream().noneMatch(e -> e.fields().toString().contains(token)));

        // Type errors and storage failures never replace the confirmed secret or advance the snapshot.
        long before = config.snapshot().revision();
        var badValue = config.set("rts.alpha.test.apiKey", 123);
        assertFalse(badValue.accepted());
        assertEquals("RTS-MOD-006", badValue.code());
        files.failWrites = true;
        var failed = config.set("rts.alpha.test.apiKey", "replacement-secret");
        assertFalse(failed.accepted());
        assertEquals("RTS-MOD-006", failed.code());
        assertEquals(before, config.snapshot().revision());
        assertEquals("***", config.value("rts.alpha.test.apiKey", String.class));
        assertEquals(token, files.files().get(secretPath));
        assertTrue(config.secretConfigured("rts.alpha.test.apiKey"));
    }

    @Test
    void missingOrUnreadableSecretIsUnconfiguredWithoutCrashingAndOwnerViewIsEnforced() throws Exception {
        MemoryConfigFileOps files = new MemoryConfigFileOps();
        RecordingSink sink = new RecordingSink();
        ConfigSchemaRegistry schemas = new ConfigSchemaRegistry(sink);
        ConfigOption apiKey = new ConfigOption("rts.alpha.test.apiKey", ConfigType.SECRET, "unset", null, null,
                Set.of(ConfigScope.GLOBAL), true, false, ALPHA, "rts.alpha.test.apiKey.label");
        ConfigOption name = new ConfigOption("rts.alpha.test.name", ConfigType.STRING, "x", null, null,
                Set.of(ConfigScope.GLOBAL), false, false, ALPHA, "rts.alpha.test.name.label");
        assertTrue(schemas.register(new Schema(ALPHA, 1, List.of(apiKey, name))));
        FileSecretStore secrets = new FileSecretStore(files);
        assertFalse(secrets.isConfigured("rts.alpha.test.missing"));
        files.failReads = true;
        assertFalse(secrets.isConfigured("rts.alpha.test.apiKey"));
        files.failReads = false;
        ConfigServiceImpl config = new ConfigServiceImpl(schemas, files, secrets, sink);
        ModuleConfigView alphaView = config.forModule(ALPHA);
        ModuleConfigView betaView = config.forModule(new ModuleId("beta"));
        assertEquals("***", alphaView.snapshot().values().get("rts.alpha.test.apiKey"));
        assertTrue(betaView.snapshot().values().isEmpty());
        assertEquals("x", alphaView.value("rts.alpha.test.name", String.class));
        assertEquals(null, betaView.value("rts.alpha.test.name", String.class));

        var accepted = alphaView.set("rts.alpha.test.apiKey", "owned-secret");
        assertTrue(accepted.accepted());
        assertTrue(alphaView.secretConfigured("rts.alpha.test.apiKey"));
        assertFalse(betaView.secretConfigured("rts.alpha.test.apiKey"));
        long revision = config.snapshot().revision();
        var denied = betaView.set("rts.alpha.test.apiKey", "hijacked");
        assertFalse(denied.accepted());
        assertEquals("RTS-MOD-010", denied.code());
        assertEquals(revision, denied.revision());
        assertEquals("owned-secret", secrets.read("rts.alpha.test.apiKey"));
        assertTrue(sink.withCode("RTS-MOD-010").stream().anyMatch(e -> e.moduleId().equals("beta")));

        RevokedAfterWrite.revoke(alphaView);
        assertEquals("x", alphaView.value("rts.alpha.test.name", String.class));
    }

    /** Small compile-time guard ensuring module views remain reusable after a reload. */
    private static final class RevokedAfterWrite {
        static void revoke(ModuleConfigView view) {
            view.reload();
        }
    }
}
