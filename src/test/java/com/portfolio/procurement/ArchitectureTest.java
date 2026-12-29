package com.portfolio.procurement;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.portfolio.procurement.agent.ProcurementAgent;
import com.portfolio.procurement.docs.BusinessRuleCatalogGenerator;
import com.portfolio.procurement.docs.BusinessRuleCatalogGenerator.BusinessRuleData;
import com.portfolio.procurement.service.PolicyService;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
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
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

public class ArchitectureTest {

    private static final Pattern BUSINESS_RULE_ID_PATTERN =
            Pattern.compile("^RN-\\d{2}(\\.\\d+)?$");

    // Permanent allowlist: static helper invoked exclusively from <clinit>
    private static final Set<String> PATTERN_COMPILE_PERMANENT_ALLOWLIST =
            Set.of("com.portfolio.procurement.service.DepartmentScopeGuard#compileWordPattern");

    // Minimal documented allowlist: snapshot rebuild of CatalogItem metadata (CAS + short TTL)
    // and unfiltered supplier listing (status != null filters in SQL via findByStatus)
    private static final Set<String> UNBOUNDED_FIND_ALL_ALLOWLIST =
            Set.of(
                    "com.portfolio.procurement.service.CatalogLookupService#loadCatalogSnapshot",
                    "com.portfolio.procurement.service.CatalogLookupService#listSuppliers");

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

    @Test
    void noPatternCompileOutsideStaticInitializers() {
        ArchRule rule = noClasses().should(notCallPatternCompileOutsideStaticInitializers());
        rule.check(CLASSES);
    }

    @Test
    void noExternalClientsInsideTransactional() {
        DescribedPredicate<JavaMethod> transactionalInServiceOrAgent =
                new DescribedPredicate<>("annotated with @Transactional in service or agent") {
                    @Override
                    public boolean test(JavaMethod method) {
                        JavaClass owner = method.getOwner();
                        String pkg = owner.getPackageName();
                        boolean inScope =
                                pkg.equals("com.portfolio.procurement.service")
                                        || pkg.startsWith("com.portfolio.procurement.service.")
                                        || pkg.equals("com.portfolio.procurement.agent")
                                        || pkg.startsWith("com.portfolio.procurement.agent.");
                        if (!inScope) {
                            return false;
                        }
                        return method.isAnnotatedWith(Transactional.class)
                                || method.isAnnotatedWith(jakarta.transaction.Transactional.class)
                                || owner.isAnnotatedWith(Transactional.class)
                                || owner.isAnnotatedWith(jakarta.transaction.Transactional.class);
                    }
                };
        ArchRule rule =
                methods().that(transactionalInServiceOrAgent).should(notCallExternalClients());
        rule.check(CLASSES);
    }

    @Test
    void noUnboundedRepositoryFindAllInServices() {
        ArchRule rule =
                noClasses()
                        .that()
                        .resideInAnyPackage("..service..", "..agent..")
                        .should(notCallUnboundedRepositoryFindAll());
        rule.check(CLASSES);
    }

    @Test
    void policyServicePublicMethodsShouldHaveBusinessRule() {
        ArchRule rule =
                methods()
                        .that()
                        .areDeclaredIn(PolicyService.class)
                        .and()
                        .arePublic()
                        .and()
                        .areNotStatic()
                        .should(haveAtLeastOneBusinessRule());
        rule.check(CLASSES);
    }

    @Test
    void businessRuleIdsShouldFollowConvention() {
        ArchRule rule = classes().should(haveValidBusinessRuleAnnotations());
        rule.check(CLASSES);
    }

    @Test
    void controllersShouldHaveOpenApiTag() {
        ArchRule rule =
                classes()
                        .that()
                        .resideInAPackage("..controller..")
                        .and()
                        .areAnnotatedWith(
                                org.springframework.web.bind.annotation.RestController.class)
                        .should(haveNonBlankOpenApiTag());
        rule.check(CLASSES);
    }

    @Test
    void controllerEndpointsShouldHaveOpenApiOperation() {
        ArchRule rule =
                methods()
                        .that()
                        .areDeclaredInClassesThat()
                        .resideInAPackage("..controller..")
                        .and()
                        .arePublic()
                        .and(isHttpMappingMethod())
                        .should(haveNonBlankOpenApiOperation());
        rule.check(CLASSES);
    }

    private static DescribedPredicate<JavaMethod> isHttpMappingMethod() {
        return new DescribedPredicate<>("annotated with HTTP mapping annotation") {
            @Override
            public boolean test(JavaMethod method) {
                return method.isAnnotatedWith(
                                org.springframework.web.bind.annotation.GetMapping.class)
                        || method.isAnnotatedWith(
                                org.springframework.web.bind.annotation.PostMapping.class)
                        || method.isAnnotatedWith(
                                org.springframework.web.bind.annotation.PutMapping.class)
                        || method.isAnnotatedWith(
                                org.springframework.web.bind.annotation.PatchMapping.class)
                        || method.isAnnotatedWith(
                                org.springframework.web.bind.annotation.DeleteMapping.class);
            }
        };
    }

    private static ArchCondition<JavaClass> haveNonBlankOpenApiTag() {
        return new ArchCondition<>("be annotated with @Tag having a non-blank name") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                var tagOpt =
                        item.tryGetAnnotationOfType(io.swagger.v3.oas.annotations.tags.Tag.class);
                if (tagOpt.isEmpty() || tagOpt.get().name().isBlank()) {
                    events.add(
                            SimpleConditionEvent.violated(
                                    item,
                                    item.getName()
                                            + " must declare @Tag(name = \"...\") with non-blank name"));
                }
            }
        };
    }

    private static ArchCondition<JavaMethod> haveNonBlankOpenApiOperation() {
        return new ArchCondition<>("be annotated with @Operation having a non-blank summary") {
            @Override
            public void check(JavaMethod method, ConditionEvents events) {
                var opOpt =
                        method.tryGetAnnotationOfType(
                                io.swagger.v3.oas.annotations.Operation.class);
                if (opOpt.isEmpty() || opOpt.get().summary().isBlank()) {
                    events.add(
                            SimpleConditionEvent.violated(
                                    method,
                                    method.getFullName()
                                            + " must declare @Operation(summary = \"...\")"));
                }
            }
        };
    }

    private static ArchCondition<JavaMethod> haveAtLeastOneBusinessRule() {
        return new ArchCondition<>("have at least one @BusinessRule (direct or repeatable)") {
            @Override
            public void check(JavaMethod method, ConditionEvents events) {
                var rules =
                        BusinessRuleCatalogGenerator.extractBusinessRules(method.getAnnotations());
                if (rules.isEmpty()) {
                    events.add(
                            SimpleConditionEvent.violated(
                                    method,
                                    method.getFullName() + " is missing @BusinessRule annotation"));
                }
            }
        };
    }

    public static ArchCondition<JavaClass> haveValidBusinessRuleAnnotations() {
        return new ArchCondition<>(
                "have valid @BusinessRule metadata (direct or unwrapped from @BusinessRules)") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                validateRuleData(
                        item.getName(),
                        BusinessRuleCatalogGenerator.extractBusinessRules(item.getAnnotations()),
                        item,
                        events);
                for (JavaMethod method : item.getMethods()) {
                    validateRuleData(
                            item.getName() + "#" + method.getName(),
                            BusinessRuleCatalogGenerator.extractBusinessRules(
                                    method.getAnnotations()),
                            method,
                            events);
                }
            }
        };
    }

    private static void validateRuleData(
            String target,
            java.util.List<BusinessRuleData> rules,
            Object location,
            ConditionEvents events) {
        for (BusinessRuleData data : rules) {
            if (!BUSINESS_RULE_ID_PATTERN.matcher(data.id()).matches()) {
                events.add(
                        SimpleConditionEvent.violated(
                                location,
                                target + " has invalid @BusinessRule id='" + data.id() + "'"));
            }
            if (data.title().isBlank()) {
                events.add(
                        SimpleConditionEvent.violated(
                                location, target + " has blank @BusinessRule title"));
            }
            if (data.summary().isBlank()) {
                events.add(
                        SimpleConditionEvent.violated(
                                location, target + " has blank @BusinessRule summary"));
            }
        }
    }

    private static ArchCondition<JavaClass> notCallPatternCompileOutsideStaticInitializers() {
        return new ArchCondition<>("not call Pattern.compile outside static initializers") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                for (JavaCall<?> call : item.getMethodCallsFromSelf()) {
                    if (!Pattern.class.getName().equals(call.getTargetOwner().getName())
                            || !"compile".equals(call.getName())) {
                        continue;
                    }
                    JavaCodeUnit origin = call.getOrigin();
                    if ("<clinit>".equals(origin.getName())) {
                        continue;
                    }
                    String originKey = call.getOriginOwner().getName() + "#" + origin.getName();
                    if (PATTERN_COMPILE_PERMANENT_ALLOWLIST.contains(originKey)) {
                        continue;
                    }
                    events.add(
                            SimpleConditionEvent.violated(
                                    call,
                                    originKey
                                            + " calls Pattern.compile(...) outside static initializer"));
                }
            }
        };
    }

    private static ArchCondition<JavaMethod> notCallExternalClients() {
        return new ArchCondition<>("not invoke ChatClient or RestClient inside @Transactional") {
            @Override
            public void check(JavaMethod method, ConditionEvents events) {
                for (JavaCall<?> call : method.getMethodCallsFromSelf()) {
                    String owner = call.getTargetOwner().getName();
                    if (owner.equals("org.springframework.ai.chat.client.ChatClient")
                            || owner.startsWith("org.springframework.ai.chat.client.ChatClient$")
                            || owner.equals("org.springframework.web.client.RestClient")
                            || owner.startsWith("org.springframework.web.client.RestClient$")) {
                        events.add(
                                SimpleConditionEvent.violated(
                                        call,
                                        method.getFullName()
                                                + " calls external client "
                                                + owner
                                                + "#"
                                                + call.getName()
                                                + " inside @Transactional"));
                    }
                }
            }
        };
    }

    private static ArchCondition<JavaClass> notCallUnboundedRepositoryFindAll() {
        return new ArchCondition<>("not call unbounded repository.findAll() in services/agent") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                for (JavaCall<?> call : item.getMethodCallsFromSelf()) {
                    String ownerPkg = call.getTargetOwner().getPackageName();
                    if (!ownerPkg.contains(".repository")
                            || !"findAll".equals(call.getName())
                            || !call.getTarget().getRawParameterTypes().isEmpty()) {
                        continue;
                    }
                    String originKey =
                            call.getOriginOwner().getName() + "#" + call.getOrigin().getName();
                    if (UNBOUNDED_FIND_ALL_ALLOWLIST.contains(originKey)) {
                        continue;
                    }
                    events.add(
                            SimpleConditionEvent.violated(
                                    call,
                                    originKey
                                            + " calls unbounded "
                                            + call.getTargetOwner().getSimpleName()
                                            + ".findAll()"));
                }
            }
        };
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
