package com.portfolio.procurement.security;

import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.rules.BusinessRule;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

@Component
@BusinessRule(
        id = "RN-00",
        title = "Extracao de identidade e papeis exclusivamente do JWT",
        phase = "SECURITY",
        summary =
                "Extrai requester (sub), department (department_id) e roles/scope/scp exclusivamente do token JWT.")
public class JwtClaimExtractor {

    public static final String CLAIM_DEPARTMENT_ID = "department_id";
    public static final String CLAIM_ROLES = "roles";
    public static final String CLAIM_SCOPE = "scope";
    public static final String CLAIM_SCP = "scp";

    public static final String ROLE_IT_COORDINATOR = "ROLE_IT_COORDINATOR";
    public static final String ROLE_IT_MANAGER = "ROLE_IT_MANAGER";
    public static final String ROLE_IT_DIRECTOR = "ROLE_IT_DIRECTOR";
    public static final String ROLE_ADMIN = "ROLE_ADMIN";
    public static final String ROLE_OPS = "ROLE_OPS";

    private static final Set<String> PRIVILEGED_READ_ROLES =
            Set.of(ROLE_IT_COORDINATOR, ROLE_IT_MANAGER, ROLE_IT_DIRECTOR, ROLE_ADMIN, ROLE_OPS);

    public String extractSubject(Jwt jwt) {
        String subject = jwt != null ? jwt.getSubject() : null;
        if (subject == null || subject.isBlank()) {
            throw new AccessDeniedException("Token JWT sem claim sub obrigatoria");
        }
        return subject.trim();
    }

    public String extractDepartment(Jwt jwt) {
        String department = jwt != null ? jwt.getClaimAsString(CLAIM_DEPARTMENT_ID) : null;
        if (department == null || department.isBlank()) {
            throw new AccessDeniedException("Token JWT sem claim department_id obrigatoria");
        }
        return department.trim();
    }

    public Collection<GrantedAuthority> extractAuthorities(Jwt jwt) {
        Set<GrantedAuthority> authorities = new LinkedHashSet<>();
        if (jwt == null) {
            return authorities;
        }
        addClaimAsRoles(jwt.getClaim(CLAIM_ROLES), authorities);
        addClaimAsRoles(jwt.getClaim(CLAIM_SCOPE), authorities);
        addClaimAsRoles(jwt.getClaim(CLAIM_SCP), authorities);
        return authorities;
    }

    public boolean hasPrivilegedReadAccess(JwtAuthenticationToken authentication) {
        if (authentication == null) {
            return false;
        }
        return hasPrivilegedReadAccess(authentication.getAuthorities());
    }

    public boolean hasPrivilegedReadAccess(Collection<? extends GrantedAuthority> authorities) {
        if (authorities == null || authorities.isEmpty()) {
            return false;
        }
        return authorities.stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(PRIVILEGED_READ_ROLES::contains);
    }

    public ApproverRole extractApproverRole(JwtAuthenticationToken authentication) {
        if (authentication == null) {
            throw new AccessDeniedException("Autenticacao JWT obrigatoria");
        }
        return extractApproverRole(authentication.getAuthorities());
    }

    public ApproverRole extractApproverRole(Collection<? extends GrantedAuthority> authorities) {
        if (authorities == null || authorities.isEmpty()) {
            throw new AccessDeniedException("Usuario nao possui papel de aprovacao autorizado");
        }
        boolean isDirector =
                authorities.stream()
                        .map(GrantedAuthority::getAuthority)
                        .anyMatch(ROLE_IT_DIRECTOR::equals);
        if (isDirector) {
            return ApproverRole.IT_DIRECTOR;
        }
        boolean isManager =
                authorities.stream()
                        .map(GrantedAuthority::getAuthority)
                        .anyMatch(ROLE_IT_MANAGER::equals);
        if (isManager) {
            return ApproverRole.IT_MANAGER;
        }
        boolean isCoordinator =
                authorities.stream()
                        .map(GrantedAuthority::getAuthority)
                        .anyMatch(ROLE_IT_COORDINATOR::equals);
        if (isCoordinator) {
            return ApproverRole.IT_COORDINATOR;
        }
        throw new AccessDeniedException(
                "Usuario nao possui papel de aprovacao autorizado (ROLE_IT_COORDINATOR, ROLE_IT_MANAGER ou ROLE_IT_DIRECTOR)");
    }

    private void addClaimAsRoles(Object claim, Set<GrantedAuthority> target) {
        if (claim == null) {
            return;
        }
        if (claim instanceof Collection<?> values) {
            for (Object value : values) {
                if (value != null) {
                    addNormalizedRole(value.toString(), target);
                }
            }
        } else if (claim instanceof String text) {
            for (String token : text.split("[\\s,]+")) {
                addNormalizedRole(token, target);
            }
        }
    }

    private void addNormalizedRole(String raw, Set<GrantedAuthority> target) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        if (!normalized.startsWith("ROLE_")) {
            normalized = "ROLE_" + normalized;
        }
        target.add(new SimpleGrantedAuthority(normalized));
    }
}
