package org.example.app.web;

import org.example.app.service.FormCheckFailedException;
import org.example.app.service.FormUploadService;
import org.example.app.service.FormVersionService;
import org.example.app.service.UploadResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;

/**
 * Development convenience: uploads the bundled templates through the same checked path as the endpoint
 * (dry run included), because the in-memory store is empty after every start. A bundled file that fails the
 * check is logged and skipped, the application still starts.
 * Only when the storage holds no form version at all, so a restart with PostgreSQL does not register them again.
 * Switch off with econsent.bootstrap.enabled=false.
 */
@Component
public class BootstrapForms implements ApplicationRunner {
    private static final Logger logger = LoggerFactory.getLogger(BootstrapForms.class);
    private static final String PROFILE = "MII_PR_Consent_Einwilligung.json";

    private final FormUploadService uploads;
    /** The bundled MII templates are registered as published; the bracket texts in them are part of the official wording. */
    static final String BUNDLED_REASON = "Bundled MII template as published; hospital-specific text must be adapted in gICS before real use";
    private final FormVersionService versions;
    private final boolean enabled;

    public BootstrapForms(FormUploadService uploads, FormVersionService versions, @Value("${econsent.bootstrap.enabled:true}") boolean enabled) {
        this.uploads = uploads;
        this.versions = versions;
        this.enabled = enabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) return;
        if (!versions.listAll().isEmpty()) {
            logger.info("Bundled templates not registered: the storage already holds {} form version(s)", versions.listAll().size());
            return;
        }
        register("2025-01-21 MII BC 1.7.2 mit Erweiterungsmodul PROM.json");
        register("2023-05-12-MII-BroadConsent-1.6.d.json");
    }

    private void register(String templateResource) {
        try {
            UploadResult r = uploads.upload(read(templateResource), read(PROFILE), null, BUNDLED_REASON, "system (bootstrap)");
            logger.info("Form version {} registered after dry run: {} with profile {}",
                    r.version().getId(), r.version().getTemplateKey(), PROFILE);
        } catch (FormCheckFailedException e) {
            logger.error("Bundled template {} did not pass the check and is NOT available: {}",
                    templateResource, e.getProblems());
        } catch (IOException | RuntimeException e) {
            logger.error("Bundled template {} could not be registered: {}", templateResource, e.toString());
        }
    }

    private static byte[] read(String resource) throws IOException {
        try (InputStream in = BootstrapForms.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) throw new IOException("Resource not found on classpath: " + resource);
            return in.readAllBytes();
        }
    }
}
