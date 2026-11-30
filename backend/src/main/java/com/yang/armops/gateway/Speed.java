package com.yang.armops.gateway;

/** Speed of the simple (step-list) missions: low = 0.1 scaling, high = 0.3. */
public enum Speed {
    LOW,
    HIGH;

    public String wireValue() {
        return name().toLowerCase();
    }
}
