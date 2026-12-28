package com.portfolio.procurement.service;

public class ConflictException extends RuntimeException {

    private final String ruleTriggered;

    public ConflictException(String message) {
        this(message, null);
    }

    public ConflictException(String message, String ruleTriggered) {
        super(message);
        this.ruleTriggered = ruleTriggered;
    }

    public String getRuleTriggered() {
        return ruleTriggered;
    }
}
