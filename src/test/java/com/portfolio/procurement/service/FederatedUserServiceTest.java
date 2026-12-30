package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.model.FederatedUser;
import com.portfolio.procurement.repository.FederatedUserRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class FederatedUserServiceTest {

    private FederatedUserRepository repository;
    private FederatedUserService service;

    @BeforeEach
    void setUp() {
        repository = mock(FederatedUserRepository.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
        service = new FederatedUserService(repository, txManager);
    }

    @Test
    void provisionsNewUserWithNamespacedSubjectAndDefaultRole() {
        when(repository.findByProviderAndProviderSubject("GITHUB", "12345"))
                .thenReturn(Optional.empty());
        when(repository.existsByAppSubject("gh.12345")).thenReturn(false);
        when(repository.saveAndFlush(any(FederatedUser.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        FederatedUser user =
                service.provisionOrUpdate("github", "12345", "Alice@Corp.com", "Alice Dev");

        assertThat(user.getProvider()).isEqualTo("GITHUB");
        assertThat(user.getProviderSubject()).isEqualTo("12345");
        assertThat(user.getAppSubject()).isEqualTo("gh.12345");
        assertThat(user.getDepartmentId()).isEqualTo("TI");
        assertThat(user.getRolesCsv()).isEqualTo("ROLE_EMPLOYEE");
        assertThat(user.isActive()).isTrue();
    }

    @Test
    void disambiguatesCollidingAppSubjectAndRetriesOnUniqueConflict() {
        FederatedUser persisted =
                new FederatedUser(
                        "GOOGLE",
                        "sub-99",
                        "alice@corp.com",
                        "Alice Google",
                        "gg.sub-99",
                        "TI",
                        "ROLE_EMPLOYEE",
                        Instant.now());
        AtomicInteger calls = new AtomicInteger();
        when(repository.findByProviderAndProviderSubject("GOOGLE", "sub-99"))
                .thenAnswer(inv -> calls.get() == 0 ? Optional.empty() : Optional.of(persisted));
        when(repository.existsByAppSubject("gg.sub-99")).thenReturn(false);
        when(repository.saveAndFlush(any(FederatedUser.class)))
                .thenAnswer(
                        inv -> {
                            if (calls.getAndIncrement() == 0) {
                                throw new DataIntegrityViolationException("duplicate key");
                            }
                            return inv.getArgument(0);
                        });

        FederatedUser user =
                service.provisionOrUpdate("GOOGLE", "sub-99", "alice@corp.com", "Alice Google");

        assertThat(user.getAppSubject()).isEqualTo("gg.sub-99");
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void rejectsDisabledExistingUserWithDedicatedException() {
        FederatedUser existing =
                new FederatedUser(
                        "GITHUB",
                        "555",
                        "bob@corp.com",
                        "Bob",
                        "gh.555",
                        "TI",
                        "ROLE_EMPLOYEE",
                        Instant.now());
        ReflectionTestUtils.setField(existing, "active", false);
        when(repository.findByProviderAndProviderSubject("GITHUB", "555"))
                .thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.provisionOrUpdate("GITHUB", "555", "bob@corp.com", "Bob"))
                .isInstanceOf(FederatedAccountDisabledException.class);
    }

    @Test
    void rejectsUnsupportedProviderOversizedSubjectAndParsesRoles() {
        assertThatThrownBy(() -> service.provisionOrUpdate("FACEBOOK", "1", null, "User"))
                .isInstanceOf(AccessDeniedException.class);

        String tooLong = "x".repeat(161);
        assertThatThrownBy(() -> service.provisionOrUpdate("GITHUB", tooLong, null, "User"))
                .isInstanceOf(AccessDeniedException.class);

        List<String> parsed = service.parseRoles("it_manager, ROLE_ADMIN  ");
        assertThat(parsed).containsExactly("ROLE_IT_MANAGER", "ROLE_ADMIN");
        assertThat(service.parseRoles(" ")).containsExactly("ROLE_EMPLOYEE");
    }
}
