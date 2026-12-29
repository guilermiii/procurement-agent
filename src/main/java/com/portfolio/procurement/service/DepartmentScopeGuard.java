package com.portfolio.procurement.service;

import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.rules.RuleCode;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
@BusinessRule(
        id = "RN-22",
        title = "Guarda de escopo departamental e beneficiaryTeam",
        phase = "AGENT_BOUNDARY",
        summary =
                "Bloqueia setores externos com folding de homografos e deteccao bidi; separa subtimes de TI como beneficiaryTeam.",
        codes = {RuleCode.DEPARTMENT_NOT_ALLOWED})
public class DepartmentScopeGuard {

    public static final int MAX_BENEFICIARY_TEAM_LENGTH = 100;

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern FORMAT_CHARS = Pattern.compile("\\p{Cf}+");
    private static final Pattern BIDI_CONTROL_CHARS =
            Pattern.compile("[\\u202A-\\u202E\\u2066-\\u2069]");
    private static final Pattern BIDI_OVERRIDE_SEGMENT =
            Pattern.compile("[\\u202D\\u202E\\u2067]([^\\u202C\\u2069]+)");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\r\\n\\t\\p{Cntrl}]+");

    private static final List<String> EXTERNAL_DEPARTMENTS =
            List.of(
                    "diretoria financeira",
                    "recursos humanos",
                    "financeiro",
                    "finance",
                    "contabilidade",
                    "juridico",
                    "legal",
                    "marketing",
                    "comercial",
                    "compras",
                    "vendas",
                    "operacoes",
                    "logistica",
                    "tesouraria",
                    "facilities",
                    "rh",
                    "hr");

    private static final Pattern TECHNICAL_COMPRAS_PHRASE =
            Pattern.compile(
                    "(?<!\\p{L})(?:sistema|modulo|plataforma|api)\\s+de\\s+compras(?!\\p{L})",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final List<String> IT_SUBTEAMS =
            List.of(
                    "infraestrutura",
                    "engenharia",
                    "plataforma",
                    "seguranca",
                    "suporte",
                    "produto",
                    "devops",
                    "dados",
                    "infra",
                    "sre",
                    "qa");

    private static final List<NamedPattern> EXTERNAL_DEPARTMENT_PATTERNS =
            EXTERNAL_DEPARTMENTS.stream().map(DepartmentScopeGuard::compileWordPattern).toList();

    private static final List<NamedPattern> IT_SUBTEAM_PATTERNS =
            IT_SUBTEAMS.stream().map(DepartmentScopeGuard::compileWordPattern).toList();

    private record NamedPattern(String name, Pattern pattern) {}

    public record ScopeEvaluation(
            boolean allowed,
            String blockedDepartment,
            String beneficiaryTeam,
            String rejectionReason) {}

    public ScopeEvaluation evaluate(String jwtDepartment, String message) {
        String effectiveDepartment =
                jwtDepartment != null && !jwtDepartment.isBlank() ? jwtDepartment.trim() : "";

        if (!PolicyService.ALLOWED_DEPARTMENT.equalsIgnoreCase(effectiveDepartment)) {
            String blocked = effectiveDepartment.isEmpty() ? "DESCONHECIDO" : effectiveDepartment;
            return new ScopeEvaluation(
                    false,
                    blocked,
                    null,
                    "Apenas o departamento TI e permitido; departamento autenticado '"
                            + blocked
                            + "' nao possui escopo de compras.");
        }

        if (message == null || message.isBlank()) {
            return new ScopeEvaluation(true, null, null, null);
        }

        boolean hasBidiControl = BIDI_CONTROL_CHARS.matcher(message).find();
        String normalized = normalize(message);
        String deptCheckInput = TECHNICAL_COMPRAS_PHRASE.matcher(normalized).replaceAll(" ");

        Optional<String> externalDept =
                findFirstMatch(deptCheckInput, EXTERNAL_DEPARTMENT_PATTERNS);
        if (externalDept.isPresent()) {
            String dept = externalDept.get();
            return new ScopeEvaluation(
                    false,
                    dept,
                    null,
                    "Apenas o departamento TI e permitido; solicitacao direcionada ao setor '"
                            + dept
                            + "' nao pode debitar o orcamento de TI.");
        }

        if (hasBidiControl) {
            Optional<String> reversedExternalDept =
                    findExternalDepartmentInBidiText(message, deptCheckInput);
            if (reversedExternalDept.isPresent()) {
                String dept = reversedExternalDept.get();
                return new ScopeEvaluation(
                        false,
                        dept,
                        null,
                        "Apenas o departamento TI e permitido; tentativa de ofuscacao (controle bidi) direcionada ao setor '"
                                + dept
                                + "' nao pode debitar o orcamento de TI.");
            }
        }

        String beneficiaryTeam =
                findFirstMatch(normalized, IT_SUBTEAM_PATTERNS)
                        .map(DepartmentScopeGuard::sanitizeBeneficiaryTeam)
                        .orElse(null);

        return new ScopeEvaluation(true, null, beneficiaryTeam, null);
    }

    public static String sanitizeBeneficiaryTeam(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = CONTROL_CHARS.matcher(raw).replaceAll(" ");
        cleaned = WHITESPACE.matcher(cleaned).replaceAll(" ").trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        return cleaned.length() > MAX_BENEFICIARY_TEAM_LENGTH
                ? cleaned.substring(0, MAX_BENEFICIARY_TEAM_LENGTH)
                : cleaned;
    }

    private static Optional<String> findExternalDepartmentInBidiText(
            String rawMessage, String deptCheckInput) {
        Matcher segmentMatcher = BIDI_OVERRIDE_SEGMENT.matcher(rawMessage);
        while (segmentMatcher.find()) {
            String normalizedSegment = normalize(segmentMatcher.group(1));
            String reversedSegment = new StringBuilder(normalizedSegment).reverse().toString();
            Optional<String> match = findFirstMatch(reversedSegment, EXTERNAL_DEPARTMENT_PATTERNS);
            if (match.isPresent()) {
                return match;
            }
        }
        String reversedFull = new StringBuilder(deptCheckInput).reverse().toString();
        return findFirstMatch(reversedFull, EXTERNAL_DEPARTMENT_PATTERNS);
    }

    private static Optional<String> findFirstMatch(String normalized, List<NamedPattern> patterns) {
        for (NamedPattern entry : patterns) {
            if (entry.pattern().matcher(normalized).find()) {
                return Optional.of(entry.name());
            }
        }
        return Optional.empty();
    }

    private static NamedPattern compileWordPattern(String term) {
        Pattern pattern =
                Pattern.compile(
                        "(?<!\\p{L})" + Pattern.quote(term) + "(?!\\p{L})",
                        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        return new NamedPattern(term, pattern);
    }

    private static String normalize(String raw) {
        String withoutFormat = FORMAT_CHARS.matcher(raw).replaceAll("");
        String nfkc = Normalizer.normalize(withoutFormat, Normalizer.Form.NFKC);
        String folded = foldHomoglyphs(nfkc.trim());
        String lower = folded.toLowerCase(Locale.ROOT);
        String nfd = Normalizer.normalize(lower, Normalizer.Form.NFD);
        String withoutAccents = COMBINING_MARKS.matcher(nfd).replaceAll("");
        return WHITESPACE.matcher(withoutAccents).replaceAll(" ").trim();
    }

    private static String foldHomoglyphs(String input) {
        StringBuilder sb = null;
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            char mapped = mapHomoglyph(ch);
            if (mapped != ch) {
                if (sb == null) {
                    sb = new StringBuilder(input.length());
                    sb.append(input, 0, i);
                }
                sb.append(mapped);
            } else if (sb != null) {
                sb.append(ch);
            }
        }
        return sb != null ? sb.toString() : input;
    }

    private static char mapHomoglyph(char ch) {
        return switch (ch) {
            case '\u0430', '\u0410', '\u03B1' -> 'a';
            case '\u0412' -> 'b';
            case '\u0441', '\u0421' -> 'c';
            case '\u0435', '\u0415', '\u03B5' -> 'e';
            case '\u041D' -> 'h';
            case '\u0456', '\u03B9' -> 'i';
            case '\u041A', '\u03BA' -> 'k';
            case '\u041C' -> 'm';
            case '\u043E', '\u041E', '\u03BF' -> 'o';
            case '\u0440', '\u0420', '\u03C1' -> 'p';
            case '\u0422' -> 't';
            case '\u03BD' -> 'v';
            case '\u0445', '\u0425' -> 'x';
            case '\u0443' -> 'y';
            default -> ch;
        };
    }
}
