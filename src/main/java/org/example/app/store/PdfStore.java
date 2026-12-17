package org.example.app.store;

import org.example.app.domain.ConsentPdf;

import java.util.Optional;

/** Keeps the PDFs. Write once: a consent has one PDF and it is never replaced. */
public interface PdfStore {
    /** Stores the PDF unless the consent has one. Returns the one that is stored. */
    ConsentPdf saveIfAbsent(ConsentPdf pdf);

    Optional<ConsentPdf> findByConsent(String consentId);

    Optional<ConsentPdf> findBySha256(String sha256);
}
