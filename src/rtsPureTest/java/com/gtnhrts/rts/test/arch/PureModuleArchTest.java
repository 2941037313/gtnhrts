package com.gtnhrts.rts.test.arch;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * P016 / C10 §5 A1-A6 bytecode boundaries for the six pure modules. Only the pure outputs are on
 * this test's classpath; ArchUnit is a second, structural line of defence.
 */
public final class PureModuleArchTest {

    private static final String API = "com.gtnhrts.rts.api..";
    private static final String CORE = "com.gtnhrts.rts.core..";
    private static final String AUTO_CORE = "com.gtnhrts.rts.autocore..";
    private static final String ARCH_CORE = "com.gtnhrts.rts.archcore..";
    private static final String UI_CORE = "com.gtnhrts.rts.ui.core..";
    private static final String UI_KIT = "com.gtnhrts.rts.ui.kit..";

    private static final List<String> PURE_MODULE_PACKAGES = List.of(
            "com.gtnhrts.rts.api",
            "com.gtnhrts.rts.core",
            "com.gtnhrts.rts.autocore",
            "com.gtnhrts.rts.archcore",
            "com.gtnhrts.rts.ui.core",
            "com.gtnhrts.rts.ui.kit");

    private static final JavaClasses PURE_CLASSES = new ClassFileImporter().importPackages(
            "com.gtnhrts.rts.api",
            "com.gtnhrts.rts.core",
            "com.gtnhrts.rts.autocore",
            "com.gtnhrts.rts.archcore",
            "com.gtnhrts.rts.ui.core",
            "com.gtnhrts.rts.ui.kit");

    private static final DescribedPredicate<JavaClass> A1_FORBIDDEN = JavaClass.Predicates.resideInAnyPackage(
            "net.minecraft..",
            "net.minecraftforge..",
            "cpw.mods..",
            "org.lwjgl..",
            "gregtech..",
            "appeng..",
            "com.gtnewhorizons..",
            "com.falsepattern..",
            "com.gtnhrts.forge..",
            "com.gtnhrts.rts.test..",
            "com.gtnhrts.rts.bench..")
            .or(new DescribedPredicate<>("legacy com.gtnhrts code outside com.gtnhrts.rts") {
                @Override
                public boolean test(JavaClass clazz) {
                    String name = clazz.getName();
                    return name.startsWith("com.gtnhrts.")
                            && !name.startsWith("com.gtnhrts.rts.")
                            && !name.equals("com.gtnhrts.rts");
                }
            });

    private static final String[] JDK = {"java..", "javax.."};

    private static String[] allow(String[] jdk, String... packages) {
        String[] allowed = new String[jdk.length + packages.length];
        System.arraycopy(jdk, 0, allowed, 0, jdk.length);
        System.arraycopy(packages, 0, allowed, jdk.length, packages.length);
        return allowed;
    }

    private static void verify(String ruleId, String requirement, ArchRule rule) {
        try {
            rule.check(PURE_CLASSES);
        } catch (AssertionError violated) {
            throw new AssertionError(ruleId + " violated — " + requirement + System.lineSeparator()
                    + violated.getMessage(), violated);
        }
    }

    @Test
    void a1PureModulesNeverDependOnMinecraftForgeModsLegacyCodeOrTestHarness() {
        ArchRule rule = noClasses()
                .that().resideInAnyPackage(
                        "com.gtnhrts.rts.api..",
                        "com.gtnhrts.rts.core..",
                        "com.gtnhrts.rts.autocore..",
                        "com.gtnhrts.rts.archcore..",
                        "com.gtnhrts.rts.ui.core..",
                        "com.gtnhrts.rts.ui.kit..")
                .should().dependOnClassesThat(A1_FORBIDDEN)
                .as("A1: pure modules only depend on pure R2/JDK/Gson, never MC/Forge/legacy/test/bench")
                .because("C10 §5 A1/A5 and P016 §4 A1 forbid platform, legacy, test and bench edges");
        verify("A1", "forbidden dependency from a pure module", rule);
    }

    @Test
    void a2ApiDependsOnlyOnJdkAndItself() {
        ArchRule rule = classes().that().resideInAPackage(API)
                .should().onlyDependOnClassesThat().resideInAnyPackage(allow(JDK, API))
                .as("A2: rtsApi.. depends only on the JDK and itself")
                .because("C10 §5 A2/A3 forbids Gson, logging, other R2 modules and legacy code in rtsApi");
        verify("A2", "rtsApi dependency outside java/javax/itself", rule);
    }

    @Test
    void a3CoreDependsOnlyOnApiItselfJdkAndGson() {
        ArchRule rule = classes().that().resideInAPackage(CORE)
                .should().onlyDependOnClassesThat().resideInAnyPackage(allow(JDK, API, CORE, "com.google.gson.."))
                .as("A3: rtsCore.. depends only on rtsApi.., itself, JDK and Gson")
                .because("C10 §5 A3 forbids core -> functional/UI/test/bench/main and unlisted libraries");
        verify("A3", "rtsCore dependency outside api/core/JDK/Gson", rule);
    }

    @Test
    void a4AutoCoreAndArchCoreCloseOverApiCoreJdkAndGson() {
        ArchRule auto = classes().that().resideInAPackage(AUTO_CORE)
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage(allow(JDK, API, CORE, AUTO_CORE, "com.google.gson.."))
                .as("A4: rtsAutoCore.. closes over rtsApi.., rtsCore.., itself, JDK and Gson")
                .because("C10 §5 A4 pure-core closure; no reverse or cross-module edges");
        verify("A4", "rtsAutoCore closure violation", auto);
        ArchRule arch = classes().that().resideInAPackage(ARCH_CORE)
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage(allow(JDK, API, CORE, ARCH_CORE, "com.google.gson.."))
                .as("A4: rtsArchCore.. closes over rtsApi.., rtsCore.., itself, JDK and Gson")
                .because("C10 §5 A4 pure-core closure; no reverse or cross-module edges");
        verify("A4", "rtsArchCore closure violation", arch);
    }

    @Test
    void a4UiCoreAndUiKitRespectTheirAllowedClosure() {
        ArchRule uiCore = classes().that().resideInAPackage(UI_CORE)
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage(allow(JDK, API, CORE, UI_CORE, "com.google.gson.."))
                .as("A4: rtsUiCore.. closes over rtsApi.., rtsCore.., itself, JDK and Gson")
                .because("C10 §5 A4 UI core must not depend on uiKit/functional/main/MC");
        verify("A4", "rtsUiCore closure violation", uiCore);
        ArchRule uiKit = classes().that().resideInAPackage(UI_KIT)
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage(allow(JDK, API, CORE, UI_CORE, UI_KIT, "com.google.gson.."))
                .as("A4: rtsUiKit.. closes over api, core, ui.core, itself, JDK and Gson")
                .because("C10 §5 A4 uiKit may add uiCore only; no functional/MC/main/logging targets");
        verify("A4", "rtsUiKit closure violation", uiKit);
    }

    @Test
    void a5ProductionPureModulesNeverDependOnTestsOrBenchmarks() {
        ArchRule rule = noClasses()
                .that().resideInAnyPackage(
                        "com.gtnhrts.rts.api..",
                        "com.gtnhrts.rts.core..",
                        "com.gtnhrts.rts.autocore..",
                        "com.gtnhrts.rts.archcore..",
                        "com.gtnhrts.rts.ui.core..",
                        "com.gtnhrts.rts.ui.kit..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.gtnhrts.rts.test..", "com.gtnhrts.rts.bench..")
                .as("A5: pure production bytecode never depends on test or bench packages")
                .because("C10 §5 A5 keeps test fixtures and benchmarks off production graphs");
        verify("A5", "pure production dependency on test/bench", rule);
    }

    @Test
    void a6ImportedPureSlicesAreAcyclic() {
        ArchRule rule = slices().matching("com.gtnhrts.rts.(*)..")
                .should().beFreeOfCycles()
                .as("A6: the six imported pure-module slices are free of cycles")
                .because("C10 §5 A6 forbids any reverse edge such as core -> autocore or ui.core -> core");
        verify("A6", "cyclic dependency between pure module slices", rule);
    }

    @Test
    void importedScopeContainsApiCoreAndNoTestOrBenchClasses() {
        assertTrue(PURE_CLASSES.stream().anyMatch(clazz -> belongsTo(clazz, "com.gtnhrts.rts.api")),
                "rtsApi must contribute compiled classes");
        assertTrue(PURE_CLASSES.stream().anyMatch(clazz -> belongsTo(clazz, "com.gtnhrts.rts.core")),
                "rtsCore must contribute compiled classes");
        for (String scope : PURE_MODULE_PACKAGES) {
            assertTrue(PURE_CLASSES.stream().anyMatch(clazz -> belongsTo(clazz, scope)),
                    "No compiled class imported for pure module " + scope);
        }
        List<String> leaked = PURE_CLASSES.stream()
                .map(JavaClass::getName)
                .filter(name -> name.startsWith("com.gtnhrts.rts.test.")
                        || name.startsWith("com.gtnhrts.rts.bench.")
                        || name.startsWith("com.gtnhrts.rts.automation.")
                        || name.startsWith("com.gtnhrts.rts.architect.")
                        || name.startsWith("com.gtnhrts.rts.addons."))
                .toList();
        assertEquals(List.of(), leaked, "Imported pure scope leaked test/bench/functional classes");
        assertFalse(PURE_CLASSES.isEmpty());
    }

    @Test
    void pureTestRuntimeCannotLoadMinecraftClasses() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("net.minecraft.item.ItemStack"),
                "rtsPureTest runtime classpath must not contain Minecraft/Forge classes");
        assertThrows(ClassNotFoundException.class, () -> Class.forName("cpw.mods.fml.common.FMLCommonHandler"));
    }

    private static boolean belongsTo(JavaClass clazz, String basePackage) {
        String packageName = clazz.getPackageName();
        return packageName.equals(basePackage) || packageName.startsWith(basePackage + ".");
    }
}
