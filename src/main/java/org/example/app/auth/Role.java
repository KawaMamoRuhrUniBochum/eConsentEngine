package org.example.app.auth;

/**
 * What a person may do. A user can have several roles (one person can be staff and doctor).
 * ADMIN: forms, validity, delivery, users, audit log. STAFF: starts and cancels sessions, sees consents and PDFs.
 * DOCTOR: sees consents and PDFs, countersigns. AUDITOR: read only (consents, PDFs, audit log).
 */
public enum Role { ADMIN, STAFF, DOCTOR, AUDITOR }
