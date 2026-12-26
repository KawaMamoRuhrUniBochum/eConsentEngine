package org.example.app.domain;

import java.time.Instant;

/**
 * An administrator confirmed that a template with leftover placeholders (text in brackets, "falls zutreffend", red marking ...)
 * may be used anyway. Kept with the form version or the withdrawal template, and written to the audit log.
 */
public record PlaceholderConfirmation(String reason, String by, Instant at, int count) { }
