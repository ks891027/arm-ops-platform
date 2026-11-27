package com.yang.armops.gateway;

/** web_console / mission_node speed: low = 0.1 scaling, high = 0.3. */
public enum Speed {
    LOW,
    HIGH;

    public String wireValue() {
        return name().toLowerCase();
    }
}
