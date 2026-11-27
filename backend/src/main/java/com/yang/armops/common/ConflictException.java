package com.yang.armops.common;

/** The request clashes with the current state (robot busy, illegal transition...). Mapped to 409. */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}
