package com.yang.armops.models;

/** The uploaded package or URDF cannot be used. Mapped to HTTP 400 with the reason. */
public class InvalidModelException extends IllegalArgumentException {
    public InvalidModelException(String message) {
        super(message);
    }
}
