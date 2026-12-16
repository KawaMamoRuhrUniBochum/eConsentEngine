package org.example.app.service;

/** One reason why an upload was not accepted. The stage says which check found it. */
public record CheckProblem(String stage, String message) {
    @Override public String toString() { return stage + ": " + message; }
}
