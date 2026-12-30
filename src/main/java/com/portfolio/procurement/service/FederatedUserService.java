package com.portfolio.procurement.service;

import com.portfolio.procurement.model.FederatedUser;
import com.portfolio.procurement.repository.FederatedUserRepository;
import com.portfolio.procurement.rules.BusinessRule;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@BusinessRule(
        id = "RN-00",
        title = "Provisionamento deterministico de usuarios federados (GitHub/Google)",
        phase = "SECURITY",
        summary =
                "Provisiona usuarios autenticados via GitHub/Google em federated_users com department_id=TI e ROLE_EMPLOYEE por padrao.")
public class FederatedUserService {

    public static final String DEFAULT_DEPARTMENT = "TI";
    public static final String DEFAULT_ROLES_CSV = "ROLE_EMPLOYEE";
    private static final int MAX_APP_SUBJECT_LEN = 120;
    private static final int MAX_DISPLAY_NAME_LEN = 200;
    private static final int MAX_EMAIL_LEN = 255;
    private static final Pattern INVALID_SUB_CHARS = Pattern.compile("[^a-z0-9._-]");
    private static final Pattern ROLE_SPLIT_RE = Pattern.compile("[\\s,]+");

    private final FederatedUserRepository repository;

    public FederatedUserService(FederatedUserRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public FederatedUser provisionOrUpdate(
            String rawProvider, String rawProviderSubject, String rawEmail, String rawDisplayName) {
        String provider = normalizeProvider(rawProvider);
        if (rawProviderSubject == null || rawProviderSubject.isBlank()) {
            throw new AccessDeniedException("Identificador do provedor OAuth2 ausente");
        }
        String providerSubject = rawProviderSubject.trim();
        String email = trimToNull(rawEmail, MAX_EMAIL_LEN);
        String displayName = resolveDisplayName(provider, email, providerSubject, rawDisplayName);
        Instant now = Instant.now();

        Optional<FederatedUser> existing =
                repository.findByProviderAndProviderSubject(provider, providerSubject);
        if (existing.isPresent()) {
            FederatedUser user = existing.get();
            if (!user.isActive()) {
                throw new AccessDeniedException("Conta federada desativada");
            }
            user.recordLogin(email, displayName, now);
            return repository.save(user);
        }

        String appSubject = allocateUniqueAppSubject(provider, providerSubject, email);
        FederatedUser created =
                new FederatedUser(
                        provider,
                        providerSubject,
                        email,
                        displayName,
                        appSubject,
                        DEFAULT_DEPARTMENT,
                        DEFAULT_ROLES_CSV,
                        now);
        return repository.save(created);
    }

    @Transactional(readOnly = true)
    public Optional<FederatedUser> findByAppSubject(String appSubject) {
        if (appSubject == null || appSubject.isBlank()) {
            return Optional.empty();
        }
        return repository.findByAppSubject(appSubject.trim());
    }

    public List<String> parseRoles(String rolesCsv) {
        if (rolesCsv == null || rolesCsv.isBlank()) {
            return List.of(DEFAULT_ROLES_CSV);
        }
        Set<String> roles = new LinkedHashSet<>();
        for (String token : ROLE_SPLIT_RE.split(rolesCsv)) {
            String clean = token.trim().toUpperCase(Locale.ROOT);
            if (clean.isEmpty()) {
                continue;
            }
            if (!clean.startsWith("ROLE_")) {
                clean = "ROLE_" + clean;
            }
            roles.add(clean);
        }
        return roles.isEmpty() ? List.of(DEFAULT_ROLES_CSV) : new ArrayList<>(roles);
    }

    private String normalizeProvider(String rawProvider) {
        String clean = rawProvider == null ? "" : rawProvider.trim().toUpperCase(Locale.ROOT);
        if (!"GITHUB".equals(clean) && !"GOOGLE".equals(clean)) {
            throw new AccessDeniedException("Provedor OAuth2 nao suportado");
        }
        return clean;
    }

    private String resolveDisplayName(
            String provider, String email, String providerSubject, String rawDisplayName) {
        String candidate = trimToNull(rawDisplayName, MAX_DISPLAY_NAME_LEN);
        if (candidate != null) {
            return candidate;
        }
        if (email != null) {
            return trimToNull(email, MAX_DISPLAY_NAME_LEN);
        }
        return provider.toLowerCase(Locale.ROOT) + ":" + providerSubject;
    }

    private String allocateUniqueAppSubject(String provider, String providerSubject, String email) {
        String base;
        if (email != null && !email.isBlank()) {
            base = sanitizeSubject(email);
        } else {
            base = sanitizeSubject(provider.toLowerCase(Locale.ROOT) + "." + providerSubject);
        }
        if (base.isBlank()) {
            base = provider.toLowerCase(Locale.ROOT) + "." + sanitizeSubject(providerSubject);
        }
        if (base.length() > MAX_APP_SUBJECT_LEN) {
            base = base.substring(0, MAX_APP_SUBJECT_LEN);
        }
        if (!repository.existsByAppSubject(base)) {
            return base;
        }
        String suffix =
                "-" + sanitizeSubject(provider.toLowerCase(Locale.ROOT) + "-" + providerSubject);
        int maxBaseLen = Math.max(1, MAX_APP_SUBJECT_LEN - suffix.length());
        String withProvider =
                (base.length() > maxBaseLen ? base.substring(0, maxBaseLen) : base) + suffix;
        if (!repository.existsByAppSubject(withProvider)) {
            return withProvider;
        }
        for (int i = 2; i < 1000; i++) {
            String altSuffix = "-" + i;
            int cut = Math.max(1, MAX_APP_SUBJECT_LEN - altSuffix.length());
            String candidate =
                    (withProvider.length() > cut ? withProvider.substring(0, cut) : withProvider)
                            + altSuffix;
            if (!repository.existsByAppSubject(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Nao foi possivel alocar app_subject unico");
    }

    private String sanitizeSubject(String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT).replace('@', '.');
        return INVALID_SUB_CHARS.matcher(lower).replaceAll("-");
    }

    private String trimToNull(String raw, int maxLen) {
        if (raw == null) {
            return null;
        }
        String clean = raw.trim();
        if (clean.isEmpty()) {
            return null;
        }
        return clean.length() > maxLen ? clean.substring(0, maxLen) : clean;
    }
}
