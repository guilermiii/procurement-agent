package com.portfolio.procurement.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.portfolio.procurement.model.ApproverRole;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

class JwtClaimExtractorTest {

    private final JwtClaimExtractor extractor = new JwtClaimExtractor();

    private Jwt buildJwt(String subject, Map<String, Object> claims) {
        return Jwt.withTokenValue("token")
                .header("alg", "HS256")
                .subject(subject)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .claims(c -> c.putAll(claims))
                .build();
    }

    @Test
    void extractsSubjectAndDepartment() {
        Jwt jwt = buildJwt("alice", Map.of("department_id", "TI"));

        assertThat(extractor.extractSubject(jwt)).isEqualTo("alice");
        assertThat(extractor.extractDepartment(jwt)).isEqualTo("TI");
    }

    @Test
    void throwsWhenSubjectOrDepartmentMissing() {
        Jwt noSub = buildJwt(null, Map.of("department_id", "TI"));
        Jwt noDept = buildJwt("alice", Map.of());

        assertThatThrownBy(() -> extractor.extractSubject(noSub))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> extractor.extractDepartment(noDept))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void extractsAuthoritiesFromRolesList() {
        Jwt jwt = buildJwt("bob", Map.of("roles", List.of("IT_MANAGER", "ROLE_EMPLOYEE")));

        Collection<GrantedAuthority> authorities = extractor.extractAuthorities(jwt);

        assertThat(authorities)
                .extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("ROLE_IT_MANAGER", "ROLE_EMPLOYEE");
    }

    @Test
    void extractsAuthoritiesFromScopeString() {
        Jwt jwt = buildJwt("carol", Map.of("scope", "IT_DIRECTOR orders:write"));

        Collection<GrantedAuthority> authorities = extractor.extractAuthorities(jwt);

        assertThat(authorities)
                .extracting(GrantedAuthority::getAuthority)
                .contains("ROLE_IT_DIRECTOR", "ROLE_ORDERS:WRITE");
    }

    @Test
    void mapsApproverRolePreferringDirectorOverManagerOverCoordinator() {
        List<GrantedAuthority> coordOnly =
                List.of(new SimpleGrantedAuthority("ROLE_IT_COORDINATOR"));
        List<GrantedAuthority> coordAndManager =
                List.of(
                        new SimpleGrantedAuthority("ROLE_IT_COORDINATOR"),
                        new SimpleGrantedAuthority("ROLE_IT_MANAGER"));
        List<GrantedAuthority> managerOnly = List.of(new SimpleGrantedAuthority("ROLE_IT_MANAGER"));
        List<GrantedAuthority> both =
                List.of(
                        new SimpleGrantedAuthority("ROLE_IT_MANAGER"),
                        new SimpleGrantedAuthority("ROLE_IT_DIRECTOR"));
        List<GrantedAuthority> employeeOnly = List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE"));

        assertThat(extractor.extractApproverRole(coordOnly)).isEqualTo(ApproverRole.IT_COORDINATOR);
        assertThat(extractor.extractApproverRole(coordAndManager))
                .isEqualTo(ApproverRole.IT_MANAGER);
        assertThat(extractor.extractApproverRole(managerOnly)).isEqualTo(ApproverRole.IT_MANAGER);
        assertThat(extractor.extractApproverRole(both)).isEqualTo(ApproverRole.IT_DIRECTOR);
        assertThatThrownBy(() -> extractor.extractApproverRole(employeeOnly))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void identifiesPrivilegedReadRolesCorrectly() {
        assertThat(
                        extractor.hasPrivilegedReadAccess(
                                List.of(new SimpleGrantedAuthority("ROLE_IT_COORDINATOR"))))
                .isTrue();
        assertThat(
                        extractor.hasPrivilegedReadAccess(
                                List.of(new SimpleGrantedAuthority("ROLE_IT_MANAGER"))))
                .isTrue();
        assertThat(
                        extractor.hasPrivilegedReadAccess(
                                List.of(new SimpleGrantedAuthority("ROLE_IT_DIRECTOR"))))
                .isTrue();
        assertThat(
                        extractor.hasPrivilegedReadAccess(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .isTrue();
        assertThat(
                        extractor.hasPrivilegedReadAccess(
                                List.of(new SimpleGrantedAuthority("ROLE_OPS"))))
                .isTrue();
        assertThat(
                        extractor.hasPrivilegedReadAccess(
                                List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE"))))
                .isFalse();
        assertThat(extractor.hasPrivilegedReadAccess(List.of())).isFalse();
    }
}
