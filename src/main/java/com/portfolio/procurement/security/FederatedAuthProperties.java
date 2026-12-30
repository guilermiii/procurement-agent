package com.portfolio.procurement.security;

import java.time.Duration;

public record FederatedAuthProperties(
        boolean githubEnabled, boolean googleEnabled, boolean cookieSecure, Duration sessionTtl) {}
