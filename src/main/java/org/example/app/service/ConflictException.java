package org.example.app.service;

/** The request is valid, but not possible in the current state (for example a second submission). */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) { super(message); }
}
