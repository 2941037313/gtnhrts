package com.gtnhrts.rts.addons.bees.model.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.SourceStatus;
import com.gtnhrts.rts.addons.bees.model.source.OptionalModProbe.OptionalMod;
import com.gtnhrts.rts.addons.bees.model.source.OptionalModProbe.ProbeResult;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * P125 optional-mod probe: lazy no-init presence, version policy, refusal and no static cache.
 * Presence classes with the real third-party binary names are compiled into a private temporary
 * directory so Class.forName name checks are exercised for real, isolated from the test classpath.
 */
final class OptionalModProbeTest {

    private static final String INIT_FORESTRY = "rts.p125.init.forestry";
    private static final String INIT_GENDUSTRY = "rts.p125.init.gendustry";
    private static final String INIT_CROPSNH = "rts.p125.init.cropsnh";

    private static Path compiledMods;

    /** Minimal loader that records every class lookup and can refuse or explode on demand. */
    private static final class FakeLoader extends ClassLoader {
        private final boolean refuse;
        private final boolean explode;
        int loads;
        final List<String> requested = new java.util.ArrayList<>();

        FakeLoader(boolean refuse, boolean explode) {
            super(null);
            this.refuse = refuse;
            this.explode = explode;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            loads++;
            requested.add(name);
            if (refuse) {
                throw new SecurityException("refused by test loader");
            }
            if (explode) {
                throw new IllegalStateException("loader exploded");
            }
            throw new ClassNotFoundException(name);
        }
    }

    @BeforeAll
    static void compilePresenceClasses() throws IOException {
        compiledMods = Files.createTempDirectory("rts-p125-probe-mods");
        Path sources = compiledMods.resolve("sources");
        Path classes = compiledMods.resolve("classes");
        Files.createDirectories(sources);
        Files.createDirectories(classes);
        List<Path> files = List.of(
                writeSource(sources, "forestry.Forestry", INIT_FORESTRY),
                writeSource(sources, "net.bdew.gendustry.Gendustry", INIT_GENDUSTRY),
                writeSource(sources, "com.gtnewhorizons.cropsnh.CropsNH", INIT_CROPSNH));
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "the Gradle test toolchain must provide javac");
        String[] arguments = new String[files.size() + 2];
        arguments[0] = "-d";
        arguments[1] = classes.toString();
        for (int i = 0; i < files.size(); i++) {
            arguments[i + 2] = files.get(i).toString();
        }
        assertEquals(0, compiler.run(null, null, null, arguments), "fake presence classes must compile");
        compiledMods = classes;
    }

    private static Path writeSource(Path sourceRoot, String binaryName, String property) throws IOException {
        int dot = binaryName.lastIndexOf('.');
        Path packageDir = sourceRoot.resolve(binaryName.substring(0, dot).replace('.', '/'));
        Files.createDirectories(packageDir);
        Path file = packageDir.resolve(binaryName.substring(dot + 1) + ".java");
        String source = "package " + binaryName.substring(0, dot) + ";\n"
                + "public class " + binaryName.substring(dot + 1) + " {\n"
                + "    static { System.setProperty(\"" + property + "\", \"true\"); }\n"
                + "}\n";
        Files.writeString(file, source, StandardCharsets.UTF_8);
        return file;
    }

    private static URLClassLoader modLoader() {
        try {
            return new URLClassLoader(new URL[] {compiledMods.toUri().toURL()}, null);
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
    }

    @BeforeEach
    void resetInitFlags() {
        System.clearProperty(INIT_FORESTRY);
        System.clearProperty(INIT_GENDUSTRY);
        System.clearProperty(INIT_CROPSNH);
    }

    @Test
    void absentModIsUnavailableWith101() {
        FakeLoader loader = new FakeLoader(false, false);
        OptionalModProbe probe = new OptionalModProbe(loader, id -> "4.2.5", () -> true);
        ProbeResult result = probe.probe(OptionalMod.FORESTRY);
        assertEquals(SourceStatus.UNAVAILABLE, result.status());
        assertFalse(result.usable());
        assertEquals("forestry", result.modId());
        assertEquals("4.2.5", result.version());
        assertEquals(List.of("RTS-BEES-101"), result.diagnostics().stream().map(BeeDiagnostic::code).toList());
        assertEquals("optionalModAbsent:forestry", result.diagnostics().get(0).detail());
        assertEquals(1, loader.loads);
        assertEquals(List.of("forestry.Forestry"), loader.requested);
    }

    @Test
    void presentModWithCompatibleOrUnknownVersionIsReadyWithoutClassInitialization() throws Exception {
        URLClassLoader loader = modLoader();
        OptionalModProbe probe = new OptionalModProbe(loader, id -> "4.2.5", () -> true);
        ProbeResult ready = probe.probe(OptionalMod.FORESTRY);
        assertEquals(SourceStatus.READY, ready.status());
        assertTrue(ready.usable());
        assertEquals("4.2.5", ready.version());
        assertTrue(ready.diagnostics().isEmpty());
        assertNull(System.getProperty(INIT_FORESTRY),
                "Class.forName(..., false, loader) must not initialize the presence class");
        // The generated static initializer is real: initializing the same class sets the flag.
        Class.forName("forestry.Forestry", true, modLoader());
        assertEquals("true", System.getProperty(INIT_FORESTRY));
        System.clearProperty(INIT_FORESTRY);

        // Unknown version is not a mismatch: presence alone keeps the source READY.
        ProbeResult unknownVersion = new OptionalModProbe(modLoader(), id -> null, () -> true)
                .probe(OptionalMod.FORESTRY);
        assertEquals(SourceStatus.READY, unknownVersion.status());
        assertEquals("unknown", unknownVersion.version());
        assertNull(System.getProperty(INIT_FORESTRY));

        ProbeResult blankVersion = new OptionalModProbe(modLoader(), id -> "   ", () -> true)
                .probe(OptionalMod.FORESTRY);
        assertEquals(SourceStatus.READY, blankVersion.status());
        assertEquals("unknown", blankVersion.version());
        assertNull(System.getProperty(INIT_FORESTRY));
        loader.close();
    }

    @Test
    void unsupportedVersionIsUnavailableWith101AndDoesNotAffectOtherMods() {
        OptionalModProbe probe = new OptionalModProbe(modLoader(),
                id -> id.equals("forestry") ? "9.9.9" : id.equals("gendustry") ? "1.9.13-GTNH" : "2.0.0",
                () -> true);
        ProbeResult mismatch = probe.probe(OptionalMod.FORESTRY);
        assertEquals(SourceStatus.UNAVAILABLE, mismatch.status());
        assertEquals("9.9.9", mismatch.version());
        assertEquals(1, mismatch.diagnostics().size());
        assertEquals("RTS-BEES-101", mismatch.diagnostics().get(0).code());
        assertEquals("versionUnsupported:forestry@9.9.9", mismatch.diagnostics().get(0).detail());
        assertNull(System.getProperty(INIT_FORESTRY));

        Map<OptionalMod, ProbeResult> all = probe.probeAll();
        assertEquals(3, all.size());
        assertEquals(SourceStatus.UNAVAILABLE, all.get(OptionalMod.FORESTRY).status());
        assertEquals(SourceStatus.READY, all.get(OptionalMod.GENDUSTRY).status());
        assertEquals("1.9.13-GTNH", all.get(OptionalMod.GENDUSTRY).version());
        assertEquals(SourceStatus.READY, all.get(OptionalMod.CROPSNH).status());
        assertEquals("2.0.0", all.get(OptionalMod.CROPSNH).version());
        assertNull(System.getProperty(INIT_FORESTRY));
        assertNull(System.getProperty(INIT_GENDUSTRY));
        assertNull(System.getProperty(INIT_CROPSNH));
    }

    @Test
    void offMainThreadOrRefusedLoadingReturns110WithoutProbingFurther() {
        FakeLoader offThreadLoader = new FakeLoader(false, false);
        OptionalModProbe offThread = new OptionalModProbe(offThreadLoader, id -> "4.2.5", () -> false);
        ProbeResult denied = offThread.probe(OptionalMod.FORESTRY);
        assertEquals(SourceStatus.UNAVAILABLE, denied.status());
        assertEquals("unknown", denied.version());
        assertEquals(1, denied.diagnostics().size());
        assertEquals("RTS-BEES-110", denied.diagnostics().get(0).code());
        assertEquals("probeOffMainThread:forestry", denied.diagnostics().get(0).detail());
        assertEquals(0, offThreadLoader.loads);

        FakeLoader refusing = new FakeLoader(true, false);
        OptionalModProbe refusedProbe = new OptionalModProbe(refusing, id -> "4.2.5", () -> true);
        ProbeResult refused = refusedProbe.probe(OptionalMod.FORESTRY);
        assertEquals(SourceStatus.UNAVAILABLE, refused.status());
        assertEquals("RTS-BEES-110", refused.diagnostics().get(0).code());
        assertEquals("probeClassRefused:forestry", refused.diagnostics().get(0).detail());
        assertEquals(1, refusing.loads);

        FakeLoader exploding = new FakeLoader(false, true);
        OptionalModProbe explodingProbe = new OptionalModProbe(exploding, id -> "4.2.5", () -> true);
        ProbeResult failed = explodingProbe.probe(OptionalMod.FORESTRY);
        assertEquals(SourceStatus.UNAVAILABLE, failed.status());
        assertEquals("RTS-BEES-110", failed.diagnostics().get(0).code());
        assertEquals(1, exploding.loads);
        assertFalse(failed.diagnostics().get(0).detail().contains("exploded"));
    }

    @Test
    void versionLookupFailureDegrades101AndThrowingThreadProbeIsRefused() {
        FakeLoader loader = new FakeLoader(false, false);
        OptionalModProbe probe = new OptionalModProbe(loader, id -> {
            throw new IllegalStateException("version api broke with secret text");
        }, () -> true);
        ProbeResult result = probe.probe(OptionalMod.FORESTRY);
        assertEquals(SourceStatus.UNAVAILABLE, result.status());
        assertEquals("unknown", result.version());
        assertEquals("RTS-BEES-101", result.diagnostics().get(0).code());
        assertEquals("versionLookupFailed:forestry", result.diagnostics().get(0).detail());
        assertEquals(0, loader.loads);
        assertFalse(result.diagnostics().get(0).detail().contains("secret"));

        OptionalModProbe throwingThread = new OptionalModProbe(modLoader(), id -> "4.2.5", () -> {
            throw new IllegalStateException("no thread check");
        });
        ProbeResult refused = throwingThread.probe(OptionalMod.FORESTRY);
        assertEquals(SourceStatus.UNAVAILABLE, refused.status());
        assertEquals("RTS-BEES-110", refused.diagnostics().get(0).code());
    }

    @Test
    void versionPolicyAndPublicValueObjectsAreValidated() {
        assertTrue(OptionalModProbe.versionSupported("1.9.13-GTNH", List.of("1.")));
        assertTrue(OptionalModProbe.versionSupported("4.2.5", List.of("4.", "5.")));
        assertTrue(OptionalModProbe.versionSupported("5.0", List.of("4.", "5.")));
        assertFalse(OptionalModProbe.versionSupported("2.0", List.of("1.")));
        assertFalse(OptionalModProbe.versionSupported("9", List.of("4.")));
        assertTrue(OptionalModProbe.versionSupported(null, List.of("1.")));
        assertTrue(OptionalModProbe.versionSupported("unknown", List.of("1.")));
        assertFalse(OptionalModProbe.versionSupported("1.0", List.of()));

        assertEquals(3, OptionalMod.values().length);
        assertEquals("forestry", OptionalMod.FORESTRY.modId());
        assertEquals(List.of("forestry.Forestry"), OptionalMod.FORESTRY.presenceClasses());
        assertEquals(List.of("1."), OptionalMod.GENDUSTRY.supportedVersionPrefixes());
        assertNotNull(OptionalModProbe.platform(id -> "1.0.0", () -> true).probe(OptionalMod.GENDUSTRY));

        ProbeResult result = new ProbeResult(OptionalMod.CROPSNH, SourceStatus.PARTIAL, "2.0",
                List.of(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "z"),
                        BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "a"),
                        BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "a")));
        assertEquals(2, result.diagnostics().size());
        assertEquals("a", result.diagnostics().get(0).detail());
        assertTrue(result.usable());
        assertThrows(NullPointerException.class, () -> new ProbeResult(null, SourceStatus.READY, "1", List.of()));
        assertThrows(NullPointerException.class, () -> new ProbeResult(OptionalMod.FORESTRY, null, "1", List.of()));
        assertThrows(NullPointerException.class, () -> new ProbeResult(OptionalMod.FORESTRY, SourceStatus.READY, null,
                List.of()));
        assertThrows(NullPointerException.class, () -> new OptionalModProbe(null, id -> null, () -> true));
        assertThrows(NullPointerException.class, () -> new OptionalModProbe(
                OptionalModProbeTest.class.getClassLoader(), id -> null, () -> true).probe(null));
        assertEquals(SourceStatus.UNAVAILABLE, new OptionalModProbe(
                OptionalModProbeTest.class.getClassLoader(), null, null).probe(OptionalMod.GENDUSTRY).status());
    }
}
