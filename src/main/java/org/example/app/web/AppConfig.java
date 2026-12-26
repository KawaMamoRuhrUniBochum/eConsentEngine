package org.example.app.web;

import org.example.app.delivery.*;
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
import org.example.app.service.WithdrawalTemplateService;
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
    FormVersionStore formVersionStore(Stores stores) { return stores.formVersions(); }

    @Bean
    SessionStore sessionStore(Stores stores) { return stores.sessions(); }

    @Bean
    ConsentStore consentStore(Stores stores) { return stores.consents(); }

    @Bean
    FormRuntime formRuntime() { return new PopulatorFormRuntime(); }

    @Bean
    FormVersionService formVersionService(FormVersionStore store, Clock clock) {
        return new FormVersionService(store, clock, uuids());
    }

    @Bean
    PolicyCatalogStore policyCatalogStore(Stores stores) { return stores.catalog(); }

    @Bean
    WithdrawalTemplateStore withdrawalTemplateStore(Stores stores) { return stores.withdrawalTemplates(); }

    @Bean
    WithdrawalTemplateService withdrawalTemplateService(WithdrawalTemplateStore store, FormVersionStore formVersions, Clock clock) {
        return new WithdrawalTemplateService(store, formVersions, clock);
    }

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
                                  @Value("${econsent.session-ttl-minutes:60}") long ttlMinutes,
                                  @Value("${econsent.signature.dynamics.enabled:false}") boolean dynamics,
                                  @Value("${econsent.signature.dynamics.max-points:20000}") int dynamicsMaxPoints,
                                  @Value("${econsent.signature.dynamics.notice:Zusätzlich zum Bild Ihrer Unterschrift werden Bewegungsdaten (Verlauf, Zeit und, falls das Gerät es liefert, Stiftdruck) gespeichert. Sie dienen dem Nachweis der Unterschrift.}") String dynamicsNotice,
                                  @Value("${econsent.signature.dynamics.source:auto}") String dynamicsSource,
                                  @Value("${econsent.signature.dynamics.capture.pressure:true}") boolean capPressure,
                                  @Value("${econsent.signature.dynamics.capture.tilt:true}") boolean capTilt,
                                  @Value("${econsent.signature.dynamics.capture.twist:true}") boolean capTwist,
                                  @Value("${econsent.signature.dynamics.capture.contact-size:true}") boolean capContact,
                                  @Value("${econsent.signature.dynamics.capture.device-info:true}") boolean capDevice,
                                  @Value("${econsent.signature.dynamics.capture.coalesced:true}") boolean capCoalesced) {
        SessionService service = new SessionService(formVersions, sessions, consents, runtime, new SubmissionMapper(clock), clock,
                uuids(), Duration.ofMinutes(ttlMinutes));
        service.setDynamicsPolicy(new org.example.consent.submission.SignatureDynamicsPolicy(dynamics, dynamicsMaxPoints, dynamicsNotice, dynamicsSource,
                new org.example.consent.submission.SignatureDynamicsPolicy.Capture(capPressure, capTilt, capTwist, capContact, capDevice, capCoalesced)));
        return service;
    }

    @Bean
    PdfStore pdfStore(Stores stores) { return stores.pdfs(); }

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

    // ---- delivery (Phase C): econsent.delivery.* ----

    @Bean
    DeliveryConfig deliveryConfig(@Value("${econsent.delivery.poll-seconds:10}") long poll,
                                  @Value("${econsent.delivery.max-attempts:8}") int maxAttempts,
                                  @Value("${econsent.delivery.backoff-seconds:30}") long backoff,
                                  @Value("${econsent.delivery.backoff-max-minutes:30}") long backoffMax) {
        return new DeliveryConfig(Duration.ofSeconds(poll), maxAttempts, Duration.ofSeconds(backoff), Duration.ofMinutes(backoffMax));
    }

    @Bean
    DeliveryStore deliveryStore(Stores stores) { return stores.delivery(); }

    /**
     * The target is chosen with econsent.delivery.target = none | fhir | gics. Wrong settings stop the start with a message
     * that names the property, so a typo cannot silently switch delivery off.
     */
    @Bean(initMethod = "start", destroyMethod = "stop")
    DeliveryService deliveryService(WithdrawalTemplateService withdrawalTemplates, DeliveryStore store, ConsentStore consents, SessionStore sessions, FormVersionStore formVersions,
                                    ConsentPdfService pdfs, DeliveryConfig config, Clock clock,
                                    @Value("${econsent.delivery.target:none}") String kind,
                                    @Value("${econsent.delivery.timeout-seconds:60}") long timeoutSeconds,
                                    @Value("${econsent.delivery.auth.type:none}") String authType,
                                    @Value("${econsent.delivery.auth.username:}") String username,
                                    @Value("${econsent.delivery.auth.password:}") String password,
                                    @Value("${econsent.delivery.auth.token:}") String token,
                                    @Value("${econsent.delivery.auth.token-url:}") String tokenUrl,
                                    @Value("${econsent.delivery.auth.client-id:}") String clientId,
                                    @Value("${econsent.delivery.auth.client-secret:}") String clientSecret,
                                    @Value("${econsent.delivery.auth.scope:}") String scope,
                                    @Value("${econsent.delivery.fhir.base-url:}") String fhirUrl,
                                    @Value("${econsent.delivery.fhir.send-pdf:true}") boolean sendPdf,
                                    @Value("${econsent.delivery.gics.base-url:}") String gicsUrl,
                                    @Value("${econsent.delivery.gics.service-path:/gics/gicsService}") String servicePath,
                                    @Value("${econsent.delivery.gics.signer-id-type:Pseudonym}") String signerIdType,
                                    @Value("${econsent.delivery.gics.signer-id-strip-prefix:Patient/}") String stripPrefix,
                                    @Value("${econsent.delivery.gics.signing-place:}") String signingPlace,
                                    @Value("${econsent.delivery.gics.template-type:CONSENT}") String templateType,
                                    @Value("${econsent.delivery.gics.quality-control-type:}") String qcType,
                                    @Value("${econsent.delivery.gics.quality-control-inspector:eConsent}") String qcInspector,
                                    @Value("${econsent.delivery.gics.text-module-state:ACCEPTED}") String textModuleState,
                                    @Value("${econsent.delivery.gics.unanswered-state:UNKNOWN}") String unansweredState,
                                    @Value("${econsent.delivery.gics.already-exists-pattern:" + GicsSoapTarget.Settings.DEFAULT_ALREADY_EXISTS + "}") String alreadyExists,
                                    @Value("${econsent.delivery.gics.physician-identifier:}") String physicianIdentifier,
                                    @Value("${econsent.delivery.gics.guardian-signature-types:guardian}") String guardianTypes,
                                    @Value("${econsent.delivery.gics.guardian-identifiers:}") String guardianIdentifiers,
                                    @Value("${econsent.delivery.gics.scan:guardian}") String scanMode,
                                    @Value("${econsent.delivery.gics.revocation.partial-template-file:}") String partialFile,
                                    @Value("${econsent.delivery.gics.revocation.full-template-file:}") String fullFile,
                                    @Value("${econsent.delivery.gics.revocation.invalidate:full}") String invalidate,
                                    @Value("${econsent.delivery.gics.revocation.invalidate-qc-type:invalidated}") String invalidateQcType) {
        DeliveryTarget target = null;
        String k = kind == null ? "none" : kind.trim().toLowerCase(java.util.Locale.ROOT);
        if (!k.equals("none")) {
            Duration timeout = Duration.ofSeconds(timeoutSeconds);
            java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder().connectTimeout(timeout).build();
            try {
                HttpAuth auth = HttpAuth.of(authType, username, password, token, tokenUrl, clientId, clientSecret, scope, http, clock, timeout);
                target = switch (k) {
                    case "fhir" -> new FhirServerTarget(fhirUrl, http, auth, timeout, sendPdf);
                    case "gics" -> new GicsSoapTarget(gicsUrl, http, auth, timeout,
                            new GicsSoapTarget.Settings(servicePath, signerIdType, stripPrefix, signingPlace, templateType, qcType, qcInspector,
                                    textModuleState.trim().toUpperCase(java.util.Locale.ROOT), unansweredState.trim().toUpperCase(java.util.Locale.ROOT), alreadyExists, physicianIdentifier == null ? "" : physicianIdentifier,
                                    guardianTypes == null ? "guardian" : guardianTypes, guardianIdentifiers == null ? "" : guardianIdentifiers, scanMode == null ? "guardian" : scanMode))
                            .withRevocationSource(gicsRevocation(withdrawalTemplates, partialFile, fullFile, invalidate, invalidateQcType));
                    default -> throw new IllegalArgumentException("econsent.delivery.target must be none, fhir or gics, got: " + kind);
                };
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("Delivery settings are wrong: " + e.getMessage(), e);
            }
        }
        return new DeliveryService(target, store, consents, sessions, formVersions, pdfs, config, clock);
    }

    /** The gICS withdrawal templates, read from their exchange format files; null when none is configured. */
    private static java.util.function.Supplier<GicsSoapTarget.Revocation> gicsRevocation(WithdrawalTemplateService uploaded, String partialFile,
                                                                                         String fullFile, String invalidate, String qcType) {
        WithdrawalTemplate filePartial;
        WithdrawalTemplate fileFull;
        try {
            filePartial = partialFile == null || partialFile.isBlank() ? null : WithdrawalTemplate.load(java.nio.file.Path.of(partialFile.trim()));
            fileFull = fullFile == null || fullFile.isBlank() ? null : WithdrawalTemplate.load(java.nio.file.Path.of(fullFile.trim()));
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("econsent.delivery.gics.revocation: a template file cannot be read: " + e.getMessage());
        }
        String mode = invalidate == null ? "full" : invalidate.trim().toLowerCase(java.util.Locale.ROOT);
        new GicsSoapTarget.Revocation(null, null, mode, qcType); // checks the two settings at start
        // an uploaded template wins over the file of the same kind
        return () -> {
            WithdrawalTemplate partial = uploaded.template("PARTIAL").orElse(filePartial);
            WithdrawalTemplate full = uploaded.template("FULL").orElse(fileFull);
            return partial == null && full == null ? null : new GicsSoapTarget.Revocation(partial, full, mode, qcType);
        };
    }

    private static Supplier<String> uuids() { return () -> UUID.randomUUID().toString(); }
}
