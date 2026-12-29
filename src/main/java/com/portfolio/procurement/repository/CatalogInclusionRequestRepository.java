package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.CatalogInclusionRequest;
import com.portfolio.procurement.model.CatalogInclusionStatus;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CatalogInclusionRequestRepository
        extends JpaRepository<CatalogInclusionRequest, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM CatalogInclusionRequest r WHERE r.id = :id")
    Optional<CatalogInclusionRequest> findByIdForUpdate(@Param("id") Long id);

    List<CatalogInclusionRequest> findAllByOrderByCreatedAtDescIdDesc();

    List<CatalogInclusionRequest> findByStatusOrderByCreatedAtDescIdDesc(
            CatalogInclusionStatus status);

    List<CatalogInclusionRequest> findByRequesterSubIgnoreCaseOrderByCreatedAtDescIdDesc(
            String requesterSub);

    List<CatalogInclusionRequest> findByRequesterSubIgnoreCaseAndStatusOrderByCreatedAtDescIdDesc(
            String requesterSub, CatalogInclusionStatus status);
}
