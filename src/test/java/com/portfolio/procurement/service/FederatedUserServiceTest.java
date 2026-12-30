package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.model.FederatedUser;
import com.portfolio.procurement.repository.FederatedUserRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

@ExtendWith(MockitoExtension.class)
class FederatedUserServiceTest {

    @Mock private FederatedUserRepository repository;

    @InjectMocks private FederatedUserService service;

    @Test
    void provisionsNewUserWithDefaultDepartmentAndRole() {
        when(repository.findByProviderAndProviderSubject("GITHUB", "12345"))
                .thenReturn(Optional.empty());
        when(repository.existsByAppSubject("alice@corp.com".replace('@', '.'))).thenReturn(false);
        when(repository.save(any(FederatedUser.class))).thenAnswer(inv -> inv.getArgument(0));

        FederatedUser user =
                service.provisionOrUpdate("github", "12345", "Alice@Corp.com", "Alice Dev");

        assertThat(user.getProvider()).isEqualTo("GITHUB");
        assertThat(user.getProviderSubject()).isEqualTo("12345");
        assertThat(user.getAppSubject()).isEqualTo("alice.corp.com");
        assertThat(user.getDepartmentId()).isEqualTo("TI");
        assertThat(user.getRolesCsv()).isEqualTo("ROLE_EMPLOYEE");
        assertThat(user.isActive()).isTrue();
    }

    @Test
    void disambiguatesCollidingAppSubject() {
        when(repository.findByProviderAndProviderSubject("GOOGLE", "sub-99"))
                .thenReturn(Optional.empty());
        when(repository.existsByAppSubject("alice.corp.com")).thenReturn(true);
        when(repository.existsByAppSubject("alice.corp.com-google-sub-99")).thenReturn(false);
        when(repository.save(any(FederatedUser.class))).thenAnswer(inv -> inv.getArgument(0));

        FederatedUser user =
                service.provisionOrUpdate("GOOGLE", "sub-99", "alice@corp.com", "Alice Google");

        assertThat(user.getAppSubject()).isEqualTo("alice.corp.com-google-sub-99");
    }

    @Test
    void rejectsDisabledExistingUser() {
        FederatedUser existing =
                new FederatedUser(
                        "GITHUB",
                        "555",
                        "bob@corp.com",
                        "Bob",
                        "bob.corp.com",
                        "TI",
                        "ROLE_EMPLOYEE",
                        Instant.now());
        org.springframework.test.util.ReflectionTestUtils.setField(existing, "active", false);
        when(repository.findByProviderAndProviderSubject("GITHUB", "555"))
                .thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.provisionOrUpdate("GITHUB", "555", "bob@corp.com", "Bob"))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void rejectsUnsupportedProviderAndParsesRoles() {
        assertThatThrownBy(() -> service.provisionOrUpdate("FACEBOOK", "1", null, "User"))
                .isInstanceOf(AccessDeniedException.class);

        List<String> parsed = service.parseRoles("it_manager, ROLE_ADMIN  ");
        assertThat(parsed).containsExactly("ROLE_IT_MANAGER", "ROLE_ADMIN");
        assertThat(service.parseRoles(" ")).containsExactly("ROLE_EMPLOYEE");
    }
}
