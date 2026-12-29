package com.portfolio.procurement.agent;

@FunctionalInterface
public interface AgentStepListener {

    AgentStepListener NOOP = (step, label, status) -> {};

    void onStep(String step, String label, String status);
}
