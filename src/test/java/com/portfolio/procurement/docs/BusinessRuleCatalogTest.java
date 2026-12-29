package com.portfolio.procurement.docs;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.portfolio.procurement.ArchitectureTest;
import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.rules.RuleCode;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class BusinessRuleCatalogTest {

    static final Path CATALOG_PATH = Path.of("docs/product/rule-catalog.md");

    static class MultiRuleFixture {
        @BusinessRule(
                id = "RN-01",
                title = "Primeira regra",
                phase = "PRE_QUOTE",
                summary = "Resumo um",
                codes = {RuleCode.DEPARTMENT_NOT_ALLOWED})
        @BusinessRule(
                id = "RN-04",
                title = "Segunda regra",
                phase = "QUOTE_INFOSEC",
                summary = "Resumo dois",
                codes = {RuleCode.SUPPLIER_BLOCKED})
        void multiRuleMethod() {}
    }

    static class InvalidContainerFixture {
        @BusinessRule(id = "RN-01", title = "Valida", phase = "PRE_QUOTE", summary = "Ok")
        @BusinessRule(id = "BAD-ID", title = "Invalida", phase = "PRE_QUOTE", summary = "Fail")
        void invalidContainerMethod() {}
    }

    @Test
    void generatorShouldUnwrapRepeatableBusinessRulesContainer() {
        JavaClasses fixtureClasses = new ClassFileImporter().importClasses(MultiRuleFixture.class);
        List<BusinessRuleCatalogGenerator.RuleEntry> entries =
                BusinessRuleCatalogGenerator.extractFromClasses(fixtureClasses);

        assertThat(entries).hasSize(2);
        assertThat(entries)
                .extracting(BusinessRuleCatalogGenerator.RuleEntry::ruleId)
                .containsExactly("RN-01", "RN-04");
        assertThat(entries.getFirst().codes()).containsExactly("DEPARTMENT_NOT_ALLOWED");
        assertThat(entries.get(1).codes()).containsExactly("SUPPLIER_BLOCKED");
    }

    @Test
    void archUnitRuleShouldRejectInvalidRuleIdInsideRepeatableContainer() {
        JavaClasses fixtureClasses =
                new ClassFileImporter().importClasses(InvalidContainerFixture.class);

        assertThatThrownBy(
                        () ->
                                classes()
                                        .should(ArchitectureTest.haveValidBusinessRuleAnnotations())
                                        .check(fixtureClasses))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("BAD-ID");
    }

    @Test
    void productionClassesShouldCoverAllRulesRn00ThroughRn27() {
        List<BusinessRuleCatalogGenerator.RuleEntry> entries =
                BusinessRuleCatalogGenerator.extractFromProductionClasses();
        Set<String> coveredRuleIds =
                entries.stream()
                        .map(BusinessRuleCatalogGenerator.RuleEntry::ruleId)
                        .collect(Collectors.toSet());

        for (int i = 0; i <= 27; i++) {
            String expected = String.format("RN-%02d", i);
            assertThat(coveredRuleIds)
                    .as("Missing @BusinessRule annotation for %s", expected)
                    .contains(expected);
        }
    }

    @Test
    void generatedCatalogShouldMatchDocsProductRuleCatalogMarkdown() throws IOException {
        String generated = BusinessRuleCatalogGenerator.renderMarkdown();
        if (Boolean.getBoolean("updateRuleCatalog")) {
            Files.createDirectories(CATALOG_PATH.getParent());
            Files.writeString(CATALOG_PATH, generated, StandardCharsets.UTF_8);
        }

        assertThat(CATALOG_PATH)
                .as(
                        "docs/product/rule-catalog.md does not exist. Run: mvn test -Dtest=BusinessRuleCatalogTest -DupdateRuleCatalog=true")
                .exists();

        String onDisk =
                Files.readString(CATALOG_PATH, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertThat(onDisk)
                .as(
                        "docs/product/rule-catalog.md drifted from code annotations/RuleCode. Regenerate with: mvn test -Dtest=BusinessRuleCatalogTest -DupdateRuleCatalog=true")
                .isEqualTo(generated);
    }
}
