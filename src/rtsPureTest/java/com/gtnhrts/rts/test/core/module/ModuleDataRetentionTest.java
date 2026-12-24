package com.gtnhrts.rts.test.core.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.core.module.config.ConfigServiceImpl;
import com.gtnhrts.rts.core.module.config.FileSecretStore;
import com.gtnhrts.rts.core.module.lifecycle.DisableReason;
import com.gtnhrts.rts.core.module.registry.ModuleRegistry;
import com.gtnhrts.rts.test.core.module.ModuleLifecycleTest.TestModule;
import com.gtnhrts.rts.test.core.module.ModuleLifecycleTest;
import com.gtnhrts.rts.test.core.module.testkit.FakeOptionalModProbe;
import com.gtnhrts.rts.test.core.module.testkit.MemoryConfigFileOps;
import com.gtnhrts.rts.test.core.module.testkit.RecordingSink;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ModuleDataRetentionTest {

    @Test
    void disabledModuleKeepsConfigAndUnknownKeysAndOnlyRestartReenablesFromDisk() {
        MemoryConfigFileOps files = new MemoryConfigFileOps();
        files.put(ConfigServiceImpl.CFG_PATH, "# gtnhrts-r2.cfg v1\n[global]\nlegacy.keep=opaque\\nvalue\nrts.core.module.alpha.enabled=true\n");
        RecordingSink sink = new RecordingSink();
        ModuleRegistry registry = new ModuleRegistry(sink, new FakeOptionalModProbe(), files, new FileSecretStore(files));
        List<String> trace = new ArrayList<>();
        TestModule alpha = new TestModule(ModuleLifecycleTest.descriptor("alpha", false, false, Set.of(), Set.of(), 1, 1), trace);
        registry.registerDiscovered(List.of(ModuleLifecycleTest.candidate(alpha)));
        registry.installAll();
        assertEquals(ModuleState.ENABLED, registry.status(ModuleLifecycleTest.id("alpha")).orElseThrow().state());
        assertEquals(Boolean.TRUE, registry.config().value("rts.core.module.alpha.enabled", Boolean.class));
        assertTrue(sink.withCode("RTS-MOD-006").stream().anyMatch(e -> "rts.core.log.level".equals(e.fields().get("key")) == false
                && e.severity() == com.gtnhrts.rts.api.diag.Severity.INFO));

        assertTrue(registry.disable(ModuleLifecycleTest.id("alpha"), DisableReason.CONFIG));
        ModuleState state = registry.status(ModuleLifecycleTest.id("alpha")).orElseThrow().state();
        assertEquals(ModuleState.DISABLED, state);
        assertTrue(registry.config().snapshot().values().containsKey("rts.core.module.alpha.enabled"));
        assertEquals(Boolean.TRUE, registry.config().value("rts.core.module.alpha.enabled", Boolean.class));
        String preservedRoundTrip = com.gtnhrts.rts.core.module.config.ConfigFileFormat
                .serialize(com.gtnhrts.rts.core.module.config.ConfigFileFormat.parse(files.files().get(ConfigServiceImpl.CFG_PATH)));
        assertTrue(preservedRoundTrip.contains("legacy.keep=opaque\\nvalue"));
        // Runtime disable is not undone by a repeated install pass in the same session.
        registry.installAll();
        assertEquals(ModuleState.DISABLED, registry.status(ModuleLifecycleTest.id("alpha")).orElseThrow().state());
        assertEquals(1L, trace.stream().filter("alpha:enable"::equals).count());

        var update = registry.config().set("rts.core.log.level", "DEBUG");
        assertTrue(update.accepted());
        String written = files.files().get(ConfigServiceImpl.CFG_PATH);
        assertTrue(written.contains("rts.core.module.alpha.enabled=true"));
        assertTrue(written.contains("[preserved]"));
        assertTrue(written.contains("legacy.keep=opaque\\nvalue"));
        assertTrue(files.backups().containsKey(ConfigServiceImpl.CFG_PATH));

        RecordingSink restartedSink = new RecordingSink();
        ModuleRegistry restarted = new ModuleRegistry(restartedSink, new FakeOptionalModProbe(), files, new FileSecretStore(files));
        List<String> restartedTrace = new ArrayList<>();
        TestModule again = new TestModule(ModuleLifecycleTest.descriptor("alpha", false, false, Set.of(), Set.of(), 1, 1), restartedTrace);
        restarted.registerDiscovered(List.of(ModuleLifecycleTest.candidate(again)));
        restarted.installAll();
        assertEquals(ModuleState.ENABLED, restarted.status(ModuleLifecycleTest.id("alpha")).orElseThrow().state());
        assertEquals("DEBUG", restarted.config().value("rts.core.log.level", String.class));
        assertEquals(1, restarted.config().snapshot().values().entrySet().stream()
                .filter(e -> e.getKey().equals("rts.core.module.alpha.enabled")).count());
    }
}
