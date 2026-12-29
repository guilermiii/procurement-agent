package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.CatalogInclusionRequest;
import com.portfolio.procurement.model.CatalogInclusionStatus;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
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

    List<CatalogInclusionRequest> findAllByOrderByCreatedAtDescIdDesc(Pageable pageable);

    List<CatalogInclusionRequest> findByStatusOrderByCreatedAtDescIdDesc(
            CatalogInclusionStatus status);

    List<CatalogInclusionRequest> findByStatusOrderByCreatedAtDescIdDesc(
            CatalogInclusionStatus status, Pageable pageable);

    List<CatalogInclusionRequest> findByRequesterSubIgnoreCaseOrderByCreatedAtDescIdDesc(
            String requesterSub);

    List<CatalogInclusionRequest> findByRequesterSubIgnoreCaseOrderByCreatedAtDescIdDesc(
            String requesterSub, Pageable pageable);

    List<CatalogInclusionRequest> findByRequesterSubIgnoreCaseAndStatusOrderByCreatedAtDescIdDesc(
            String requesterSub, CatalogInclusionStatus status);

    List<CatalogInclusionRequest> findByRequesterSubIgnoreCaseAndStatusOrderByCreatedAtDescIdDesc(
            String requesterSub, CatalogInclusionStatus status, Pageable pageable);

    @Query(
            "SELECT COUNT(r) > 0 FROM CatalogInclusionRequest r "
                    + "WHERE LOWER(TRIM(r.itemName)) = LOWER(TRIM(:itemName)) "
                    + "AND r.status = com.portfolio.procurement.model.CatalogInclusionStatus.PENDING_TRIAGE")
    boolean existsPendingTriageByNormalizedItemName(@Param("itemName") String itemName);
}
