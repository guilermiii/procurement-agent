package com.portfolio.procurement.service;

import com.portfolio.procurement.model.AgentResponseMode;
import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.rules.RuleCode;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
@BusinessRule(
        id = "RN-21",
        title = "Classificacao QUERY vs TRANSACTION",
        phase = "AGENT_BOUNDARY",
        summary =
                "Perguntas informativas/hipoteticas entram em QUERY read-only; locucoes operacionais permanecem em TRANSACTION.",
        codes = {RuleCode.READ_ONLY_QUERY})
public class AgentIntentClassifier {

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern FORMAT_CHARS = Pattern.compile("\\p{Cf}+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private static final Pattern INTERROGATIVE_OR_CONDITIONAL_PATTERN =
            Pattern.compile(
                    "(?<!\\p{L})(?:"
                            + "se\\s+(?:eu|nos|a\\s+gente)"
                            + "|caso\\s+(?:eu|nos|a\\s+gente)"
                            + "|posso|podemos|poderia|poderiam"
                            + "|por\\s+que"
                            + "|(?:qt|qto|qnt|quanto|quantos)\\s+(?:sai|custa|custam|fica|ficam|vale|ta|esta|tenho|tem|da)"
                            + "|qual|quais"
                            + "|existe|existem"
                            + "|(?:tem|ha)\\s+(?:no|em)\\s+estoque"
                            + "|tem\\s+estoque"
                            + "|(?:vai|seria|sera)\\s+(?:ser\\s+)?bloquead[oa]s?"
                            + "|como\\s+(?:funciona|funcionam|esta|estao|ficou|ficaram|faco|consultar|saber|ver)"
                            + "|o\\s+que\\s+(?:e|sao|tem|significa|acontece)"
                            + "|simular\\s+(?:uma\\s+|a\\s+)?(?:compra|pedido|solicitacao|aquisicao)"
                            + "|simulacao\\s+de\\s+(?:uma\\s+|a\\s+)?(?:compra|pedido|solicitacao|aquisicao)"
                            + ")(?!\\p{L})"
                            + "|^(?:(?:oi|ola|bom\\s+dia|boa\\s+tarde|boa\\s+noite|ei)\\W+)?(?:rola|da\\s+pra|da\\s+para)\\s+(?:pegar|usar|comprar|assinar|pedir)(?!\\p{L})"
                            + "|(?:^|[,;.!]\\s*)(?:(?:oi|ola|bom\\s+dia|boa\\s+tarde|boa\\s+noite)\\W+)?e\\s+se(?!\\p{L})(?!\\s+(?:possivel|der|puder|necessario|for\\s+o\\s+caso)(?!\\p{L}))"
                            + "|^porque(?!\\p{L})",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Pattern INFORMATIONAL_LOOKUP_PATTERN =
            Pattern.compile(
                    "(?<!\\p{L})(?:"
                            + "meus\\s+pedidos"
                            + "|meu\\s+pedido"
                            + "|status\\s+d[eo]s?\\s+pedidos?"
                            + "|historico\\s+de\\s+pedidos"
                            + "|(?:listar|consultar|ver|mostrar|mostre)\\s+(?:meus\\s+|os\\s+)?pedidos"
                            + "|(?:meu|nosso)\\s+orcamento"
                            + "|(?:to|estou)\\s+com\\s+(?:qt|qto|qnt|quanto)\\s+de\\s+(?:verba|saldo|orcamento)"
                            + "|saldo\\s+d[eo]\\s+orcamento"
                            + "|orcamento\\s+disponivel"
                            + "|tenho\\s+orcamento"
                            + "|(?:listar|consultar|ver|mostrar|mostre)\\s+(?:o\\s+)?(?:orcamento|catalogo|estoque|fornecedores)"
                            + "|duvida|duvidas|explicar|explique|ajuda"
                            + ")(?!\\p{L})"
                            + "|^(?:(?:oi|ola|bom\\s+dia|boa\\s+tarde|boa\\s+noite|ei)\\W+)?(?:(?:ver|consultar|mostrar|mostre|checar|conferir)\\s+(?:a\\s+|o\\s+)?)?(?:verba|saldo)\\s+(?:de\\s+|do\\s+|da\\s+)?(?:opex|capex|ti)(?!\\p{L})"
                            + "|^(?:oi|ola|bom\\s+dia|boa\\s+tarde|boa\\s+noite)\\W*$",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    public AgentResponseMode classify(String message) {
        if (message == null || message.isBlank()) {
            return AgentResponseMode.QUERY;
        }
        if (hasInterrogativeOrConditionalMarker(message) || hasInformationalLookupMarker(message)) {
            return AgentResponseMode.QUERY;
        }
        return AgentResponseMode.TRANSACTION;
    }

    public boolean hasInterrogativeOrConditionalMarker(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String normalized = normalize(message);
        if (normalized.indexOf('?') >= 0) {
            return true;
        }
        return INTERROGATIVE_OR_CONDITIONAL_PATTERN.matcher(normalized).find();
    }

    public boolean hasInformationalLookupMarker(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String normalized = normalize(message);
        return INFORMATIONAL_LOOKUP_PATTERN.matcher(normalized).find();
    }

    private static String normalize(String raw) {
        String withoutFormat = FORMAT_CHARS.matcher(raw).replaceAll("");
        String nfkc = Normalizer.normalize(withoutFormat, Normalizer.Form.NFKC);
        String lower = nfkc.trim().toLowerCase(Locale.ROOT);
        String nfd = Normalizer.normalize(lower, Normalizer.Form.NFD);
        String withoutAccents = COMBINING_MARKS.matcher(nfd).replaceAll("");
        return WHITESPACE.matcher(withoutAccents).replaceAll(" ").trim();
    }
}
