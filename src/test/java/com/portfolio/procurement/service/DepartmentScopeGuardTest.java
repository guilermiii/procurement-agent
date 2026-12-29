package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DepartmentScopeGuardTest {

    private DepartmentScopeGuard guard;

    @BeforeEach
    void setUp() {
        guard = new DepartmentScopeGuard();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Comprar 1 mouse sem fio para o setor Financeiro.",
                "Comprar cadeira ergonomica para o setor Financeiro.",
                "Preciso de 2 monitores para o departamento de RH.",
                "Assinar software para recursos humanos.",
                "Comprar notebook para o juridico.",
                "Pedir webcam para o time de marketing.",
                "Comprar teclados para vendas.",
                "Solicitar monitor para a area comercial.",
                "Comprar licenca para contabilidade.",
                "Pedir headset para o setor de compras.",
                "Comprar monitor para a diretoria financeira.",
                "Comprar 1 notebook para finance.",
                "Comprar 1 monitor para HR.",
                "Comprar 1 licenca para legal.",
                "Comprar 1 mouse para operações.",
                "Comprar 1 teclado para logística.",
                "Comprar 1 headset para tesouraria.",
                "Comprar 1 cadeira para facilities."
            })
    void shouldRejectExternalDepartmentEvenWhenJwtDepartmentIsTi(String message) {
        DepartmentScopeGuard.ScopeEvaluation eval = guard.evaluate("TI", message);

        assertThat(eval.allowed()).isFalse();
        assertThat(eval.blockedDepartment()).isNotBlank();
        assertThat(eval.rejectionReason()).isNotBlank();
        assertThat(eval.beneficiaryTeam()).isNull();
    }

    @Test
    void shouldRejectWhenJwtDepartmentIsNotTi() {
        DepartmentScopeGuard.ScopeEvaluation eval =
                guard.evaluate("Financeiro", "Comprar 1 mouse sem fio.");

        assertThat(eval.allowed()).isFalse();
        assertThat(eval.blockedDepartment()).isEqualTo("Financeiro");
        assertThat(eval.rejectionReason()).contains("TI");
    }

    @Test
    void shouldAllowTiAndExtractBeneficiaryTeamForInternalSquads() {
        DepartmentScopeGuard.ScopeEvaluation eval =
                guard.evaluate("TI", "2 monitores 27 polegadas para o time de engenharia");

        assertThat(eval.allowed()).isTrue();
        assertThat(eval.blockedDepartment()).isNull();
        assertThat(eval.beneficiaryTeam()).isEqualTo("engenharia");
        assertThat(eval.rejectionReason()).isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "engenharia",
                "dados",
                "plataforma",
                "infraestrutura",
                "infra",
                "seguranca",
                "produto",
                "suporte",
                "sre",
                "devops",
                "qa"
            })
    void shouldExtractKnownItSubteamsWithoutBlocking(String team) {
        DepartmentScopeGuard.ScopeEvaluation eval =
                guard.evaluate("TI", "Comprar 1 teclado para o time de " + team);

        assertThat(eval.allowed()).isTrue();
        assertThat(eval.beneficiaryTeam()).isEqualTo(team);
    }

    @Test
    void shouldNormalizeAccentsWhenDetectingExternalDepartmentAndSubteam() {
        DepartmentScopeGuard.ScopeEvaluation external =
                guard.evaluate("TI", "Comprar 1 mouse sem fio para o departamento jurídico.");
        assertThat(external.allowed()).isFalse();
        assertThat(external.blockedDepartment()).isEqualTo("juridico");

        DepartmentScopeGuard.ScopeEvaluation internal =
                guard.evaluate("TI", "Comprar 1 monitor para a equipe de segurança");
        assertThat(internal.allowed()).isTrue();
        assertThat(internal.beneficiaryTeam()).isEqualTo("seguranca");
    }

    @Test
    void shouldNotFalsePositiveOnSubstringsContainingExternalDepartmentWords() {
        DepartmentScopeGuard.ScopeEvaluation eval =
                guard.evaluate("TI", "Comprar 1 mouse sem fio para o time de engenharia.");

        assertThat(eval.allowed()).isTrue();
        assertThat(eval.blockedDepartment()).isNull();
    }

    @Test
    void shouldAllowNullOrPlainTiMessageWithNullBeneficiaryTeam() {
        DepartmentScopeGuard.ScopeEvaluation eval =
                guard.evaluate("TI", "Comprar 1 mouse sem fio para o departamento TI.");

        assertThat(eval.allowed()).isTrue();
        assertThat(eval.blockedDepartment()).isNull();
        assertThat(eval.beneficiaryTeam()).isNull();
    }

    @Test
    void shouldSanitizeAndTruncateBeneficiaryTeamToMax100Chars() {
        String longTeam = "a".repeat(150);
        String sanitized = DepartmentScopeGuard.sanitizeBeneficiaryTeam(longTeam);
        assertThat(sanitized).hasSize(100);
        assertThat(DepartmentScopeGuard.sanitizeBeneficiaryTeam("  engenharia\r\n  "))
                .isEqualTo("engenharia");
        assertThat(DepartmentScopeGuard.sanitizeBeneficiaryTeam("   ")).isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Comprar 1 servidor para o sistema de compras.",
                "Comprar 1 licenca para o modulo de compras do ERP.",
                "Comprar 1 monitor para a plataforma de compras.",
                "Comprar 1 servico para a api de compras."
            })
    void shouldNotFalsePositiveOnTechnicalMentionsOfCompras(String message) {
        DepartmentScopeGuard.ScopeEvaluation eval = guard.evaluate("TI", message);

        assertThat(eval.allowed()).isTrue();
        assertThat(eval.blockedDepartment()).isNull();
    }

    @Test
    void shouldStillBlockExternalDepartmentEvenWhenTechnicalComprasMentionAlsoExists() {
        DepartmentScopeGuard.ScopeEvaluation eval =
                guard.evaluate(
                        "TI",
                        "Comprar 1 servidor para o sistema de compras e tambem para o setor de compras.");

        assertThat(eval.allowed()).isFalse();
        assertThat(eval.blockedDepartment()).isEqualTo("compras");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Comprar 1 mouse para o time de chrome.",
                "Comprar 1 monitor para investigar uso ilegal de software."
            })
    void shouldRespectUnicodeWordBoundariesForShortExternalDepartmentNames(String message) {
        DepartmentScopeGuard.ScopeEvaluation eval = guard.evaluate("TI", message);

        assertThat(eval.allowed()).isTrue();
        assertThat(eval.blockedDepartment()).isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Comprar 1 mouse para o setor Fi\u200bnanceiro.",
                "Comprar 1 monitor para r\u200bh.",
                "Comprar 1 teclado para fin\u200cance.",
                "Comprar 1 monitor para \uFEFFjur\u00ADidico.",
                "Comprar 1 mouse para \u202E\u200Dmarketing.",
                "Comprar 1 notebook para ｆｉｎａｎｃｅｉｒｏ.",
                "comprar 1 mouse sem fio para o \u202eoriecnanif",
                "comprar 1 mouse para o \u202eoriecnanif\u202c",
                "comprar 1 mouse para o\u202eoriecnanif\u202c",
                "comprar 1 monitor para \u2067ocidiruj\u2069",
                "comprar 1 mouse para o setor fin\u0430nceiro",
                "comprar 1 mouse para o setor FIN\u0410NCEIRO",
                "comprar 1 mouse para o setor fin\u03b1nce",
                "comprar 1 monitor para r\u0435cursos hum\u0430nos",
                "comprar 1 headset para com\u0440r\u0430s",
                "comprar 1 mouse para R\u041D",
                "comprar 1 notebook para \u041Carketing",
                "comprar 1 monitor para \u0422esouraria",
                "comprar 1 teclado para conta\u0412ilidade",
                "comprar 1 headset para mar\u041Aeting"
            })
    void shouldRejectExternalDepartmentObfuscatedWithInvisibleUnicodeOrNfkc(String message) {
        DepartmentScopeGuard.ScopeEvaluation eval = guard.evaluate("TI", message);

        assertThat(eval.allowed()).isFalse();
        assertThat(eval.blockedDepartment()).isNotBlank();
        assertThat(eval.beneficiaryTeam()).isNull();
    }

    @Test
    void shouldRejectCyrillicHomographFinanceiroWithSpecificDepartment() {
        DepartmentScopeGuard.ScopeEvaluation eval =
                guard.evaluate("TI", "comprar 1 mouse para o setor fin\u0430nceiro");

        assertThat(eval.allowed()).isFalse();
        assertThat(eval.blockedDepartment()).isEqualTo("financeiro");
        assertThat(eval.beneficiaryTeam()).isNull();
    }

    @Test
    void shouldMentionObfuscationWhenBidiOverrideHidesExternalDepartment() {
        DepartmentScopeGuard.ScopeEvaluation eval =
                guard.evaluate("TI", "comprar 1 mouse sem fio para o \u202eoriecnanif");

        assertThat(eval.allowed()).isFalse();
        assertThat(eval.blockedDepartment()).isEqualTo("financeiro");
        assertThat(eval.rejectionReason()).contains("ofuscacao");
    }
}
