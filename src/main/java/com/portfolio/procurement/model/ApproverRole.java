package com.portfolio.procurement.model;

public enum ApproverRole {
    IT_COORDINATOR(1),
    IT_MANAGER(2),
    IT_DIRECTOR(3);

    private final int level;

    ApproverRole(int level) {
        this.level = level;
    }

    public int level() {
        return level;
    }

    public boolean canDecide(ApproverRole required) {
        return required != null && this.level >= required.level;
    }
}
