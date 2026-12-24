package com.gtnhrts.rts.test.core.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.config.ConfigOption;
import com.gtnhrts.rts.api.config.ConfigSchema;
import com.gtnhrts.rts.api.config.ConfigScope;
import com.gtnhrts.rts.api.config.ConfigType;
import com.gtnhrts.rts.api.config.ConfigUpdate;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.module.config.ConfigFileFormat;
import com.gtnhrts.rts.core.module.config.ConfigSchemaRegistry;
import com.gtnhrts.rts.core.module.config.ConfigServiceImpl;
import com.gtnhrts.rts.core.module.config.CoreConfigSchema;
import com.gtnhrts.rts.core.module.config.FileSecretStore;
import com.gtnhrts.rts.test.core.module.testkit.MemoryConfigFileOps;
import com.gtnhrts.rts.test.core.module.testkit.RecordingSink;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ConfigSchemaTest {

    private static final ModuleId ALPHA = new ModuleId("alpha");

    private record Schema(ModuleId owner, int version, List<ConfigOption> options) implements ConfigSchema {}

    private static ConfigOption option(String key, ConfigType type, Object defaultValue, Object min, Object max,
            Set<ConfigScope> scopes, boolean restart) {
        return new ConfigOption(key, type, defaultValue, min, max, scopes, type == ConfigType.SECRET, restart,
                ALPHA, "rts.alpha.test.label");
    }

    private static Schema schema(ConfigOption... extra) {
        List<ConfigOption> options = new java.util.ArrayList<>(List.of(
                option("rts.alpha.test.enabled", ConfigType.BOOL, false, null, null, Set.of(ConfigScope.GLOBAL), true),
                option("rts.alpha.test.count", ConfigType.INT, 5, 1, 10, Set.of(ConfigScope.GLOBAL), false),
                option("rts.alpha.test.ratio", ConfigType.DOUBLE, 1.5d, 0.0d, 2.0d, Set.of(ConfigScope.GLOBAL), false),
                option("rts.alpha.test.name", ConfigType.STRING, "x", null, null, Set.of(ConfigScope.GLOBAL), false)));
        options.addAll(List.of(extra));
        return new Schema(ALPHA, 1, options);
    }

    @Test
    void validSetPersistsAndBadTypeOrRangeLeavesSnapshotDiskAndRevisionUnchanged() {
        MemoryConfigFileOps files = new MemoryConfigFileOps();
        RecordingSink sink = new RecordingSink();
        ConfigSchemaRegistry schemas = new ConfigSchemaRegistry(sink);
        assertTrue(schemas.register(new CoreConfigSchema()));
        assertTrue(schemas.register(schema()));
        ConfigServiceImpl config = new ConfigServiceImpl(schemas, files, new FileSecretStore(files), sink);
        config.reload();
        assertEquals("INFO", config.value("rts.core.log.level", String.class));
        assertEquals(Integer.valueOf(5), config.value("rts.alpha.test.count", Integer.class));
        assertEquals(Boolean.FALSE, config.value("rts.alpha.test.enabled", Boolean.class));
        long revision = config.snapshot().revision();

        ConfigUpdate ok = config.set("rts.alpha.test.count", Integer.valueOf(7));
        assertTrue(ok.accepted());
        assertEquals(null, ok.code());
        assertEquals(revision + 1L, ok.revision());
        assertFalse(ok.restartRequired());
        assertEquals(Integer.valueOf(7), config.value("rts.alpha.test.count", Integer.class));
        String persisted = files.files().get(ConfigServiceImpl.CFG_PATH);
        assertTrue(persisted.startsWith("# gtnhrts-r2.cfg v1\n"));
        assertTrue(persisted.contains("[global]"));
        assertTrue(persisted.contains("rts.alpha.test.count=7"));

        long beforeRevision = config.snapshot().revision();
        Object[][] invalid = {
            {"rts.alpha.test.count", "7"}, {"rts.alpha.test.count", 11}, {"rts.alpha.test.count", 0},
            {"rts.alpha.test.ratio", 2.5d}, {"rts.alpha.test.enabled", "true"},
            {"rts.alpha.test.name", 42}, {"rts.unknown.key", "x"}
        };
        for (Object[] probe : invalid) {
            ConfigUpdate rejected = config.set((String) probe[0], probe[1]);
            assertFalse(rejected.accepted(), String.valueOf(probe[0]));
            assertEquals("RTS-MOD-006", rejected.code());
            assertEquals(beforeRevision, rejected.revision());
        }
        assertEquals(beforeRevision, config.snapshot().revision());
        assertEquals(Integer.valueOf(7), config.value("rts.alpha.test.count", Integer.class));
        assertEquals(persisted, files.files().get(ConfigServiceImpl.CFG_PATH));

        files.failWrites = true;
        ConfigUpdate failed = config.set("rts.alpha.test.count", 8);
        assertFalse(failed.accepted());
        assertEquals("RTS-MOD-006", failed.code());
        assertEquals(beforeRevision, config.snapshot().revision());
        assertEquals(Integer.valueOf(7), config.value("rts.alpha.test.count", Integer.class));
        assertEquals(persisted, files.files().get(ConfigServiceImpl.CFG_PATH));
        assertEquals(persisted, files.backups().get(ConfigServiceImpl.CFG_PATH));
    }

    @Test
    void registryRejectsInvalidDefaultsDuplicatesAndKeepsFirstOption() {
        RecordingSink sink = new RecordingSink();
        ConfigSchemaRegistry schemas = new ConfigSchemaRegistry(sink);
        assertTrue(schemas.register(schema()));
        int before = schemas.schemas().size();
        ConfigOption invalidDefault = option("rts.alpha.test.zero", ConfigType.INT, 0, 1, 3,
                Set.of(ConfigScope.GLOBAL), false);
        assertFalse(schemas.register(new Schema(ALPHA, 2, List.of(invalidDefault))));
        ConfigOption duplicate = option("rts.alpha.test.count", ConfigType.INT, 99, 1, 200,
                Set.of(ConfigScope.GLOBAL), false);
        assertFalse(schemas.register(new Schema(ALPHA, 2, List.of(duplicate))));
        assertEquals(before, schemas.schemas().size());
        assertEquals(5, schemas.find("rts.alpha.test.count").orElseThrow().defaultValue());
        assertTrue(schemas.find("rts.alpha.test.zero").isEmpty());
        assertTrue(sink.withCode("RTS-MOD-006").size() >= 2);
        assertTrue(sink.events().stream().anyMatch(e -> "rts.alpha.test.count".equals(e.fields().get("key"))));
    }

    @Test
    void reloadFallsBackOnBadValuesReportsUnknownOnceAndPreservesOpaqueKeys() {
        MemoryConfigFileOps files = new MemoryConfigFileOps();
        files.put(ConfigServiceImpl.CFG_PATH, "# gtnhrts-r2.cfg v1\n[global]\nmystery.key=keepme\n"
                + "rts.alpha.test.count=99\nrts.alpha.test.enabled=notabool\nrts.core.log.level=DEBUG\n");
        RecordingSink sink = new RecordingSink();
        ConfigSchemaRegistry schemas = new ConfigSchemaRegistry(sink);
        schemas.register(new CoreConfigSchema());
        schemas.register(schema());
        ConfigServiceImpl config = new ConfigServiceImpl(schemas, files, new FileSecretStore(files), sink);
        config.reload();
        assertEquals("DEBUG", config.value("rts.core.log.level", String.class));
        assertEquals(Integer.valueOf(5), config.value("rts.alpha.test.count", Integer.class));
        assertEquals(Boolean.FALSE, config.value("rts.alpha.test.enabled", Boolean.class));
        assertTrue(sink.withCode("RTS-MOD-006").stream().anyMatch(e -> "unknown-key".equals(e.fields().get("detail"))
                && "mystery.key".equals(e.fields().get("key")) && e.severity() == com.gtnhrts.rts.api.diag.Severity.INFO));
        assertTrue(sink.withCode("RTS-MOD-006").stream().filter(e -> "bad-value".equals(e.fields().get("detail"))).count() >= 2L);
        long unknownBefore = sink.withCode("RTS-MOD-006").stream().filter(e -> "unknown-key".equals(e.fields().get("detail"))).count();
        config.reload();
        long unknownAfter = sink.withCode("RTS-MOD-006").stream().filter(e -> "unknown-key".equals(e.fields().get("detail"))).count();
        assertEquals(unknownBefore, unknownAfter);

        String raw = "back\\slash\nline";
        assertTrue(config.set("rts.alpha.test.name", raw).accepted());
        String written = files.files().get(ConfigServiceImpl.CFG_PATH);
        assertTrue(written.contains("rts.alpha.test.name=back\\\\slash\\nline"));
        assertTrue(written.contains("[preserved]"));
        assertTrue(written.contains("mystery.key=keepme"));
        assertFalse(written.contains("count=99"));
        assertFalse(written.contains("notabool"));
        String roundTrip = ConfigFileFormat.serialize(ConfigFileFormat.parse(written));
        assertTrue(roundTrip.contains("rts.alpha.test.name=back\\\\slash\\nline"));
        config.reload();
        assertEquals(raw, config.value("rts.alpha.test.name", String.class));
    }

    @Test
    void worldScopeIsIsolatedAndRestartRequiredIsOnlyFlagged() {
        MemoryConfigFileOps files = new MemoryConfigFileOps();
        RecordingSink sink = new RecordingSink();
        ConfigSchemaRegistry schemas = new ConfigSchemaRegistry(sink);
        ConfigOption mode = option("rts.alpha.test.mode", ConfigType.STRING, "safe", null, null, Set.of(ConfigScope.WORLD), false);
        schemas.register(schema(mode));
        ConfigServiceImpl config = new ConfigServiceImpl(schemas, files, new FileSecretStore(files), sink);
        config.activateScope("A");
        assertEquals("safe", config.value("rts.alpha.test.mode", String.class));
        ConfigUpdate update = config.set("rts.alpha.test.mode", "turbo");
        assertTrue(update.accepted());
        assertEquals("turbo", config.value("rts.alpha.test.mode", String.class));
        String written = files.files().get(ConfigServiceImpl.CFG_PATH);
        assertTrue(written.contains("[scope:A]"));
        assertTrue(written.contains("rts.alpha.test.mode=turbo"));
        config.activateScope("B");
        assertEquals("safe", config.value("rts.alpha.test.mode", String.class));
        config.activateScope("A");
        assertEquals("turbo", config.value("rts.alpha.test.mode", String.class));

        // Unsaved/old state is not applied to another scope; restartRequired never hot reloads modules.
        long revision = config.snapshot().revision();
        ConfigUpdate restart = config.set("rts.alpha.test.enabled", true);
        assertTrue(restart.accepted());
        assertTrue(restart.restartRequired());
        assertEquals(revision + 1L, config.snapshot().revision());
    }
}
