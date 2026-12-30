package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.FederatedUser;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FederatedUserRepository extends JpaRepository<FederatedUser, Long> {

    Optional<FederatedUser> findByProviderAndProviderSubject(
            String provider, String providerSubject);

    Optional<FederatedUser> findByAppSubject(String appSubject);

    boolean existsByAppSubject(String appSubject);
}
