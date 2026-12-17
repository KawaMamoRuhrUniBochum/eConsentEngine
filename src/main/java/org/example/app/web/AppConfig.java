package org.example.app.web;

import org.example.app.service.ConsentService;
import org.example.app.service.FormRuntime;
import org.example.app.service.FormUploadService;
import org.example.app.service.FormVersionService;
import org.example.app.service.PopulatorFormRuntime;
import org.example.app.service.SessionService;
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
    FormUploadService formUploadService(FormVersionService formVersions, FormRuntime runtime, Clock clock) {
        return new FormUploadService(formVersions, runtime, clock);
    }

    @Bean
    SessionService sessionService(FormVersionStore formVersions, SessionStore sessions, ConsentStore consents,
                                  FormRuntime runtime, Clock clock,
                                  @Value("${econsent.session-ttl-minutes:60}") long ttlMinutes) {
        return new SessionService(formVersions, sessions, consents, runtime, new SubmissionMapper(clock), clock,
                uuids(), Duration.ofMinutes(ttlMinutes));
    }

    @Bean
    ConsentService consentService(ConsentStore consents, SessionStore sessions, FormVersionStore formVersions, Clock clock) {
        return new ConsentService(consents, sessions, formVersions, clock);
    }

    private static Supplier<String> uuids() { return () -> UUID.randomUUID().toString(); }
}
