package org.example.app.store;

import org.example.app.domain.ConsentPdf;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryPdfStore implements PdfStore {
    private final Map<String, ConsentPdf> byConsent = new ConcurrentHashMap<>();

    @Override
    public ConsentPdf saveIfAbsent(ConsentPdf pdf) {
        ConsentPdf existing = byConsent.putIfAbsent(pdf.getConsentId(), pdf);
        return existing != null ? existing : pdf;
    }

    @Override
    public Optional<ConsentPdf> findByConsent(String consentId) { return Optional.ofNullable(byConsent.get(consentId)); }

    @Override
    public Optional<ConsentPdf> findBySha256(String sha256) {
        return byConsent.values().stream().filter(p -> p.getSha256().equalsIgnoreCase(sha256)).findFirst();
    }
}
