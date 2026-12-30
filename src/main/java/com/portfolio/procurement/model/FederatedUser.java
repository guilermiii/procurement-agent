package com.portfolio.procurement.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "federated_users")
public class FederatedUser {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 32)
    private String provider;

    @Column(name = "provider_subject", nullable = false, length = 160)
    private String providerSubject;

    @Column(length = 255)
    private String email;

    @Column(name = "display_name", nullable = false, length = 200)
    private String displayName;

    @Column(name = "app_subject", nullable = false, length = 120)
    private String appSubject;

    @Column(name = "department_id", nullable = false, length = 64)
    private String departmentId;

    @Column(name = "roles_csv", nullable = false, length = 255)
    private String rolesCsv;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "last_login_at", nullable = false)
    private Instant lastLoginAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected FederatedUser() {}

    public FederatedUser(
            String provider,
            String providerSubject,
            String email,
            String displayName,
            String appSubject,
            String departmentId,
            String rolesCsv,
            Instant now) {
        this.provider = provider;
        this.providerSubject = providerSubject;
        this.email = email;
        this.displayName = displayName;
        this.appSubject = appSubject;
        this.departmentId = departmentId;
        this.rolesCsv = rolesCsv;
        this.active = true;
        this.createdAt = now;
        this.lastLoginAt = now;
        this.updatedAt = now;
    }

    public void recordLogin(String newEmail, String newDisplayName, Instant now) {
        if (newEmail != null && !newEmail.isBlank()) {
            this.email = newEmail;
        }
        if (newDisplayName != null && !newDisplayName.isBlank()) {
            this.displayName = newDisplayName;
        }
        this.lastLoginAt = now;
        this.updatedAt = now;
    }

    public Long getId() {
        return id;
    }

    public String getProvider() {
        return provider;
    }

    public String getProviderSubject() {
        return providerSubject;
    }

    public String getEmail() {
        return email;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getAppSubject() {
        return appSubject;
    }

    public String getDepartmentId() {
        return departmentId;
    }

    public String getRolesCsv() {
        return rolesCsv;
    }

    public boolean isActive() {
        return active;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastLoginAt() {
        return lastLoginAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
