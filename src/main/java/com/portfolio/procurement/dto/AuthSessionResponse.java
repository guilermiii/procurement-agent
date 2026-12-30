package com.portfolio.procurement.dto;

import java.time.Instant;
import java.util.List;

public record AuthSessionResponse(
        boolean authenticated,
        String sub,
        String displayName,
        String email,
        String provider,
        String departmentId,
        List<String> roles,
        String primaryRole,
        Instant expiresAt) {}
