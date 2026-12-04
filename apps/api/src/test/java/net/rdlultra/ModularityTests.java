package net.rdlultra;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.docs.Documenter;
import org.springframework.web.bind.annotation.RestController;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

/** Architecture gates (PLAN §2 P1, P6; rdl-sis audit B2). */
class ModularityTests {

    static final ApplicationModules MODULES = ApplicationModules.of(UltraApplication.class);
    static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("net.rdlultra");

    @Test
    void modulesRespectBoundaries() {
        MODULES.verify();
    }

    @Test
    void controllersNeverReturnEntities() {
        noMethods().that().areDeclaredInClassesThat().areAnnotatedWith(RestController.class)
                .and().areMetaAnnotatedWith(org.springframework.web.bind.annotation.RequestMapping.class)
                .should().haveRawReturnType(com.tngtech.archunit.base.DescribedPredicate.describe(
                        "a JPA entity", (com.tngtech.archunit.core.domain.JavaClass c) ->
                                c.isAnnotatedWith(jakarta.persistence.Entity.class)))
                .check(CLASSES);
    }

    @Test
    void noFieldInjection() {
        noClasses().should().dependOnClassesThat()
                .haveFullyQualifiedName("org.springframework.beans.factory.annotation.Autowired")
                .because("constructor injection only")
                .check(CLASSES);
    }

    @Test
    void writeModuleDocumentation() {
        new Documenter(MODULES).writeModulesAsPlantUml().writeIndividualModulesAsPlantUml();
    }
}
