package com.portfolio.procurement.service;

import org.springframework.security.access.AccessDeniedException;

public class FederatedAccountDisabledException extends AccessDeniedException {

    public FederatedAccountDisabledException(String message) {
        super(message);
    }
}
