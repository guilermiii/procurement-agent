package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.AuthProvidersResponse;
import com.portfolio.procurement.dto.AuthSessionResponse;
import com.portfolio.procurement.model.FederatedUser;
import com.portfolio.procurement.security.AuthCookieSupport;
import com.portfolio.procurement.security.FederatedAuthProperties;
import com.portfolio.procurement.security.JwtClaimExtractor;
import com.portfolio.procurement.service.FederatedUserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@Tag(name = "Authentication", description = "Provedores OAuth2 federados, sessão atual e logout.")
public class AuthController {

    private final FederatedAuthProperties authProperties;
    private final FederatedUserService federatedUserService;
    private final JwtClaimExtractor jwtClaimExtractor;

    public AuthController(
            FederatedAuthProperties authProperties,
            FederatedUserService federatedUserService,
            JwtClaimExtractor jwtClaimExtractor) {
        this.authProperties = authProperties;
        this.federatedUserService = federatedUserService;
        this.jwtClaimExtractor = jwtClaimExtractor;
    }

    @GetMapping("/providers")
    @Operation(summary = "Lista provedores OAuth2 federados habilitados no ambiente")
    public AuthProvidersResponse providers() {
        return new AuthProvidersResponse(
                authProperties.githubEnabled(), authProperties.googleEnabled());
    }

    @GetMapping("/me")
    @Operation(summary = "Retorna metadados da sessão autenticada (cookie HttpOnly ou Bearer JWT)")
    public AuthSessionResponse me(JwtAuthenticationToken authentication) {
        Jwt jwt = authentication.getToken();
        String sub = jwtClaimExtractor.extractSubject(jwt);
        String departmentId = safeDepartment(jwt);
        List<String> roles =
                authentication.getAuthorities().stream()
                        .map(GrantedAuthority::getAuthority)
                        .map(this::stripRolePrefix)
                        .toList();
        String primaryRole = resolvePrimaryRole(roles);

        Optional<FederatedUser> userOpt = federatedUserService.findByAppSubject(sub);
        String displayName =
                userOpt.map(FederatedUser::getDisplayName)
                        .orElseGet(() -> nonBlankOrDefault(jwt.getClaimAsString("name"), sub));
        String email =
                userOpt.map(FederatedUser::getEmail).orElseGet(() -> jwt.getClaimAsString("email"));
        String provider =
                userOpt.map(FederatedUser::getProvider)
                        .orElseGet(
                                () -> nonBlankOrDefault(jwt.getClaimAsString("provider"), "JWT"));

        return new AuthSessionResponse(
                true,
                sub,
                displayName,
                email,
                provider,
                departmentId,
                roles,
                primaryRole,
                jwt.getExpiresAt());
    }

    @PostMapping("/logout")
    @Operation(summary = "Encerra a sessão removendo o cookie HttpOnly de autenticação")
    public ResponseEntity<Void> logout(HttpServletResponse response) {
        response.addHeader(
                HttpHeaders.SET_COOKIE,
                AuthCookieSupport.clearSessionCookie(authProperties.cookieSecure()).toString());
        return ResponseEntity.noContent().build();
    }

    private String safeDepartment(Jwt jwt) {
        String dept = jwt.getClaimAsString(JwtClaimExtractor.CLAIM_DEPARTMENT_ID);
        return dept != null && !dept.isBlank() ? dept.trim() : "-";
    }

    private String stripRolePrefix(String authority) {
        if (authority != null && authority.startsWith("ROLE_")) {
            return authority.substring(5);
        }
        return authority == null ? "" : authority;
    }

    private String resolvePrimaryRole(List<String> roles) {
        if (roles.contains("IT_DIRECTOR")) {
            return "IT_DIRECTOR";
        }
        if (roles.contains("IT_MANAGER")) {
            return "IT_MANAGER";
        }
        if (roles.contains("IT_COORDINATOR")) {
            return "IT_COORDINATOR";
        }
        if (roles.contains("ADMIN")) {
            return "ADMIN";
        }
        if (roles.contains("OPS")) {
            return "OPS";
        }
        return roles.isEmpty() ? "-" : roles.get(0);
    }

    private String nonBlankOrDefault(String value, String fallback) {
        return value != null && !value.isBlank() ? value.trim() : fallback;
    }
}
