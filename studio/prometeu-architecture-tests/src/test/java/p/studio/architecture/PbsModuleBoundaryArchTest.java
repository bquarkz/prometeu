package p.studio.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static p.studio.architecture.PbsModuleOrigins.fromFrontendApiModule;
import static p.studio.architecture.PbsModuleOrigins.fromPbsModule;
import static p.studio.architecture.PbsModuleOrigins.fromRegistryModule;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import p.studio.compiler.PBSDefinitions;
import p.studio.compiler.PBSFrontendProvider;

@AnalyzeClasses(packages = "p.studio", importOptions = ImportOption.DoNotIncludeTests.class)
class PbsModuleBoundaryArchTest {

    @ArchTest
    static final ArchRule productionOutsideAllowlistMustNotDependOnPbsModuleTypes =
            noClasses()
                    .that(fromPbsModule().negate())
                    .and(fromRegistryModule().negate())
                    .should()
                    .dependOnClassesThat(fromPbsModule())
                    .because(
                            "DEC-0050: only prometeu-frontend-pbs and prometeu-frontend-registry may depend on PBS module types");

    @ArchTest
    static final ArchRule registryMustOnlyDependOnPbsProviderFacade =
            noClasses()
                    .that(fromRegistryModule())
                    .should()
                    .dependOnClassesThat(
                            fromPbsModule()
                                    .and(
                                            DescribedPredicates.notBelongingTo(
                                                    PBSFrontendProvider.class,
                                                    PBSDefinitions.class)))
                    .because(
                            "DEC-0050: registry may depend only on PBSFrontendProvider and PBSDefinitions");

    @ArchTest
    static final ArchRule irBackendModelsMustNotDependOnPbsModuleTypes =
            noClasses()
                    .that(fromFrontendApiModule())
                    .and()
                    .resideInAPackage("p.studio.compiler.models..")
                    .should()
                    .dependOnClassesThat(fromPbsModule())
                    .because(
                            "DEC-0050: public IRBackend contract types must not depend on PBS module types");
}
