package com.gtnhrts.rts.test.core.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.ext.Contribution;
import com.gtnhrts.rts.api.ext.ExtensionPoint;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.core.module.config.FileSecretStore;
import com.gtnhrts.rts.core.module.lifecycle.DisableReason;
import com.gtnhrts.rts.core.module.registry.ModuleCandidate;
import com.gtnhrts.rts.core.module.registry.ModuleRegistry;
import com.gtnhrts.rts.test.core.module.ModuleLifecycleTest.TestModule;
import com.gtnhrts.rts.test.core.module.ModuleLifecycleTest;
import com.gtnhrts.rts.test.core.module.testkit.FakeOptionalModProbe;
import com.gtnhrts.rts.test.core.module.testkit.MemoryConfigFileOps;
import com.gtnhrts.rts.test.core.module.testkit.RecordingSink;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ModuleFailureTest {

    private static ModuleRegistry registry(RecordingSink sink) {
        MemoryConfigFileOps files = new MemoryConfigFileOps();
        return new ModuleRegistry(sink, new FakeOptionalModProbe(), files, new FileSecretStore(files));
    }

    @Test
    void factoryLoadAndEnableFailuresAreIsolatedAsMod004WithOneDiagnostic() {
        RecordingSink sink = new RecordingSink();
        ModuleRegistry registry = registry(sink);
        List<String> trace = new ArrayList<>();
        TestModule core = new TestModule(ModuleLifecycleTest.descriptor("core", true, true, Set.of(), Set.of(), 1, 1), trace);
        TestModule factoryBad = new TestModule(ModuleLifecycleTest.descriptor("factorybad", false, true, Set.of(), Set.of(), 1, 1), trace);
        TestModule loadBad = new TestModule(ModuleLifecycleTest.descriptor("loadbad", false, true, Set.of(), Set.of(), 1, 1), trace);
        loadBad.loadFailure = new IllegalStateException("load");
        TestModule enableBad = new TestModule(ModuleLifecycleTest.descriptor("enablebad", false, true, Set.of(), Set.of(), 1, 1), trace);
        enableBad.enableFailure = new RuntimeException("enable");
        TestModule good = new TestModule(ModuleLifecycleTest.descriptor("good", false, true, Set.of(), Set.of(), 1, 1), trace);
        ModuleCandidate badFactory = new ModuleCandidate(factoryBad.descriptor(), () -> {
            throw new ExceptionInInitializerError("class load");
        }, "test");
        registry.registerDiscovered(List.of(ModuleLifecycleTest.candidate(core), badFactory,
                ModuleLifecycleTest.candidate(loadBad), ModuleLifecycleTest.candidate(enableBad),
                ModuleLifecycleTest.candidate(good)));
        registry.installAll();
        for (String name : List.of("factorybad", "loadbad", "enablebad")) {
            var status = registry.status(ModuleLifecycleTest.id(name)).orElseThrow();
            assertEquals(ModuleState.FAILED, status.state(), name);
            assertEquals("RTS-MOD-004", status.reasonCode(), name);
            assertEquals(1L, sink.withCode("RTS-MOD-004").stream()
                    .filter(e -> e.moduleId().equals(name)).count(), name);
        }
        assertEquals(ModuleState.ENABLED, registry.status(ModuleLifecycleTest.id("good")).orElseThrow().state());
        assertEquals(ModuleState.ENABLED, registry.status(ModuleLifecycleTest.id("core")).orElseThrow().state());
        assertTrue(trace.contains("good:enable"));
        // Failures are terminal in this session; another install pass does not retry them.
        sink.clear();
        registry.installAll();
        assertEquals(ModuleState.FAILED, registry.status(ModuleLifecycleTest.id("loadbad")).orElseThrow().state());
        assertTrue(sink.events().isEmpty());
    }

    @Test
    void runtimeFailureIsolatesModuleAndDisableStillReachesDisabledWhenHookThrows() {
        RecordingSink sink = new RecordingSink();
        ModuleRegistry registry = registry(sink);
        List<String> trace = new ArrayList<>();
        TestModule core = new TestModule(ModuleLifecycleTest.descriptor("core", true, true, Set.of(), Set.of(), 1, 1), trace);
        TestModule alpha = new TestModule(ModuleLifecycleTest.descriptor("alpha", false, true, Set.of(), Set.of(), 1, 1), trace);
        alpha.disableFailure = new IllegalStateException("cleanup");
        TestModule beta = new TestModule(ModuleLifecycleTest.descriptor("beta", false, true, Set.of("alpha"), Set.of(), 1, 1), trace);
        registry.registerDiscovered(List.of(ModuleLifecycleTest.candidate(core), ModuleLifecycleTest.candidate(alpha),
                ModuleLifecycleTest.candidate(beta)));
        registry.installAll();
        assertTrue(registry.reportRuntimeFailure(ModuleLifecycleTest.id("core"), null, new RuntimeException("boom")));
        var coreStatus = registry.status(ModuleLifecycleTest.id("core")).orElseThrow();
        assertEquals(ModuleState.FAILED, coreStatus.state());
        assertEquals("RTS-MOD-012", coreStatus.reasonCode());
        assertEquals(1L, sink.withCode("RTS-MOD-012").size());
        // alpha/beta were already enabled before core's runtime failure; they stay isolated.
        assertEquals(ModuleState.ENABLED, registry.status(ModuleLifecycleTest.id("alpha")).orElseThrow().state());

        assertTrue(registry.disable(ModuleLifecycleTest.id("alpha"), DisableReason.USER));
        var alphaStatus = registry.status(ModuleLifecycleTest.id("alpha")).orElseThrow();
        assertEquals(ModuleState.DISABLED, alphaStatus.state());
        assertEquals(1L, sink.withCode("RTS-MOD-007").stream()
                .filter(e -> e.moduleId().equals("alpha")).count());
        assertTrue(trace.contains("alpha:disable"));
        assertTrue(trace.contains("alpha:unload"));
        assertTrue(registry.disable(ModuleLifecycleTest.id("alpha"), DisableReason.HEALTH));
        assertFalse(registry.reportRuntimeFailure(ModuleLifecycleTest.id("alpha"), "RTS-MOD-007", new RuntimeException()));
        assertFalse(registry.disable(ModuleLifecycleTest.id("missing"), DisableReason.USER));
    }

    @Test
    void serviceAndExtensionRegistrationEnforceOwnerAndConflictsWithoutReplacingExisting() {
        RecordingSink sink = new RecordingSink();
        ModuleRegistry registry = registry(sink);
        List<String> trace = new ArrayList<>();
        ExtensionPoint<String> point = new ExtensionPoint<String>() {
            @Override public String id() { return "rts.test.point"; }
            @Override public Class<String> type() { return String.class; }
        };
        TestModule core = new TestModule(ModuleLifecycleTest.descriptor("core", true, true, Set.of(), Set.of(), 1, 1), trace);
        TestModule alpha = new TestModule(ModuleLifecycleTest.descriptor("alpha", false, true, Set.of(), Set.of(), 1, 1), trace);
        alpha.loadAction = ctx -> {
            ctx.services().register(String.class, "owned-service", ctx.moduleId());
            ctx.services().register(Integer.class, Integer.valueOf(7), new ModuleId("other"));
            ctx.extensions().contribute(new Contribution<>(point, ctx.moduleId(), "owned-contribution", 3));
            ctx.extensions().contribute(new Contribution<>(point, ctx.moduleId(), "owned-contribution", 9));
            ctx.extensions().contribute(new Contribution<>(point, new ModuleId("other"), "hijack", 99));
        };
        registry.registerDiscovered(List.of(ModuleLifecycleTest.candidate(core), ModuleLifecycleTest.candidate(alpha)));
        registry.installAll();
        assertEquals(ModuleState.ENABLED, registry.status(ModuleLifecycleTest.id("alpha")).orElseThrow().state());
        assertEquals(Optional.of("owned-service"), registry.services().find(String.class));
        assertEquals(Set.of(ModuleLifecycleTest.id("alpha")), registry.services().ownersOf(String.class));
        assertEquals(Optional.empty(), registry.services().find(Integer.class));
        assertEquals("owned-service", registry.services().require(String.class));
        List<Contribution<String>> contributions = registry.extensions().contributions(point);
        assertEquals(1, contributions.size());
        assertEquals("owned-contribution", contributions.get(0).value());
        assertEquals(3, contributions.get(0).priority());
        assertEquals(3L, sink.withCode("RTS-MOD-010").size());
    }

    @Test
    void contributionsFromDifferentOwnersAreOrderedByPriorityThenStableArrival() {
        RecordingSink sink = new RecordingSink();
        ModuleRegistry registry = registry(sink);
        List<String> trace = new ArrayList<>();
        ExtensionPoint<String> point = new ExtensionPoint<String>() {
            @Override public String id() { return "rts.test.ordered"; }
            @Override public Class<String> type() { return String.class; }
        };
        TestModule core = new TestModule(ModuleLifecycleTest.descriptor("core", true, true, Set.of(), Set.of(), 1, 1), trace);
        TestModule alpha = new TestModule(ModuleLifecycleTest.descriptor("alpha", false, true, Set.of(), Set.of(), 1, 1), trace);
        TestModule beta = new TestModule(ModuleLifecycleTest.descriptor("beta", false, true, Set.of(), Set.of(), 1, 1), trace);
        TestModule gamma = new TestModule(ModuleLifecycleTest.descriptor("gamma", false, true, Set.of(), Set.of(), 1, 1), trace);
        alpha.loadAction = ctx -> ctx.extensions().contribute(new Contribution<>(point, ctx.moduleId(), "alpha", 1));
        beta.loadAction = ctx -> ctx.extensions().contribute(new Contribution<>(point, ctx.moduleId(), "beta", 5));
        gamma.loadAction = ctx -> ctx.extensions().contribute(new Contribution<>(point, ctx.moduleId(), "gamma", 5));
        registry.registerDiscovered(List.of(ModuleLifecycleTest.candidate(gamma), ModuleLifecycleTest.candidate(beta),
                ModuleLifecycleTest.candidate(alpha), ModuleLifecycleTest.candidate(core)));
        registry.installAll();
        List<String> values = new ArrayList<>();
        for (Contribution<String> c : registry.extensions().contributions(point)) {
            values.add(c.value());
        }
        // Installation order is alpha, beta, gamma, so equal priority 5 keeps beta before gamma.
        assertEquals(List.of("beta", "gamma", "alpha"), values);
        registry.disable(ModuleLifecycleTest.id("beta"), DisableReason.USER);
        assertEquals(List.of("gamma", "alpha"), registry.extensions().contributions(point).stream().map(Contribution::value).toList());
    }
}
