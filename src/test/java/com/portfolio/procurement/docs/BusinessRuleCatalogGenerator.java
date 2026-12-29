package com.portfolio.procurement.docs;

import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.rules.BusinessRules;
import com.portfolio.procurement.rules.RuleCode;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Deterministic, reflection-free-at-runtime generator for {@code docs/product/rule-catalog.md}.
 *
 * <p>Explicitly unwraps repeatable {@link BusinessRules} containers so multi-rule methods (such as
 * {@code PolicyService.evaluateWithDoA}) are never dropped by ArchUnit or bytecode inspection.
 */
public final class BusinessRuleCatalogGenerator {

    private static final String BASE_PACKAGE = "com.portfolio.procurement";

    private BusinessRuleCatalogGenerator() {}

    public record RuleEntry(
            String ruleId,
            String phase,
            String title,
            String className,
            String methodName,
            String summary,
            List<String> codes) {}

    public static List<RuleEntry> extractFromProductionClasses() {
        JavaClasses classes =
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                        .importPackages(BASE_PACKAGE);
        return extractFromClasses(classes);
    }

    public static List<RuleEntry> extractFromClasses(JavaClasses classes) {
        List<RuleEntry> entries = new ArrayList<>();
        for (JavaClass javaClass : classes) {
            if (javaClass.isInterface() && !javaClass.isAnnotation()) {
                continue;
            }
            for (BusinessRuleData data : extractBusinessRules(javaClass.getAnnotations())) {
                entries.add(
                        new RuleEntry(
                                data.id(),
                                data.phase(),
                                data.title(),
                                javaClass.getSimpleName(),
                                "<class>",
                                data.summary(),
                                data.codes()));
            }
            for (JavaMethod method : javaClass.getMethods()) {
                for (BusinessRuleData data : extractBusinessRules(method.getAnnotations())) {
                    entries.add(
                            new RuleEntry(
                                    data.id(),
                                    data.phase(),
                                    data.title(),
                                    javaClass.getSimpleName(),
                                    method.getName(),
                                    data.summary(),
                                    data.codes()));
                }
            }
        }
        entries.sort(
                Comparator.comparing(RuleEntry::ruleId)
                        .thenComparing(RuleEntry::phase)
                        .thenComparing(RuleEntry::className)
                        .thenComparing(RuleEntry::methodName)
                        .thenComparing(RuleEntry::title));
        return List.copyOf(entries);
    }

    public static List<BusinessRuleData> extractBusinessRulesFromElement(AnnotatedElement element) {
        BusinessRule[] rules = element.getAnnotationsByType(BusinessRule.class);
        List<BusinessRuleData> out = new ArrayList<>(rules.length);
        for (BusinessRule rule : rules) {
            List<String> codes = Arrays.stream(rule.codes()).map(RuleCode::code).toList();
            out.add(
                    new BusinessRuleData(
                            rule.id(), rule.title(), rule.phase(), rule.summary(), codes));
        }
        return out;
    }

    public static List<BusinessRuleData> extractBusinessRulesFromMethod(Method method) {
        return extractBusinessRulesFromElement(method);
    }

    /**
     * Extracts all {@link BusinessRule} annotations from ArchUnit annotations, explicitly
     * unwrapping {@link BusinessRules} repeatable containers.
     */
    public static List<BusinessRuleData> extractBusinessRules(
            Iterable<? extends JavaAnnotation<?>> annotations) {
        List<BusinessRuleData> result = new ArrayList<>();
        for (JavaAnnotation<?> annotation : annotations) {
            String typeName = annotation.getRawType().getName();
            if (BusinessRule.class.getName().equals(typeName)) {
                result.add(toRuleData(annotation));
            } else if (BusinessRules.class.getName().equals(typeName)) {
                Optional<Object> containerValue = annotation.get("value");
                if (containerValue.isPresent()
                        && containerValue.get() instanceof JavaAnnotation<?>[] nested) {
                    for (JavaAnnotation<?> inner : nested) {
                        result.add(toRuleData(inner));
                    }
                }
            }
        }
        return result;
    }

    public record BusinessRuleData(
            String id, String title, String phase, String summary, List<String> codes) {}

    private static BusinessRuleData toRuleData(JavaAnnotation<?> annotation) {
        String id = stringProp(annotation, "id");
        String title = stringProp(annotation, "title");
        String phase = stringProp(annotation, "phase");
        String summary = stringProp(annotation, "summary");
        List<String> codes = extractCodeNames(annotation);
        return new BusinessRuleData(id, title, phase, summary, codes);
    }

    private static String stringProp(JavaAnnotation<?> annotation, String name) {
        return annotation.get(name).map(Object::toString).orElse("");
    }

    private static List<String> extractCodeNames(JavaAnnotation<?> annotation) {
        Optional<Object> raw = annotation.get("codes");
        if (raw.isEmpty()) {
            return List.of();
        }
        Object value = raw.get();
        if (value instanceof com.tngtech.archunit.core.domain.JavaEnumConstant[] enumConstants) {
            return Arrays.stream(enumConstants)
                    .map(com.tngtech.archunit.core.domain.JavaEnumConstant::name)
                    .toList();
        }
        return List.of();
    }

    public static String renderMarkdown() {
        List<RuleEntry> entries = extractFromProductionClasses();
        return renderMarkdown(entries, Arrays.asList(RuleCode.values()));
    }

    public static String renderMarkdown(List<RuleEntry> entries, List<RuleCode> ruleCodes) {
        StringBuilder sb = new StringBuilder(8192);
        sb.append("# Catálogo Vivo de Regras de Negócio e Códigos (`RuleCode`)\n\n");
        sb.append(
                "> **Arquivo gerado automaticamente — não edite manualmente.** Validado por `BusinessRuleCatalogTest` no `mvn verify -DexcludedGroups=eval`.\n");
        sb.append(
                "> Fonte: anotações `@BusinessRule` / `@BusinessRules` e enum `com.portfolio.procurement.rules.RuleCode`.\n");
        sb.append(
                "> Para regenerar após alterar regras ou códigos: `mvn test -Dtest=BusinessRuleCatalogTest -DupdateRuleCatalog=true`.\n\n");
        sb.append("---\n\n");

        sb.append("## 1. Mapeamento Código × Regras (`@BusinessRule`)\n\n");
        sb.append("| Regra | Fase | Título | Origem | Códigos Associados | Resumo |\n");
        sb.append("| :--- | :--- | :--- | :--- | :--- | :--- |\n");
        for (RuleEntry entry : entries) {
            String origin =
                    "<class>".equals(entry.methodName())
                            ? "`" + entry.className() + "`"
                            : "`" + entry.className() + "#" + entry.methodName() + "`";
            String codes =
                    entry.codes().isEmpty()
                            ? "—"
                            : entry.codes().stream()
                                    .sorted()
                                    .map(c -> "`" + c + "`")
                                    .collect(Collectors.joining(", "));
            sb.append("| `")
                    .append(escapeCell(entry.ruleId()))
                    .append("` | `")
                    .append(escapeCell(entry.phase()))
                    .append("` | ")
                    .append(escapeCell(entry.title()))
                    .append(" | ")
                    .append(origin)
                    .append(" | ")
                    .append(codes)
                    .append(" | ")
                    .append(escapeCell(entry.summary()))
                    .append(" |\n");
        }

        sb.append("\n---\n\n");
        sb.append("## 2. Catálogo Canônico de Códigos (`RuleCode` — ")
                .append(ruleCodes.size())
                .append(" códigos)\n\n");
        sb.append(
                "| Código | Regra | Categoria | HTTP Status | Contexto de Emissão | `reportPolicyRejection` | Descrição |\n");
        sb.append("| :--- | :--- | :--- | :--- | :--- | :---: | :--- |\n");

        List<RuleCode> sortedCodes = new ArrayList<>(ruleCodes);
        sortedCodes.sort(Comparator.comparing(c -> c.code().toUpperCase(Locale.ROOT)));
        for (RuleCode code : sortedCodes) {
            String statuses =
                    code.httpStatuses().isEmpty()
                            ? "*(persistido)*"
                            : code.httpStatuses().stream()
                                    .sorted()
                                    .map(String::valueOf)
                                    .collect(Collectors.joining(", "));
            sb.append("| `")
                    .append(code.code())
                    .append("` | `")
                    .append(code.ruleId())
                    .append("` | `")
                    .append(code.category().name())
                    .append("` | ")
                    .append(statuses)
                    .append(" | ")
                    .append(escapeCell(code.emissionContext()))
                    .append(" | ")
                    .append(code.agentReportable() ? "Sim" : "Não")
                    .append(" | ")
                    .append(escapeCell(code.description()))
                    .append(" |\n");
        }

        return sb.toString();
    }

    private static String escapeCell(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("|", "\\|").replace("\r", " ").replace("\n", " ").trim();
    }
}
