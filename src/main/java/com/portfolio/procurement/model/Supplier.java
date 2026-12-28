package com.portfolio.procurement.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.OffsetDateTime;

@Entity
@Table(name = "suppliers")
public class Supplier {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 150)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SupplierStatus status;

    @Column(name = "infosec_certified", nullable = false)
    private boolean infosecCertified;

    @Column(name = "infosec_expires_at")
    private LocalDate infosecExpiresAt;

    @Column(name = "dpa_signed", nullable = false)
    private boolean dpaSigned;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    protected Supplier() {}

    public Supplier(String name, SupplierStatus status) {
        this(name, status, true, LocalDate.of(2028, 12, 31), true);
    }

    public Supplier(
            String name,
            SupplierStatus status,
            boolean infosecCertified,
            LocalDate infosecExpiresAt,
            boolean dpaSigned) {
        this.name = name;
        this.status = status;
        this.infosecCertified = infosecCertified;
        this.infosecExpiresAt = infosecExpiresAt;
        this.dpaSigned = dpaSigned;
        this.createdAt = OffsetDateTime.now();
    }

    public boolean isInfosecCertified() {
        return infosecCertified;
    }

    public LocalDate getInfosecExpiresAt() {
        return infosecExpiresAt;
    }

    public boolean isDpaSigned() {
        return dpaSigned;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public SupplierStatus getStatus() {
        return status;
    }

    public void setStatus(SupplierStatus status) {
        this.status = status;
    }

    public void updateCompliance(
            boolean infosecCertified, LocalDate infosecExpiresAt, boolean dpaSigned) {
        this.infosecCertified = infosecCertified;
        this.infosecExpiresAt = infosecExpiresAt;
        this.dpaSigned = dpaSigned;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
