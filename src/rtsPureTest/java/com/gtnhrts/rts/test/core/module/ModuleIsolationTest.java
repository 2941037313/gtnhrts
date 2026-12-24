package com.gtnhrts.rts.test.core.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.core.module.config.FileSecretStore;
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

final class ModuleIsolationTest {

    private static ModuleRegistry registry(RecordingSink sink, FakeOptionalModProbe probe) {
        MemoryConfigFileOps files = new MemoryConfigFileOps();
        return new ModuleRegistry(sink, probe, files, new FileSecretStore(files));
    }

    @Test
    void missingDependencyIsUnavailableWhileCoreAndIndependentModuleContinue() {
        RecordingSink sink = new RecordingSink();
        ModuleRegistry registry = registry(sink, new FakeOptionalModProbe());
        List<String> trace = new ArrayList<>();
        TestModule core = new TestModule(ModuleLifecycleTest.descriptor("core", true, true, Set.of(), Set.of(), 1, 1), trace);
        TestModule alpha = new TestModule(ModuleLifecycleTest.descriptor("alpha", false, true, Set.of("ghost"), Set.of(), 1, 1), trace);
        TestModule beta = new TestModule(ModuleLifecycleTest.descriptor("beta", false, true, Set.of("core"), Set.of(), 1, 1), trace);
        registry.registerDiscovered(List.of(ModuleLifecycleTest.candidate(alpha),
                ModuleLifecycleTest.candidate(core), ModuleLifecycleTest.candidate(beta)));
        registry.installAll();
        assertEquals(ModuleState.ENABLED, registry.status(ModuleLifecycleTest.id("core")).orElseThrow().state());
        assertEquals(ModuleState.ENABLED, registry.status(ModuleLifecycleTest.id("beta")).orElseThrow().state());
        var status = registry.status(ModuleLifecycleTest.id("alpha")).orElseThrow();
        assertEquals(ModuleState.UNAVAILABLE, status.state());
        assertEquals("RTS-MOD-002", status.reasonCode());
        assertEquals(List.of("ghost"), status.missing());
        assertFalse(trace.contains("alpha:create"));
        assertEquals(List.of("core:create", "core:load", "core:enable", "beta:create", "beta:load", "beta:enable"), trace);
        assertTrue(sink.withCode("RTS-MOD-002").stream().anyMatch(e -> e.moduleId().equals("alpha")));
    }

    @Test
    void cycleMembersAreUnavailableAndDoNotBlockIndependentBranch() {
        RecordingSink sink = new RecordingSink();
        ModuleRegistry registry = registry(sink, new FakeOptionalModProbe());
        List<String> trace = new ArrayList<>();
        TestModule core = new TestModule(ModuleLifecycleTest.descriptor("core", true, true, Set.of(), Set.of(), 1, 1), trace);
        TestModule aa = new TestModule(ModuleLifecycleTest.descriptor("aa", false, true, Set.of("bb"), Set.of(), 1, 1), trace);
        TestModule bb = new TestModule(ModuleLifecycleTest.descriptor("bb", false, true, Set.of("aa"), Set.of(), 1, 1), trace);
        TestModule cc = new TestModule(ModuleLifecycleTest.descriptor("cc", false, true, Set.of("aa"), Set.of(), 1, 1), trace);
        TestModule good = new TestModule(ModuleLifecycleTest.descriptor("good", false, true, Set.of("core"), Set.of(), 1, 1), trace);
        registry.registerDiscovered(List.of(ModuleLifecycleTest.candidate(core), ModuleLifecycleTest.candidate(aa),
                ModuleLifecycleTest.candidate(bb), ModuleLifecycleTest.candidate(cc), ModuleLifecycleTest.candidate(good)));
        registry.installAll();
        for (String name : List.of("aa", "bb", "cc")) {
            var status = registry.status(ModuleLifecycleTest.id(name)).orElseThrow();
            assertEquals(ModuleState.UNAVAILABLE, status.state(), name);
            assertEquals("RTS-MOD-002", status.reasonCode(), name);
            assertFalse(trace.contains(name + ":create"), name);
        }
        assertEquals(ModuleState.ENABLED, registry.status(ModuleLifecycleTest.id("good")).orElseThrow().state());
        assertEquals(ModuleState.ENABLED, registry.status(ModuleLifecycleTest.id("core")).orElseThrow().state());
    }

    @Test
    void optionalModMissingOrIncompatibleIsolatesOnlyThatModule() {
        RecordingSink sink = new RecordingSink();
        FakeOptionalModProbe probe = new FakeOptionalModProbe().missing("absentmod").incompatible("oldmod", "incompatible-version");
        ModuleRegistry registry = registry(sink, probe);
        List<String> trace = new ArrayList<>();
        TestModule core = new TestModule(ModuleLifecycleTest.descriptor("core", true, true, Set.of(), Set.of(), 1, 1), trace);
        TestModule needsMissing = new TestModule(ModuleLifecycleTest.descriptor("miss", false, true, Set.of(),
                Set.of("absentmod"), 1, 1), trace);
        TestModule needsOld = new TestModule(ModuleLifecycleTest.descriptor("old", false, true, Set.of(),
                Set.of("oldmod"), 1, 1), trace);
        TestModule fine = new TestModule(ModuleLifecycleTest.descriptor("fine", false, true, Set.of(), Set.of("goodmod"), 1, 1), trace);
        probe.present("goodmod", "1.2.3");
        registry.registerDiscovered(List.of(ModuleLifecycleTest.candidate(core), ModuleLifecycleTest.candidate(needsMissing),
                ModuleLifecycleTest.candidate(needsOld), ModuleLifecycleTest.candidate(fine)));
        registry.installAll();
        var miss = registry.status(ModuleLifecycleTest.id("miss")).orElseThrow();
        assertEquals(ModuleState.UNAVAILABLE, miss.state());
        assertEquals("RTS-MOD-003", miss.reasonCode());
        assertEquals(List.of("absentmod"), miss.missing());
        var old = registry.status(ModuleLifecycleTest.id("old")).orElseThrow();
        assertEquals(ModuleState.UNAVAILABLE, old.state());
        assertEquals("RTS-MOD-003", old.reasonCode());
        assertEquals(List.of("oldmod"), old.missing());
        assertEquals(ModuleState.ENABLED, registry.status(ModuleLifecycleTest.id("fine")).orElseThrow().state());
        assertFalse(trace.contains("miss:create"));
        assertFalse(trace.contains("old:create"));
        assertTrue(sink.withCode("RTS-MOD-003").size() == 2);
    }
}
