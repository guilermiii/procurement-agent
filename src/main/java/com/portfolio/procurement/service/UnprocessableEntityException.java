package com.portfolio.procurement.service;

public class UnprocessableEntityException extends RuntimeException {
    private final String ruleTriggered;

    public UnprocessableEntityException(String ruleTriggered, String message) {
        super(message);
        this.ruleTriggered = ruleTriggered;
    }

    public String getRuleTriggered() {
        return ruleTriggered;
    }
}
