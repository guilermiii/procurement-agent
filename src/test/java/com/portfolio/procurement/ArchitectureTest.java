package com.portfolio.procurement;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.portfolio.procurement.agent.ProcurementAgent;
import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.tngtech.archunit.library.GeneralCodingRules;
import jakarta.persistence.Entity;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

class ArchitectureTest {

    private static final JavaClasses CLASSES =
            new ClassFileImporter()
                    .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                    .importPackages("com.portfolio.procurement");

    @Test
    void noStandardStreamsAllowed() {
        GeneralCodingRules.NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS.check(CLASSES);
    }

    @Test
    void noLombokUsageAllowed() {
        ArchRule rule = noClasses().should().dependOnClassesThat().resideInAPackage("lombok..");
        rule.check(CLASSES);
    }

    @Test
    void dtosShouldBeRecords() {
        ArchRule rule =
                classes()
                        .that()
                        .resideInAPackage("..dto..")
                        .and()
                        .areTopLevelClasses()
                        .should()
                        .beRecords();
        rule.check(CLASSES);
    }

    @Test
    void servicesShouldNotDependOnControllers() {
        ArchRule rule =
                noClasses()
                        .that()
                        .resideInAPackage("..service..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage("..controller..");
        rule.check(CLASSES);
    }

    @Test
    void controllersShouldNotExposeJpaEntities() {
        ArchRule rule =
                methods()
                        .that()
                        .areDeclaredInClassesThat()
                        .resideInAPackage("..controller..")
                        .and()
                        .arePublic()
                        .should(notExposeEntityTypes());
        rule.check(CLASSES);
    }

    @Test
    void controllersShouldNotMutateRepositoriesDirectly() {
        ArchRule rule =
                noClasses()
                        .that()
                        .resideInAPackage("..controller..")
                        .should(notCallWriteRepositoryMethods());
        rule.check(CLASSES);
    }

    @Test
    void agentToolsShouldNotMutateRepositoriesDirectly() {
        ArchRule rule =
                noClasses()
                        .that()
                        .resideInAPackage("..agent.tools..")
                        .should(notCallWriteRepositoryMethods());
        rule.check(CLASSES);
    }

    @Test
    void procurementAgentShouldNeverHoldTransactionalAcrossLlmCalls() {
        ArchRule classRule =
                noClasses()
                        .that()
                        .areAssignableTo(ProcurementAgent.class)
                        .should()
                        .beAnnotatedWith(Transactional.class)
                        .orShould()
                        .beAnnotatedWith(jakarta.transaction.Transactional.class);
        ArchRule methodRule =
                methods()
                        .that()
                        .areDeclaredInClassesThat()
                        .areAssignableTo(ProcurementAgent.class)
                        .should()
                        .notBeAnnotatedWith(Transactional.class)
                        .andShould()
                        .notBeAnnotatedWith(jakarta.transaction.Transactional.class);
        classRule.check(CLASSES);
        methodRule.check(CLASSES);
    }

    private static ArchCondition<JavaClass> notCallWriteRepositoryMethods() {
        return new ArchCondition<>("not call mutating methods on repository classes") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                for (JavaCall<?> call : item.getMethodCallsFromSelf()) {
                    String ownerPkg = call.getTargetOwner().getPackageName();
                    String name = call.getName();
                    if (ownerPkg.contains(".repository") && name.matches("(save|delete|flush).*")) {
                        events.add(SimpleConditionEvent.violated(call, call.getDescription()));
                    }
                }
            }
        };
    }

    private static ArchCondition<JavaMethod> notExposeEntityTypes() {
        return new ArchCondition<>("not expose JPA @Entity types in signature") {
            @Override
            public void check(JavaMethod method, ConditionEvents events) {
                if (method.getModifiers().contains(JavaModifier.STATIC)) {
                    return;
                }
                for (JavaClass type : method.getAllInvolvedRawTypes()) {
                    if (type.isAnnotatedWith(Entity.class)) {
                        events.add(
                                SimpleConditionEvent.violated(
                                        method,
                                        method.getFullName()
                                                + " exposes JPA @Entity "
                                                + type.getName()));
                    }
                }
            }
        };
    }
}
