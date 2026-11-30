package com.yang.armops.programs;

/** A problem in a program, tied to the block that caused it (null if none). */
public class ProgramException extends RuntimeException {
    private final String blockId;

    public ProgramException(String blockId, String message) {
        super(message);
        this.blockId = blockId;
    }

    public String blockId() {
        return blockId;
    }
}
