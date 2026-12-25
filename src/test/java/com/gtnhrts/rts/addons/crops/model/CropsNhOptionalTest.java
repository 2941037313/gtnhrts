package com.gtnhrts.rts.addons.crops.model;

import static com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.crops.model.CropDataSource.Snapshot;
import com.gtnhrts.rts.addons.crops.model.CropDataSource.Status;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** P121 boundary 6/10: CropsNH optional isolation, version map, no class load when disabled. */
final class CropsNhOptionalTest {

    private static final CropSpeciesId A = sp("alpha");
    private static final CropSpeciesId B = sp("beta");
    private static final CropSpeciesId C = sp("gamma");
    private static Path compiledPresence;

    private static final class CountingLoader extends ClassLoader {
        final AtomicInteger loads = new AtomicInteger();
        private final boolean refuse;
        private final boolean explode;

        CountingLoader(boolean refuse, boolean explode) {
            super(null);
            this.refuse = refuse;
            this.explode = explode;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            loads.incrementAndGet();
            if (refuse) {
                throw new SecurityException("refused by test loader");
            }
            if (explode) {
                throw new IllegalStateException("loader exploded with secret text");
            }
            throw new ClassNotFoundException(name);
        }
    }

    @BeforeAll
    static void compilePresenceClass() throws IOException {
        Path root = Files.createTempDirectory("rts-p121-cropsnh-presence");
        Path sources = root.resolve("sources");
        Path classes = root.resolve("classes");
        Path packageDir = sources.resolve("com/gtnewhorizons/cropsnh");
        Files.createDirectories(packageDir);
        Files.createDirectories(classes);
        Path source = packageDir.resolve("CropsNH.java");
        Files.writeString(source, "package com.gtnewhorizons.cropsnh; public class CropsNH { }",
                StandardCharsets.UTF_8);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertTrue(compiler != null, "Gradle test toolchain must provide javac");
        assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(), source.toString()));
        compiledPresence = classes;
    }

    private static ClassLoader modLoader() {
        try {
            return new URLClassLoader(new URL[] {compiledPresence.toUri().toURL()}, null);
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static Snapshot loadNh(boolean enabled, ClassLoader loader, Function<String, String> versions,
            java.util.function.BooleanSupplier mainThread, String mappedVersion, List<CropSpecies> species,
            List<MutationRule> rules, String... diagnostics) {
        return CropDataSource.cropsNh(enabled, loader, versions, mainThread, mappedVersion, species, rules,
                List.of(diagnostics)).load();
    }

    private static List<MutationRule> optionalRules() {
        return List.of(new MutationRule("r-optional", ParentPair.of(A, B), C, CropStats.ZERO, null, 1.5d,
                "cropsnh", "2.0.0"));
    }

    private static List<CropSpecies> optionalSpecies() {
        return List.of(species("beta", simpleRequirement(), "cropsnh", "2.0.0"),
                species("gamma", simpleRequirement(), "cropsnh", "2.0.0"));
    }

    @Test
    void disabledSourceAndDisabledRegistryTouchNothing() {
        ClassLoader explodingLoader = new ClassLoader(null) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                throw new AssertionError("disabled CropsNH source must not touch the class loader");
            }
        };
        java.util.function.BooleanSupplier failingThreadCheck = () -> {
            throw new AssertionError("disabled source must not ask about the main thread");
        };
        Function<String, String> failingLookup = id -> {
            throw new AssertionError("disabled source must not query a version");
        };
        Snapshot disabled = loadNh(false, explodingLoader, failingLookup, failingThreadCheck, "2.0.0",
                optionalSpecies(), optionalRules());
        assertEquals(Status.DISABLED, disabled.status());
        assertEquals("2.0.0", disabled.sourceVersion());
        assertTrue(disabled.species().isEmpty());
        assertTrue(disabled.mutations().isEmpty());
        assertTrue(disabled.diagnostics().isEmpty());

        CropDataSource base = CropDataSource.base("base", "1.0",
                List.of(species("alpha", simpleRequirement(), "base", "1.0")), List.of());
        CropCatalogRegistry disabledRegistry = CropCatalogRegistry.disabled(base);
        CropCatalog catalog = disabledRegistry.catalog();
        assertFalse(catalog.usable());
        assertEquals(List.of("moduleDisabled"), catalog.diagnostics());
        assertTrue(catalog.availableSources().isEmpty());
        assertTrue(catalog.species().isEmpty());
        assertEquals(0, new CountingLoader(false, false).loads.get());
    }

    @Test
    void absentRefusedOffThreadAndBadVersionDegradeOnlyOptionalSource() {
        CountingLoader absent = new CountingLoader(false, false);
        Snapshot missing = loadNh(true, absent, id -> "2.0.0", () -> true, "2.0.0", optionalSpecies(),
                optionalRules());
        assertEquals(Status.UNAVAILABLE, missing.status());
        assertEquals("2.0.0", missing.sourceVersion());
        assertEquals(List.of("optionalSourceUnavailable:cropsnh:missing"), missing.diagnostics());
        assertTrue(missing.species().isEmpty());
        assertTrue(missing.mutations().isEmpty());
        assertEquals(1, absent.loads.get());

        CountingLoader offThreadLoader = new CountingLoader(false, false);
        Snapshot offThread = loadNh(true, offThreadLoader, id -> "2.0.0", () -> false, "2.0.0",
                optionalSpecies(), optionalRules());
        assertEquals(Status.UNAVAILABLE, offThread.status());
        assertEquals(List.of("optionalSourceUnavailable:cropsnh:offMainThread"), offThread.diagnostics());
        assertEquals(0, offThreadLoader.loads.get());
        Snapshot throwingThread = loadNh(true, offThreadLoader, id -> "2.0.0", () -> {
            throw new IllegalStateException("thread api broke");
        }, "2.0.0", optionalSpecies(), optionalRules());
        assertEquals(List.of("optionalSourceUnavailable:cropsnh:offMainThread"), throwingThread.diagnostics());
        assertEquals(0, offThreadLoader.loads.get());

        Snapshot lookupFailed = loadNh(true, offThreadLoader, id -> {
            throw new IllegalStateException("version api secret");
        }, () -> true, "2.0.0", optionalSpecies(), optionalRules());
        assertEquals(Status.UNAVAILABLE, lookupFailed.status());
        assertEquals(List.of("optionalSourceUnavailable:cropsnh:versionLookupFailed"), lookupFailed.diagnostics());
        assertEquals(0, offThreadLoader.loads.get());

        Snapshot oldVersion = loadNh(true, offThreadLoader, id -> "9.0.0", () -> true, "2.0.0",
                optionalSpecies(), optionalRules());
        assertEquals(Status.UNAVAILABLE, oldVersion.status());
        assertEquals("9.0.0", oldVersion.sourceVersion());
        assertEquals(List.of("optionalSourceUnavailable:cropsnh:versionUnsupported"), oldVersion.diagnostics());
        assertEquals(0, offThreadLoader.loads.get());

        CountingLoader refused = new CountingLoader(true, false);
        Snapshot refusedResult = loadNh(true, refused, id -> "2.0.0", () -> true, "2.0.0",
                optionalSpecies(), optionalRules());
        assertEquals(Status.UNAVAILABLE, refusedResult.status());
        assertEquals(List.of("optionalSourceUnavailable:cropsnh:classRefused"), refusedResult.diagnostics());
        assertEquals(1, refused.loads.get());

        CountingLoader exploding = new CountingLoader(false, true);
        Snapshot exploded = loadNh(true, exploding, id -> "2.0.0", () -> true, "2.0.0",
                optionalSpecies(), optionalRules());
        assertEquals(Status.UNAVAILABLE, exploded.status());
        assertEquals(List.of("optionalSourceUnavailable:cropsnh:classRefused"), exploded.diagnostics());
        assertFalse(exploded.diagnostics().get(0).contains("secret"));
    }

    @Test
    void presentCompatibleCropsNhMergesMappedDataAndAbsenceLeavesBaseFullyUsable() {
        CropDataSource base = CropDataSource.base("base", "1.0",
                List.of(species("alpha", simpleRequirement(), "base", "1.0")), List.of());
        CropDataSource absentNh = CropDataSource.cropsNh(true, new CountingLoader(false, false), id -> "2.0.0",
                () -> true, "2.0.0", optionalSpecies(), optionalRules(), List.of());
        CropCatalog without = new CropCatalogRegistry(base, List.of(absentNh), true).catalog();
        assertEquals(List.of("base"), without.availableSources());
        assertTrue(without.speciesById(A).isPresent());
        assertFalse(without.speciesById(B).isPresent());
        assertTrue(without.diagnostics().contains("optionalSourceUnavailable:cropsnh:missing"));
        assertEquals(Status.UNAVAILABLE, without.sources().stream()
                .filter(info -> info.sourceId().equals("cropsnh")).findFirst().orElseThrow().status());

        ClassLoader presentLoader = modLoader();
        CropDataSource presentNh = CropDataSource.cropsNh(true, presentLoader, id -> "2.0.0", () -> true,
                "2.0.0", optionalSpecies(), optionalRules(), List.of("mappedFromCropsNhV2"));
        CropCatalog with = new CropCatalogRegistry(base, List.of(presentNh), true).catalog();
        assertEquals(List.of("base", "cropsnh"), with.availableSources());
        assertTrue(with.speciesById(A).isPresent());
        assertTrue(with.speciesById(B).isPresent());
        assertTrue(with.speciesById(C).isPresent());
        assertEquals(1, with.mutationsFor(A, B).size());
        assertEquals("r-optional", with.mutationsFor(B, A).get(0).ruleId());
        assertEquals("cropsnh", with.mutationsFor(A, B).get(0).sourceId());
        assertTrue(with.diagnostics().contains("mappedFromCropsNhV2"));
        assertEquals(Status.READY, with.sources().stream()
                .filter(info -> info.sourceId().equals("cropsnh")).findFirst().orElseThrow().status());
        assertNotEquals(without.version(), with.version());
        // Base behavior is unchanged: the base requirement still checks deterministically.
        CropRequirement req = simpleRequirement();
        CropSite good = new CropSite(new com.gtnhrts.rts.api.world.WorldPos(0,
                new com.gtnhrts.rts.api.world.BlockPos(0, 64, 0)), 1L, 1L, true,
                CropSite.SoilFact.loaded(FARMLAND, 0), new CropSite.WaterFact(1, true),
                CropSite.LightFact.observed(9, 0));
        assertEquals(FieldEvaluation.Status.VALID, CropRequirementEvaluator.check(req, good).status());

        // Present but no normalized data is still unavailable, never a false READY source.
        Snapshot unmappable = loadNh(true, modLoader(), id -> "2.0.0", () -> true, "2.0.0", List.of(),
                List.of());
        assertEquals(Status.UNAVAILABLE, unmappable.status());
        assertEquals(List.of("optionalSourceUnavailable:cropsnh:dataUnmappable"), unmappable.diagnostics());
        // Unknown reported version is accepted for presence; mapped source provenance must still match.
        Snapshot unknownVersion = loadNh(true, modLoader(), id -> null, () -> true, "unknown",
                List.of(species("beta", simpleRequirement(), "cropsnh", "unknown")), List.of());
        assertEquals(Status.READY, unknownVersion.status());
        assertEquals("unknown", unknownVersion.sourceVersion());
        Snapshot mismatchedMapped = loadNh(true, modLoader(), id -> "2.1.0", () -> true, "2.0.0",
                optionalSpecies(), List.of());
        CropCatalog provenance = new CropCatalogRegistry(base, List.of(CropDataSource.cropsNh(true, modLoader(),
                id -> "2.1.0", () -> true, "2.0.0", optionalSpecies(), List.of(), List.of())), true).catalog();
        assertTrue(provenance.diagnostics().contains("speciesSourceMismatch:" + B.canonical()));
        assertFalse(provenance.speciesById(B).isPresent());
        assertEquals("2.1.0", mismatchedMapped.sourceVersion());
    }

    @Test
    void optionalLoadFailureAndModuleDisableReenableAreIsolatedAndFresh() {
        CropDataSource base = CropDataSource.base("base", "1.0",
                List.of(species("alpha", simpleRequirement(), "base", "1.0")), List.of());
        CropDataSource broken = new CropDataSource() {
            @Override
            public String sourceId() {
                return "cropsnh";
            }

            @Override
            public Snapshot load() {
                throw new IllegalStateException("cropsnh exploded secret stack");
            }
        };
        CropCatalog catalog = new CropCatalogRegistry(base, List.of(broken), true).catalog();
        assertEquals(List.of("base"), catalog.availableSources());
        assertTrue(catalog.speciesById(A).isPresent());
        assertTrue(catalog.diagnostics().contains("sourceLoadFailed:cropsnh"));
        assertFalse(catalog.diagnostics().stream().anyMatch(token -> token.contains("secret") || token.contains("stack")));

        AtomicInteger loads = new AtomicInteger();
        AtomicInteger version = new AtomicInteger(1);
        CropDataSource changingSource = new CropDataSource() {
            @Override
            public String sourceId() {
                return "base";
            }

            @Override
            public Snapshot load() {
                loads.incrementAndGet();
                return Snapshot.ready("base", "1." + version.get(),
                        List.of(species("alpha", simpleRequirement(), "base", "1." + version.get())),
                        List.of(), List.of());
            }
        };
        CropModelModule defaultOff = new CropModelModule();
        assertFalse(defaultOff.enabled());
        assertTrue(defaultOff.catalog().isEmpty());
        assertTrue(defaultOff.registry().isEmpty());
        assertFalse(CropModelModule.disabled().enabled());
        assertEquals(0, loads.get());

        CropModelModule firstModule = CropModelModule.enabled(new CropCatalogRegistry(changingSource, List.of(), true));
        assertTrue(firstModule.enabled());
        assertEquals("1.1", firstModule.catalog().orElseThrow().sources().get(0).sourceVersion());
        assertEquals("1.1", firstModule.catalog().orElseThrow().sources().get(0).sourceVersion());
        assertEquals(2, loads.get());
        version.set(2);
        String newVersion = firstModule.catalog().orElseThrow().version();
        version.set(1);
        String oldVersion = firstModule.catalog().orElseThrow().version();
        assertNotEquals(oldVersion, newVersion);
        assertNotEquals(2, version.get());
        // Disabling only drops the in-memory module reference; there is no data to delete or rewrite.
        CropModelModule disabledAgain = CropModelModule.disabled();
        assertTrue(disabledAgain.catalog().isEmpty());
        int loadsBefore = loads.get();
        CropModelModule reenabled = CropModelModule.enabled(new CropCatalogRegistry(changingSource, List.of(), true));
        assertTrue(reenabled.catalog().isPresent());
        assertEquals(loadsBefore + 1, loads.get());
        assertThrows(NullPointerException.class, () -> CropModelModule.enabled(null));
        assertThrows(NullPointerException.class, () -> new CropCatalogRegistry(
                CropDataSource.base("base", "1.0", List.of(), List.of()), null, true));
    }
}
