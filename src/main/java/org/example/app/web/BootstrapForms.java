package org.example.app.web;

import org.example.app.service.FormVersionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Registers the bundled templates as ACTIVE form versions at start-up, because the store is in memory and
 * the upload endpoint does not exist yet (step 3). Switch off with econsent.bootstrap.enabled=false.
 */
@Component
public class BootstrapForms implements ApplicationRunner {

    private static final Logger logger = LoggerFactory.getLogger(BootstrapForms.class);

    private static final String PROFILE = "MII_PR_Consent_Einwilligung.json";

    private final FormVersionService formVersions;
    private final boolean enabled;

    public BootstrapForms(FormVersionService formVersions, @Value("${econsent.bootstrap.enabled:true}") boolean enabled) {
        this.formVersions = formVersions;
        this.enabled = enabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) return;
        register("MII;Patienteneinwilligung MII mit Erweiterungsmodul PROM;1.7.b",
                "2025-01-21 MII BC 1.7.2 mit Erweiterungsmodul PROM.json");
        register("MII;Patienteneinwilligung MII;1.6.d", "2023-05-12-MII-BroadConsent-1.6.d.json");
    }

    private void register(String templateKey, String templateResource) {
        var v = formVersions.register(templateKey, templateResource, PROFILE);
        logger.info("Form version {} registered: {} with profile {}", v.getId(), templateKey, PROFILE);
    }
}
