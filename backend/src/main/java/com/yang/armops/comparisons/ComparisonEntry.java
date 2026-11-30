package com.yang.armops.comparisons;

/**
 * Result of one arm.
 *
 * @param status      PENDING, LOADING, RUNNING, SUCCEEDED, FAILED, CANCELED
 * @param failedBlock program block the arm failed on (for highlighting)
 * @param moves       motions done
 * @param seconds     run duration (without loading)
 */
public record ComparisonEntry(Long modelId, String modelName, Long robotId, Long runId, String status,
                             String message, String failedBlock, Integer moves, Double seconds) {

    static ComparisonEntry pending(Long modelId, String modelName) {
        return new ComparisonEntry(modelId, modelName, null, null, "PENDING", null, null, null, null);
    }

    ComparisonEntry with(String newStatus, String newMessage) {
        return new ComparisonEntry(modelId, modelName, robotId, runId, newStatus, newMessage, failedBlock, moves, seconds);
    }

    boolean finished() {
        return switch (status) {
            case "SUCCEEDED", "FAILED", "CANCELED" -> true;
            default -> false;
        };
    }
}
