package org.example.app.web;

import org.example.app.pdf.ConsentPdfRenderer;
import org.example.app.pdf.pdfbox.PdfBoxConsentRenderer;
import org.example.app.pdf.seal.DssPdfSealer;
import org.example.app.pdf.seal.NoPdfSealer;
import org.example.app.pdf.seal.PdfSealer;
import org.example.app.service.ConsentPdfService;
import org.example.app.service.ConsentService;
import org.example.app.service.FormRuntime;
import org.example.app.service.FormUploadService;
import org.example.app.service.FormVersionService;
import org.example.app.service.PopulatorFormRuntime;
import org.example.app.service.SessionService;
import org.example.app.service.PolicyCatalogService;
import org.example.consent.populator.PolicyPeriodLoader;
import org.example.app.store.*;
import org.example.consent.submission.SubmissionMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

/** Wires the engine, the in-memory stores and the services. Swap the stores here when a database is added. */
@Configuration
public class AppConfig {

    @Bean
    Clock clock() { return Clock.systemUTC(); }

    @Bean
    FormVersionStore formVersionStore() { return new InMemoryFormVersionStore(); }

    @Bean
    SessionStore sessionStore() { return new InMemorySessionStore(); }

    @Bean
    ConsentStore consentStore() { return new InMemoryConsentStore(); }

    @Bean
    FormRuntime formRuntime() { return new PopulatorFormRuntime(); }

    @Bean
    FormVersionService formVersionService(FormVersionStore store, Clock clock) {
        return new FormVersionService(store, clock, uuids());
    }

    @Bean
    PolicyCatalogStore policyCatalogStore() { return new InMemoryPolicyCatalogStore(); }

    /** The catalog starts with the bundled policy-validity-rules.json. From then on the admin maintains it. */
    @Bean
    PolicyCatalogService policyCatalogService(PolicyCatalogStore store, Clock clock,
                                              @Value("${econsent.catalog.seed-defaults:true}") boolean seed) {
        PolicyCatalogService s = new PolicyCatalogService(store, clock);
        if (seed) s.seedIfEmpty(PolicyPeriodLoader.loadDefault());
        return s;
    }

    @Bean
    FormUploadService formUploadService(FormVersionService formVersions, FormRuntime runtime, Clock clock,
                                        PolicyCatalogService catalog) {
        return new FormUploadService(formVersions, runtime, clock, catalog);
    }

    @Bean
    SessionService sessionService(FormVersionStore formVersions, SessionStore sessions, ConsentStore consents,
                                  FormRuntime runtime, Clock clock,
                                  @Value("${econsent.session-ttl-minutes:60}") long ttlMinutes) {
        return new SessionService(formVersions, sessions, consents, runtime, new SubmissionMapper(clock), clock,
                uuids(), Duration.ofMinutes(ttlMinutes));
    }

    @Bean
    PdfStore pdfStore() { return new InMemoryPdfStore(); }

    @Bean
    ConsentPdfRenderer consentPdfRenderer() { return new PdfBoxConsentRenderer(); }

    /** Seals with the institution's certificate when `econsent.seal.keystore` is set, otherwise leaves the PDF unsealed. */
    @Bean
    PdfSealer pdfSealer(@Value("${econsent.seal.keystore:}") String keystore,
                        @Value("${econsent.seal.password:}") String password,
                        @Value("${econsent.seal.alias:}") String alias,
                        @Value("${econsent.seal.tsa-url:}") String tsaUrl) {
        if (keystore.isBlank()) return new NoPdfSealer();
        java.io.File file = new java.io.File(keystore);
        if (!file.isFile()) throw new IllegalStateException("econsent.seal.keystore does not exist: " + keystore);
        return new DssPdfSealer(file, password.toCharArray(), alias, tsaUrl);
    }

    @Bean
    ConsentPdfService consentPdfService(ConsentStore consents, SessionStore sessions, FormVersionStore formVersions,
                                        FormRuntime runtime, PdfStore pdfs, ConsentPdfRenderer renderer, PdfSealer sealer, Clock clock) {
        return new ConsentPdfService(consents, sessions, formVersions, runtime, pdfs, renderer, sealer, clock);
    }

    @Bean
    ConsentService consentService(ConsentStore consents, SessionStore sessions, FormVersionStore formVersions, Clock clock,
                                  ConsentPdfService pdfs) {
        return new ConsentService(consents, sessions, formVersions, clock, pdfs);
    }

    private static Supplier<String> uuids() { return () -> UUID.randomUUID().toString(); }
}
