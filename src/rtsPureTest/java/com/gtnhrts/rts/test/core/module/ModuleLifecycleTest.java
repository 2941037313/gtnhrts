package com.gtnhrts.rts.test.core.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.config.ConfigScope;
import com.gtnhrts.rts.api.config.ConfigType;
import com.gtnhrts.rts.api.module.ModuleDescriptor;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleSide;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.api.module.RtsContext;
import com.gtnhrts.rts.api.module.RtsModule;
import com.gtnhrts.rts.core.module.lifecycle.DisableReason;
import com.gtnhrts.rts.core.module.config.FileSecretStore;
import com.gtnhrts.rts.core.module.registry.ModuleCandidate;
import com.gtnhrts.rts.core.module.registry.ModuleRegistry;
import com.gtnhrts.rts.core.module.registry.ModuleStatus;
import com.gtnhrts.rts.test.core.module.testkit.FakeOptionalModProbe;
import com.gtnhrts.rts.test.core.module.testkit.MemoryConfigFileOps;
import com.gtnhrts.rts.test.core.module.testkit.RecordingSink;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

final class ModuleLifecycleTest {

    static ModuleId id(String value) {
        return new ModuleId(value);
    }

    static ModuleDescriptor descriptor(String id, boolean required, boolean defaultEnabled,
            Set<String> requires, Set<String> optionalMods, int minApi, int maxApi) {
        Set<ModuleId> requiredIds = new LinkedHashSet<>();
        for (String value : requires) {
            requiredIds.add(id(value));
        }
        return new ModuleDescriptor(id(id), "1.0.0", ModuleSide.CLIENT, required, defaultEnabled,
                requiredIds, optionalMods, minApi, maxApi);
    }

    static ModuleCandidate candidate(TestModule module) {
        return new ModuleCandidate(module.descriptor(), () -> {
            module.trace.add(module.name + ":create");
            return module;
        }, "test");
    }

    static final class TestModule implements RtsModule {
        final String name;
        final ModuleDescriptor descriptor;
        final List<String> trace;
        RuntimeException loadFailure;
        RuntimeException enableFailure;
        RuntimeException disableFailure;
        RuntimeException unloadFailure;
        Consumer<RtsContext> loadAction;

        TestModule(ModuleDescriptor descriptor, List<String> trace) {
            this.name = descriptor.id().value();
            this.descriptor = descriptor;
            this.trace = trace;
        }

        @Override
        public ModuleDescriptor descriptor() {
            return descriptor;
        }

        @Override
        public void onLoad(RtsContext ctx) {
            trace.add(name + ":load");
            if (loadAction != null) {
                loadAction.accept(ctx);
            }
            if (loadFailure != null) {
                throw loadFailure;
            }
        }

        @Override
        public void onEnable(RtsContext ctx) {
            trace.add(name + ":enable");
            if (enableFailure != null) {
                throw enableFailure;
            }
        }

        @Override
        public void onDisable(RtsContext ctx) {
            trace.add(name + ":disable");
            if (disableFailure != null) {
                throw disableFailure;
            }
        }

        @Override
        public void onUnload(RtsContext ctx) {
            trace.add(name + ":unload");
            if (unloadFailure != null) {
                throw unloadFailure;
            }
        }
    }

    @Test
    void coreInstallsFirstThenTopologyAndIdOrderAndStopAllIsReverse() {
        RecordingSink sink = new RecordingSink();
        ModuleRegistry registry = new ModuleRegistry(sink, new FakeOptionalModProbe(),
                new MemoryConfigFileOps(), new FileSecretStore(new MemoryConfigFileOps()));
        List<String> trace = new ArrayList<>();
        TestModule core = new TestModule(descriptor("core", true, true, Set.of(), Set.of(), 1, 1), trace);
        TestModule zeta = new TestModule(descriptor("zeta", false, true, Set.of("alpha"), Set.of(), 1, 1), trace);
        TestModule alpha = new TestModule(descriptor("alpha", false, true, Set.of("core"), Set.of(), 0, 1), trace);
        TestModule beta = new TestModule(descriptor("beta", false, true, Set.of("alpha"), Set.of(), 1, 1), trace);
        registry.registerDiscovered(List.of(candidate(zeta), candidate(beta), candidate(alpha), candidate(core)));
        registry.installAll();
        for (TestModule module : List.of(core, alpha, beta, zeta)) {
            ModuleStatus status = registry.status(id(module.name)).orElseThrow();
            assertEquals(ModuleState.ENABLED, status.state(), module.name);
            assertEquals(null, status.reasonCode());
            assertEquals(2L, status.revision());
        }
        assertEquals(List.of("core:create", "core:load", "core:enable",
                "alpha:create", "alpha:load", "alpha:enable",
                "beta:create", "beta:load", "beta:enable",
                "zeta:create", "zeta:load", "zeta:enable"), trace);
        assertTrue(registry.disable(id("core"), DisableReason.USER) == false);
        assertEquals(ModuleState.ENABLED, registry.status(id("core")).orElseThrow().state());
        assertTrue(sink.withCode("RTS-MOD-010").size() >= 1);
        registry.stopAll();
        assertEquals(List.of("zeta:disable", "zeta:unload", "beta:disable", "beta:unload",
                "alpha:disable", "alpha:unload", "core:disable", "core:unload"), trace.subList(12, trace.size()));
        assertEquals(ModuleState.DISABLED, registry.status(id("zeta")).orElseThrow().state());
        assertEquals(ModuleState.DISABLED, registry.status(id("alpha")).orElseThrow().state());
        assertEquals(ModuleState.DISABLED, registry.status(id("core")).orElseThrow().state());
    }

    @Test
    void disabledDefaultNeverCreatesOrLoadsAndOnlyRestartWithConfigEnables() {
        RecordingSink sink = new RecordingSink();
        MemoryConfigFileOps files = new MemoryConfigFileOps();
        ModuleRegistry registry = new ModuleRegistry(sink, new FakeOptionalModProbe(), files, new FileSecretStore(files));
        List<String> trace = new ArrayList<>();
        TestModule alpha = new TestModule(descriptor("alpha", false, false, Set.of(), Set.of(), 1, 1), trace);
        registry.registerDiscovered(List.of(candidate(alpha)));
        registry.installAll();
        ModuleStatus status = registry.status(id("alpha")).orElseThrow();
        assertEquals(ModuleState.DISABLED, status.state());
        assertTrue(trace.isEmpty());
        assertFalse(registry.config().value("rts.core.module.alpha.enabled", Boolean.class));
        assertTrue(registry.extensions().contributions(com.gtnhrts.rts.core.module.config.ConfigSchemaRegistry.POINT).isEmpty());
        assertTrue(registry.config().set("rts.core.module.alpha.enabled", true).accepted());
        registry.installAll();
        assertEquals(ModuleState.DISABLED, registry.status(id("alpha")).orElseThrow().state());
        assertTrue(trace.isEmpty());

        ModuleRegistry restarted = new ModuleRegistry(new RecordingSink(), new FakeOptionalModProbe(), files, new FileSecretStore(files));
        List<String> restartedTrace = new ArrayList<>();
        TestModule again = new TestModule(descriptor("alpha", false, false, Set.of(), Set.of(), 1, 1), restartedTrace);
        restarted.registerDiscovered(List.of(candidate(again)));
        restarted.installAll();
        assertEquals(ModuleState.ENABLED, restarted.status(id("alpha")).orElseThrow().state());
        assertEquals(List.of("alpha:create", "alpha:load", "alpha:enable"), restartedTrace);
    }

    @Test
    void invalidIdDuplicateAndIncompatibleApiAreUnavailableWithoutBreakingCore() {
        RecordingSink sink = new RecordingSink();
        ModuleRegistry registry = new ModuleRegistry(sink, new FakeOptionalModProbe(),
                new MemoryConfigFileOps(), new FileSecretStore(new MemoryConfigFileOps()));
        List<String> trace = new ArrayList<>();
        TestModule core = new TestModule(descriptor("core", true, true, Set.of(), Set.of(), 1, 1), trace);
        TestModule good = new TestModule(descriptor("good", false, true, Set.of(), Set.of(), 1, 1), trace);
        TestModule badUpper = new TestModule(descriptor("Bad", false, true, Set.of(), Set.of(), 1, 1), trace);
        TestModule incompatible = new TestModule(descriptor("future", false, true, Set.of(), Set.of(), 2, 3), trace);
        TestModule duplicate = new TestModule(descriptor("good", false, false, Set.of(), Set.of(), 1, 1), trace);
        registry.registerDiscovered(List.of(candidate(core), candidate(good), candidate(badUpper),
                candidate(incompatible), candidate(duplicate)));
        assertTrue(registry.status(id("Bad")).isEmpty());
        registry.installAll();
        assertEquals(ModuleState.ENABLED, registry.status(id("core")).orElseThrow().state());
        assertEquals(ModuleState.ENABLED, registry.status(id("good")).orElseThrow().state());
        ModuleStatus future = registry.status(id("future")).orElseThrow();
        assertEquals(ModuleState.UNAVAILABLE, future.state());
        assertEquals("RTS-MOD-005", future.reasonCode());
        assertTrue(sink.withCode("RTS-MOD-001").size() >= 2);
        assertFalse(trace.contains("Bad:create"));
        assertFalse(trace.contains("future:create"));
        assertEquals(0, registry.services().find(Integer.class).isPresent() ? 1 : 0);
    }
}
