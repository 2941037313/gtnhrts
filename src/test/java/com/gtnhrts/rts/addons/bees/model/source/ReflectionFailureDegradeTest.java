package com.gtnhrts.rts.addons.bees.model.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.bees.model.BeeCatalog;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics;
import com.gtnhrts.rts.addons.bees.model.BeeHiveKind;
import com.gtnhrts.rts.addons.bees.model.BeeHiveModel;
import com.gtnhrts.rts.addons.bees.model.BeeHiveState;
import com.gtnhrts.rts.addons.bees.model.source.BeeReflectionAccess.Outcome;
import com.gtnhrts.rts.addons.bees.model.source.BeeReflectionAccess.ReadResult;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** P125 boundary 2/8/10: reflection failures degrade to 102, refusals to 110, never to defaults. */
final class ReflectionFailureDegradeTest {

    private static final WorldPos POS = new WorldPos(0, new BlockPos(8, 70, 8));

    private static final AtomicBoolean INIT_PROBE_TOUCHED = new AtomicBoolean(false);
    private static Path compiledMods;

    /** Public target for successful whitelisted reads. */
    public static final class FakeProbe {
        public static int NUMBER = 7;
        public static final AtomicInteger STATIC_CALLS = new AtomicInteger();
        public String name = "ok";

        public FakeProbe() {
        }

        public String hello() {
            return "hi";
        }

        public String explode() {
            throw new IllegalStateException("boom secret message");
        }

        public static String staticMethod() {
            STATIC_CALLS.incrementAndGet();
            return "static-ok";
        }
    }

    public static final class InitProbe {
        static {
            INIT_PROBE_TOUCHED.set(true);
        }

        public static String value() {
            return "value";
        }
    }

    private static final class FakeLoader extends ClassLoader {
        private final Map<String, Class<?>> present = new HashMap<>();
        int loads;

        FakeLoader() {
            super(null);
        }

        FakeLoader with(String name, Class<?> type) {
            present.put(name, type);
            return this;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            loads++;
            Class<?> found = present.get(name);
            if (found != null) {
                return found;
            }
            throw new ClassNotFoundException(name);
        }
    }

    @BeforeEach
    void reset() {
        INIT_PROBE_TOUCHED.set(false);
        FakeProbe.STATIC_CALLS.set(0);
    }

    /** Compiles empty presence classes with the real binary names into a private directory. */
    @BeforeAll
    static void compilePresenceClasses() throws IOException {
        Path root = Files.createTempDirectory("rts-p125-reflection-mods");
        Path sources = root.resolve("sources");
        Path classes = root.resolve("classes");
        Files.createDirectories(sources);
        Files.createDirectories(classes);
        List<String> names = List.of("forestry.Forestry", "net.bdew.gendustry.Gendustry",
                "com.gtnewhorizons.cropsnh.CropsNH");
        List<String> files = new java.util.ArrayList<>();
        for (String name : names) {
            int dot = name.lastIndexOf('.');
            Path dir = sources.resolve(name.substring(0, dot).replace('.', '/'));
            Files.createDirectories(dir);
            Path file = dir.resolve(name.substring(dot + 1) + ".java");
            Files.writeString(file, "package " + name.substring(0, dot) + "; public class "
                    + name.substring(dot + 1) + " {}", StandardCharsets.UTF_8);
            files.add(file.toString());
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertTrue(compiler != null, "the Gradle test toolchain must provide javac");
        List<String> arguments = new java.util.ArrayList<>(List.of("-d", classes.toString()));
        arguments.addAll(files);
        assertEquals(0, compiler.run(null, null, null, arguments.toArray(String[]::new)));
        compiledMods = classes;
    }

    private static URLClassLoader modLoader() {
        try {
            return new URLClassLoader(new URL[] {compiledMods.toUri().toURL()}, null);
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static BeeReflectionAccess.Whitelist whitelist(String className) {
        return BeeReflectionAccess.Whitelist.builder()
                .allowField(className, "NUMBER")
                .allowField(className, "name")
                .allowField(className, "missingField")
                .allowMethod(className, "hello", 0)
                .allowMethod(className, "hello", 1)
                .allowMethod(className, "explode", 0)
                .allowMethod(className, "staticMethod", 0)
                .allowMethod(className, "missingMethod", 0)
                .build();
    }

    private static BeeReflectionAccess accessForFakeProbe() {
        return new BeeReflectionAccess(ReflectionFailureDegradeTest.class.getClassLoader(),
                whitelist(FakeProbe.class.getName()), () -> true);
    }

    private static WorldSnapshot hiveSnapshot(String blockId) {
        WorldPos origin = new WorldPos(0, new BlockPos(0, 64, 0));
        BlockView block = new BlockView(POS.pos(), blockId, "", true, false, false, false, false, false, Set.of(),
                new Observation(25L, 1L, "test", Confidence.OBSERVED));
        return new WorldSnapshot(1L, 0, 25L, new Observation(25L, 1L, "test", Confidence.OBSERVED),
                new PlayerView(origin, origin, BlockFace.NORTH, true, false, 0L), List.of(block), List.of());
    }

    @Test
    void whitelistedReadsSucceedWithoutInitializationOrWrites() {
        String name = FakeProbe.class.getName();
        BeeReflectionAccess access = accessForFakeProbe();
        ReadResult<Object> number = access.readStaticField(name, "NUMBER");
        assertEquals(Outcome.OK, number.outcome());
        assertNull(number.diagnostic());
        assertEquals(7, number.value());
        assertEquals(7, number.orElse(99));

        FakeProbe probe = new FakeProbe();
        ReadResult<Object> instanceField = access.readField(probe, name, "name");
        assertEquals(Outcome.OK, instanceField.outcome());
        assertEquals("ok", instanceField.value());
        ReadResult<Object> hello = access.invokeNoArg(probe, name, "hello");
        assertEquals(Outcome.OK, hello.outcome());
        assertEquals("hi", hello.value());
        ReadResult<Object> staticCall = access.invokeStaticNoArg(name, "staticMethod");
        assertEquals(Outcome.OK, staticCall.outcome());
        assertEquals("static-ok", staticCall.value());
        assertEquals(1, FakeProbe.STATIC_CALLS.get());
        // Reading public fields and invoking getters never changes values.
        assertEquals("ok", probe.name);
        assertEquals(7, FakeProbe.NUMBER);

        // Class loading through the gateway uses initialize=false.
        BeeReflectionAccess lazy = new BeeReflectionAccess(ReflectionFailureDegradeTest.class.getClassLoader(),
                BeeReflectionAccess.Whitelist.builder().allowClass(InitProbe.class.getName()).build(), () -> true);
        ReadResult<Class<?>> loaded = lazy.loadClass(InitProbe.class.getName());
        assertTrue(loaded.ok());
        assertFalse(INIT_PROBE_TOUCHED.get());
    }

    @Test
    void anythingOutsideTheWhitelistIsRefusedWith110BeforeReflection() {
        BeeReflectionAccess access = accessForFakeProbe();
        ReadResult<Class<?>> runtime = access.loadClass("java.lang.Runtime");
        assertEquals(Outcome.DENIED, runtime.outcome());
        assertTrue(runtime.denied());
        assertEquals("RTS-BEES-110", runtime.diagnostic().code());
        assertEquals("rts.bees.model.diag.110", runtime.diagnostic().messageKey());
        assertTrue(runtime.diagnostic().detail().startsWith("classNotWhitelisted:"));
        assertNull(runtime.value());

        ReadResult<Object> systemOut = access.readStaticField("java.lang.System", "out");
        assertEquals(Outcome.DENIED, systemOut.outcome());
        assertEquals("RTS-BEES-110", systemOut.diagnostic().code());
        assertTrue(systemOut.diagnostic().detail().contains("fieldNotWhitelisted"));
        ReadResult<Object> exec = access.invokeStatic("java.lang.Runtime", "getRuntime", new Class<?>[0]);
        assertEquals(Outcome.DENIED, exec.outcome());
        assertEquals("RTS-BEES-110", exec.diagnostic().code());
        assertTrue(exec.diagnostic().detail().contains("methodNotWhitelisted"));

        String name = FakeProbe.class.getName();
        FakeProbe probe = new FakeProbe();
        ReadResult<Object> secretField = access.readField(probe, name, "secret");
        assertEquals(Outcome.DENIED, secretField.outcome());
        assertEquals("RTS-BEES-110", secretField.diagnostic().code());
        // Arity is part of the whitelist: hello/0 and hello/1 are allowed, hello/2 is not.
        ReadResult<Object> wrongArity = access.invoke(probe, name, "hello",
                new Class<?>[] {String.class, int.class}, "x", 1);
        assertEquals(Outcome.DENIED, wrongArity.outcome());
        assertEquals("RTS-BEES-110", wrongArity.diagnostic().code());
        assertTrue(wrongArity.diagnostic().detail().contains("methodNotWhitelisted"));

    }

    @Test
    void offMainThreadAccessIsRefusedWith110() {
        String name = FakeProbe.class.getName();
        BeeReflectionAccess offThread = new BeeReflectionAccess(ReflectionFailureDegradeTest.class.getClassLoader(),
                whitelist(name), () -> false);
        ReadResult<Object> field = offThread.readStaticField(name, "NUMBER");
        assertEquals(Outcome.DENIED, field.outcome());
        assertEquals("RTS-BEES-110", field.diagnostic().code());
        assertEquals("reflectionOffMainThread", field.diagnostic().detail());
        ReadResult<Object> method = offThread.invokeStaticNoArg(name, "staticMethod");
        assertEquals(Outcome.DENIED, method.outcome());
        assertEquals("reflectionOffMainThread", method.diagnostic().detail());
        assertEquals(0, FakeProbe.STATIC_CALLS.get());
        assertThrows(NullPointerException.class, () -> new BeeReflectionAccess(null, whitelist(name), () -> true));
        assertThrows(NullPointerException.class, () -> new BeeReflectionAccess(
                ReflectionFailureDegradeTest.class.getClassLoader(), null, () -> true));
        assertThrows(NullPointerException.class, () -> new BeeReflectionAccess(
                ReflectionFailureDegradeTest.class.getClassLoader(), whitelist(name), null));
    }

    @Test
    void missingMembersAndFailedInvocationDegradeTo102WithoutLeakingExceptionText() {
        BeeReflectionAccess access = accessForFakeProbe();
        String name = FakeProbe.class.getName();
        FakeProbe probe = new FakeProbe();
        ReadResult<Object> missingField = access.readStaticField(name, "missingField");
        assertEquals(Outcome.MISSING, missingField.outcome());
        assertEquals("RTS-BEES-102", missingField.diagnostic().code());
        assertEquals("rts.bees.model.diag.102", missingField.diagnostic().messageKey());
        assertTrue(missingField.diagnostic().detail().startsWith("fieldUnavailable:"));
        ReadResult<Object> missingMethod = access.invokeNoArg(probe, name, "missingMethod");
        assertEquals(Outcome.MISSING, missingMethod.outcome());
        assertEquals("RTS-BEES-102", missingMethod.diagnostic().code());
        assertTrue(missingMethod.diagnostic().detail().contains("methodUnavailable"));
        ReadResult<Object> thrown = access.invokeNoArg(probe, name, "explode");
        assertEquals(Outcome.FAILED, thrown.outcome());
        assertEquals("RTS-BEES-102", thrown.diagnostic().code());
        assertEquals("methodThrew:explode", thrown.diagnostic().detail());
        assertFalse(thrown.diagnostic().detail().contains("boom"));
        assertFalse(thrown.diagnostic().detail().contains("secret"));

        // Static/instance and target type mismatches are stable 102 failures.
        ReadResult<Object> fieldOnWrongTarget = access.readField("not a probe", name, "name");
        assertEquals(Outcome.FAILED, fieldOnWrongTarget.outcome());
        assertEquals("RTS-BEES-102", fieldOnWrongTarget.diagnostic().code());
        assertEquals("fieldTargetTypeMismatch:name", fieldOnWrongTarget.diagnostic().detail());
        ReadResult<Object> methodOnWrongTarget = access.invokeNoArg("not a probe", name, "hello");
        assertEquals(Outcome.FAILED, methodOnWrongTarget.outcome());
        assertEquals("methodTargetTypeMismatch:hello", methodOnWrongTarget.diagnostic().detail());
        ReadResult<Object> staticFieldViaInstance = access.readField(probe, name, "NUMBER");
        assertEquals(Outcome.FAILED, staticFieldViaInstance.outcome());
        assertEquals("fieldNotInstance:NUMBER", staticFieldViaInstance.diagnostic().detail());
        ReadResult<Object> instanceMethodViaStatic = access.invokeStaticNoArg(name, "hello");
        assertEquals(Outcome.FAILED, instanceMethodViaStatic.outcome());
        assertEquals("methodNotStatic:hello", instanceMethodViaStatic.diagnostic().detail());
        ReadResult<Object> staticMethodViaInstance = access.invokeNoArg(probe, name, "staticMethod");
        assertEquals(Outcome.FAILED, staticMethodViaInstance.outcome());
        assertEquals("methodNotInstance:staticMethod", staticMethodViaInstance.diagnostic().detail());

        // Missing target is 102 MISSING, never a NullPointerException.
        ReadResult<Object> nullFieldTarget = access.readField(null, name, "name");
        assertEquals(Outcome.MISSING, nullFieldTarget.outcome());
        assertEquals("fieldTargetMissing:name", nullFieldTarget.diagnostic().detail());
        ReadResult<Object> nullMethodTarget = access.invokeNoArg(null, name, "hello");
        assertEquals(Outcome.MISSING, nullMethodTarget.outcome());
        assertEquals("methodTargetMissing:hello", nullMethodTarget.diagnostic().detail());
        assertThrows(IllegalArgumentException.class, () -> access.invoke(probe, name, "hello",
                new Class<?>[] {String.class}, "a", "too many"));

        // loadClass failure is 102 classUnavailable.
        String forestryLoad = "forestry.Forestry";
        BeeReflectionAccess.Whitelist allowOnly = BeeReflectionAccess.Whitelist.builder()
                .allowClass("forestry.api.apiculture.BeeManager").build();
        ReadResult<Class<?>> unavailable = new BeeReflectionAccess(new FakeLoader(), allowOnly, () -> true)
                .loadClass("forestry.api.apiculture.BeeManager");
        assertEquals(Outcome.MISSING, unavailable.outcome());
        assertEquals("RTS-BEES-102", unavailable.diagnostic().code());
        assertEquals("classUnavailable:forestry.api.apiculture.BeeManager", unavailable.diagnostic().detail());
        assertFalse(forestryLoad.isEmpty());
    }

    @Test
    void whitelistBuilderRejectsWriteLikeOrMalformedEntries() {
        String name = FakeProbe.class.getName();
        for (String forbidden : List.of("setValue", "setX", "writeField", "removeAll", "clearAll", "deleteX",
                "dropX", "insertX", "putX", "openX", "clickX", "useX")) {
            assertThrows(IllegalArgumentException.class, () -> BeeReflectionAccess.Whitelist.builder()
                    .allowMethod(name, forbidden, 0), forbidden);
        }
        assertThrows(IllegalArgumentException.class, () -> BeeReflectionAccess.Whitelist.builder()
                .allowMethod(name, "hello", -1));
        assertThrows(IllegalArgumentException.class, () -> BeeReflectionAccess.Whitelist.builder()
                .allowMethod(name, "hello", 5));
        assertThrows(IllegalArgumentException.class, () -> BeeReflectionAccess.Whitelist.builder()
                .allowClass("NoDot"));
        assertThrows(IllegalArgumentException.class, () -> BeeReflectionAccess.Whitelist.builder()
                .allowField(name, "bad field"));
        assertThrows(NullPointerException.class, () -> BeeReflectionAccess.Whitelist.builder()
                .allowField(null, "x"));
        BeeReflectionAccess.Whitelist whitelist = BeeReflectionAccess.Whitelist.builder()
                .allowField(name, "NUMBER").build();
        assertTrue(whitelist.allowsClass(name));
        assertTrue(whitelist.allowsField(name, "NUMBER"));
        assertFalse(whitelist.allowsField(name, "name"));
        assertFalse(whitelist.allowsMethod(name, "hello", 0));
        assertFalse(whitelist.allowsMethod("other.Class", "hello", 0));
        assertTrue(whitelist.classes().contains(name));
    }

    @Test
    void presentModWithMissingApiMembersDegradesSourcesToPartial102() {
        ClassLoader forestryLoader = modLoader();
        ForestryBeeSource forestry = ForestryBeeSource.enabled(forestryLoader, id -> "4.2.5", () -> true, null);
        assertEquals(BeeDiagnostics.SourceStatus.READY, forestry.probe().status());
        BeeCatalog partial = forestry.catalog();
        assertEquals(BeeDiagnostics.SourceStatus.PARTIAL, partial.status());
        assertTrue(partial.species().isEmpty());
        assertTrue(partial.hasDiagnostic(BeeDiagnostics.REFLECTION_DEGRADED));
        assertEquals("classUnavailable:forestry.api.genetics.AlleleManager", partial.diagnostics().get(0).detail());

        // Off-main-thread disables even a present mod with 110, not 101.
        ForestryBeeSource offThread = ForestryBeeSource.enabled(forestryLoader, id -> "4.2.5", () -> false, null);
        assertEquals(BeeDiagnostics.SourceStatus.UNAVAILABLE, offThread.probe().status());
        assertEquals("RTS-BEES-110", offThread.probe().diagnostics().get(0).code());
        BeeCatalog refused = offThread.catalog();
        assertEquals(BeeDiagnostics.SourceStatus.UNAVAILABLE, refused.status());
        assertEquals("RTS-BEES-110", refused.diagnostics().get(0).code());

        // Gendustry present but its tile class/members are unreadable -> UNKNOWN/PARTIAL with 102+103.
        ClassLoader gendustryLoader = modLoader();
        GendustryBeeSource gendustry = GendustryBeeSource.enabled(gendustryLoader, id -> "1.9.13", () -> true, null);
        assertEquals(BeeDiagnostics.SourceStatus.READY, gendustry.probe().status());
        BeeCatalog extension = gendustry.extensionCatalog();
        assertEquals(BeeDiagnostics.SourceStatus.READY, extension.status());
        assertTrue(extension.species().isEmpty());
        BeeHiveModel hive = gendustry.readHive(extension, hiveSnapshot("gendustry:apiary"), POS, new FakeProbe());
        assertEquals(BeeHiveState.UNKNOWN, hive.state());
        assertFalse(hive.emptyConfirmed());
        assertEquals(BeeHiveKind.INDUSTRIAL_APIARY, hive.kind());
        assertEquals(BeeDiagnostics.SourceStatus.PARTIAL, hive.sourceStatus());
        assertTrue(hive.hasDiagnostic(BeeDiagnostics.REFLECTION_DEGRADED));
        assertTrue(hive.hasDiagnostic(BeeDiagnostics.HIVE_UNREADABLE));
        // Wrong block family is never treated as an industrial apiary.
        BeeHiveModel wrongBlock = gendustry.readHive(extension, hiveSnapshot("forestry:apiary"), POS, new FakeProbe());
        assertEquals(BeeHiveState.UNKNOWN, wrongBlock.state());
        assertTrue(wrongBlock.hasDiagnostic(BeeDiagnostics.HIVE_UNREADABLE));

        // CropsNH present with compatible version aligns canonical keys unchanged.
        ClassLoader cropsLoader = modLoader();
        CropsNhKeySource crops = CropsNhKeySource.enabled(cropsLoader, id -> "2.0.0", () -> true);
        assertEquals(BeeDiagnostics.SourceStatus.READY, crops.probe().status());
        ResourceAmount amount = ResourceAmount.items(ItemKey.of("forestry:beeComb", 1, ""), 3L);
        CropsNhKeySource.Alignment aligned = crops.align(amount);
        assertSame(amount, aligned.amount());
        assertTrue(aligned.aligned());
        assertEquals(BeeDiagnostics.SourceStatus.READY, aligned.cropsNhStatus());
        assertTrue(aligned.diagnostics().isEmpty());
        CropsNhKeySource mismatch = CropsNhKeySource.enabled(cropsLoader, id -> "9.0.0", () -> true);
        assertEquals(BeeDiagnostics.SourceStatus.UNAVAILABLE, mismatch.probe().status());
        assertEquals("RTS-BEES-101", mismatch.probe().diagnostics().get(0).code());
        assertTrue(mismatch.probe().diagnostics().get(0).detail().contains("versionUnsupported:cropsnh@9.0.0"));
        CropsNhKeySource.Alignment unchanged = mismatch.align(amount);
        assertSame(amount, unchanged.amount());
        assertFalse(unchanged.aligned());
        assertTrue(unchanged.diagnostics().isEmpty());
        assertEquals(aligned, new CropsNhKeySource.Alignment(amount, true, BeeDiagnostics.SourceStatus.READY, List.of()));
        assertNotEquals(aligned, unchanged);
    }

}
