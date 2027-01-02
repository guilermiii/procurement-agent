package com.portfolio.procurement.security;

import com.portfolio.procurement.model.FederatedUser;
import com.portfolio.procurement.service.FederatedAccountDisabledException;
import com.portfolio.procurement.service.FederatedUserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;

public class FederatedOAuthSuccessHandler implements AuthenticationSuccessHandler {

    private static final Logger log = LoggerFactory.getLogger(FederatedOAuthSuccessHandler.class);

    private final FederatedUserService federatedUserService;
    private final JwtTokenService jwtTokenService;
    private final HttpCookieOAuth2AuthorizationRequestRepository authRequestRepository;
    private final boolean cookieSecure;

    public FederatedOAuthSuccessHandler(
            FederatedUserService federatedUserService,
            JwtTokenService jwtTokenService,
            HttpCookieOAuth2AuthorizationRequestRepository authRequestRepository,
            boolean cookieSecure) {
        this.federatedUserService = federatedUserService;
        this.jwtTokenService = jwtTokenService;
        this.authRequestRepository = authRequestRepository;
        this.cookieSecure = cookieSecure;
    }

    @Override
    public void onAuthenticationSuccess(
            HttpServletRequest request, HttpServletResponse response, Authentication authentication)
            throws IOException {
        String nextRoute = authRequestRepository.consumeNextRoute(request, response);
        if (!(authentication instanceof OAuth2AuthenticationToken oauthToken)) {
            log.warn("Callback OAuth2 sem OAuth2AuthenticationToken esperado");
            response.sendRedirect("/#login?error=oauth_failed");
            return;
        }
        String registrationId =
                oauthToken.getAuthorizedClientRegistrationId() == null
                        ? ""
                        : oauthToken.getAuthorizedClientRegistrationId().toUpperCase(Locale.ROOT);
        OAuth2User principal = oauthToken.getPrincipal();
        String providerSubject = extractProviderSubject(registrationId, principal);
        String email = extractEmail(registrationId, principal);
        String displayName = extractDisplayName(registrationId, principal);

        try {
            FederatedUser user =
                    federatedUserService.provisionOrUpdate(
                            registrationId, providerSubject, email, displayName);
            List<String> roles = federatedUserService.parseRoles(user.getRolesCsv());
            JwtTokenService.MintedToken minted = jwtTokenService.mintSessionToken(user, roles);
            response.addHeader(
                    HttpHeaders.SET_COOKIE,
                    AuthCookieSupport.buildSessionCookie(
                                    minted.token(), minted.maxAge(), cookieSecure)
                            .toString());
            log.info(
                    "Login federado concluido provider={} sub={} department={}",
                    user.getProvider(),
                    user.getAppSubject(),
                    user.getDepartmentId());
            response.sendRedirect(safeRedirectTarget(nextRoute, roles));
        } catch (FederatedAccountDisabledException ex) {
            log.warn("Conta federada desativada provider={}", registrationId);
            response.addHeader(
                    HttpHeaders.SET_COOKIE,
                    AuthCookieSupport.clearSessionCookie(cookieSecure).toString());
            response.sendRedirect("/#login?error=account_disabled");
        } catch (AccessDeniedException ex) {
            log.warn("Login federado recusado provider={}: {}", registrationId, ex.getMessage());
            response.addHeader(
                    HttpHeaders.SET_COOKIE,
                    AuthCookieSupport.clearSessionCookie(cookieSecure).toString());
            response.sendRedirect("/#login?error=oauth_failed");
        }
    }

    private static final java.util.Set<String> PRIVILEGED_ROLES =
            java.util.Set.of(
                    JwtClaimExtractor.ROLE_IT_COORDINATOR,
                    JwtClaimExtractor.ROLE_IT_MANAGER,
                    JwtClaimExtractor.ROLE_IT_DIRECTOR,
                    JwtClaimExtractor.ROLE_ADMIN,
                    JwtClaimExtractor.ROLE_OPS);

    private String safeRedirectTarget(String nextRoute, List<String> roles) {
        boolean privileged = roles != null && roles.stream().anyMatch(PRIVILEGED_ROLES::contains);
        if (!privileged) {
            return "orders".equals(nextRoute) ? "/#orders" : "/#assistant";
        }
        return switch (nextRoute) {
            case "orders" -> "/#orders";
            case "approvals" -> "/#approvals";
            case "resources" -> "/#resources";
            case "suppliers" -> "/#suppliers";
            case "audit" -> "/#audit";
            default -> "/#assistant";
        };
    }

    private String extractProviderSubject(String provider, OAuth2User principal) {
        if ("GOOGLE".equals(provider)) {
            String sub = stringAttr(principal, "sub");
            if (sub != null) {
                return sub;
            }
        }
        Object rawId = principal.getAttribute("id");
        if (rawId != null) {
            return String.valueOf(rawId).trim();
        }
        return principal.getName();
    }

    private String extractEmail(String provider, OAuth2User principal) {
        String email = stringAttr(principal, "email");
        if ("GOOGLE".equals(provider)) {
            if (email != null && Boolean.TRUE.equals(principal.getAttribute("email_verified"))) {
                return email;
            }
            return null;
        }
        if (email != null) {
            return email;
        }
        if ("GITHUB".equals(provider)) {
            String login = stringAttr(principal, "login");
            if (login != null) {
                return login.toLowerCase(Locale.ROOT) + "@users.noreply.github.com";
            }
        }
        return null;
    }

    private String extractDisplayName(String provider, OAuth2User principal) {
        String name = stringAttr(principal, "name");
        if (name != null) {
            return name;
        }
        if ("GITHUB".equals(provider)) {
            String login = stringAttr(principal, "login");
            if (login != null) {
                return login;
            }
        }
        return null;
    }

    private String stringAttr(OAuth2User principal, String key) {
        Object value = principal.getAttribute(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }
}
