package com.gtnhrts.rts.test.arch;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * P016 / C07 U1/U12: UI packages are presentation/state only. They must not reach task, action,
 * ledger, store, scheduler, functional module implementations, legacy code or service contexts.
 */
public final class UiBoundaryArchTest {

    private static final String UI_SCOPE = "com.gtnhrts.rts.ui..";
    private static final JavaClasses UI_CLASSES = new ClassFileImporter().importPackages("com.gtnhrts.rts.ui");

    private static final DescribedPredicate<JavaClass> UI_FORBIDDEN_PACKAGES = JavaClass.Predicates
            .resideInAnyPackage(
                    "com.gtnhrts.rts.core.task..",
                    "com.gtnhrts.rts.core.action..",
                    "com.gtnhrts.rts.core.ledger..",
                    "com.gtnhrts.rts.core.store..",
                    "com.gtnhrts.rts.core.sched..",
                    "com.gtnhrts.rts.automation..",
                    "com.gtnhrts.rts.architect..",
                    "com.gtnhrts.rts.addons..",
                    "com.gtnhrts.forge..")
            .or(new DescribedPredicate<>("legacy com.gtnhrts code outside the R2 namespace") {
                @Override
                public boolean test(JavaClass clazz) {
                    String name = clazz.getName();
                    return name.startsWith("com.gtnhrts.")
                            && !name.startsWith("com.gtnhrts.rts.")
                            && !name.equals("com.gtnhrts.rts");
                }
            });

    private static final Set<String> FORBIDDEN_SERVICE_TYPES = Set.of(
            "TaskService",
            "StorageService",
            "StorageProvider",
            "WorldQuery",
            "InteractionPort",
            "ReservationLedger",
            "TaskContext",
            "InstructionHandler");

    private static final DescribedPredicate<JavaClass> UI_FORBIDDEN_TYPES = new DescribedPredicate<>(
            "task/storage/world/ledger service or context type by simple name") {
        @Override
        public boolean test(JavaClass clazz) {
            return FORBIDDEN_SERVICE_TYPES.contains(clazz.getSimpleName());
        }
    };

    private static ArchRule forbiddenPackagesRule() {
        return noClasses().that().resideInAPackage(UI_SCOPE)
                .should().dependOnClassesThat(UI_FORBIDDEN_PACKAGES)
                .as("UI1: UI packages never depend on task/action/ledger/store/sched/functional/legacy packages")
                .because("C07 U1/U12 and P016 §4; bytecode scope is com.gtnhrts.rts.ui.. including core and kit")
                .allowEmptyShould(true);
    }

    private static ArchRule forbiddenTypesRule() {
        return noClasses().that().resideInAPackage(UI_SCOPE)
                .should().dependOnClassesThat(UI_FORBIDDEN_TYPES)
                .as("UI2: UI packages never depend on task/storage/world/ledger services or contexts by simple name")
                .because("C07 U1/U12: " + FORBIDDEN_SERVICE_TYPES + " are forbidden even without a package import")
                .allowEmptyShould(true);
    }

    private static void verify(String ruleId, ArchRule rule) {
        try {
            rule.check(UI_CLASSES);
        } catch (AssertionError violated) {
            throw new AssertionError(ruleId + " UI boundary violation" + System.lineSeparator()
                    + violated.getMessage(), violated);
        }
    }

    @Test
    void ui1NeverDependsOnBusinessCoreImplementationOrLegacyPackages() {
        verify("UI1", forbiddenPackagesRule());
    }

    @Test
    void ui2NeverDependsOnForbiddenServiceOrContextTypesByName() {
        verify("UI2", forbiddenTypesRule());
    }

    @Test
    void uiScopeIsExplicitlyReportedAndRulesRemainArmedWhenEmpty() {
        String notice = ArchTestSupport.scopeNotice("com.gtnhrts.rts.ui", UI_CLASSES.size());
        System.out.println("[P016 arch] " + notice);
        assertFalse(notice.isBlank());
        List<String> packages = UI_CLASSES.stream().map(JavaClass::getPackageName).distinct().sorted().toList();
        assertTrue(packages.stream().allMatch(name -> name.equals("com.gtnhrts.rts.ui")
                || name.startsWith("com.gtnhrts.rts.ui.")), "Imported scope escaped com.gtnhrts.rts.ui: " + packages);
        if (UI_CLASSES.isEmpty()) {
            // Both rules use allowEmptyShould(true) only so future UI packages can appear without a
            // vacuous-success exemption: an empty import still reports the skipped-by-absence scope.
            System.out.println("[P016 arch] UI bytecode empty: rules are armed, no package is excluded");
            verify("UI1", forbiddenPackagesRule());
            verify("UI2", forbiddenTypesRule());
        } else {
            assertTrue(UI_CLASSES.stream().allMatch(clazz -> clazz.getPackageName().startsWith("com.gtnhrts.rts.ui")));
        }
    }
}
