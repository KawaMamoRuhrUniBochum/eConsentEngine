package org.example.app.service;

import org.example.app.domain.FormVersion;
import org.example.consent.form.FormDefinition;
import org.example.consent.populator.ConsentRequest;
import org.example.consent.submission.SessionContext;

/**
 * The engine as the application sees it. The real implementation wraps ConsentPopulator and the
 * validator; tests use a fake. Keeps the workflow code free of FHIR classes.
 */
public interface FormRuntime {

    /** The form for one session: the template text with the session's institution name filled in. */
    FormDefinition formFor(FormVersion version, SessionContext context);

    /**
     * Builds and validates the Consent.
     * Validation errors are reported in the result. Other problems are thrown.
     */
    AssembledConsent assemble(FormVersion version, ConsentRequest request);

    /** Frees what was built for a form version, e.g. after a rejected upload. */
    default void discard(String formVersionId) { }
}
