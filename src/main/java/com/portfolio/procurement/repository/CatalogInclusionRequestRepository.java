package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.CatalogInclusionRequest;
import com.portfolio.procurement.model.CatalogInclusionStatus;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CatalogInclusionRequestRepository
        extends JpaRepository<CatalogInclusionRequest, Long> {

    List<CatalogInclusionRequest> findAllByOrderByCreatedAtDescIdDesc();

    List<CatalogInclusionRequest> findByStatusOrderByCreatedAtDescIdDesc(
            CatalogInclusionStatus status);

    List<CatalogInclusionRequest> findByRequesterSubIgnoreCaseOrderByCreatedAtDescIdDesc(
            String requesterSub);

    List<CatalogInclusionRequest> findByRequesterSubIgnoreCaseAndStatusOrderByCreatedAtDescIdDesc(
            String requesterSub, CatalogInclusionStatus status);
}
