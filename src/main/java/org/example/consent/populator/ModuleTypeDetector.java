package org.example.consent.populator;

import org.example.consent.model.ConsentModule;

/**
 * Centralized utility for detecting module types structurally.
 *
 * Single source of truth: in MII/gICS exchange templates, informational/intro blocks
 * (e.g., PATDAT_Intro, Geltungsdauer, Widerrufsrecht) carry no FHIR consent policies,
 * whereas every yes/no decision module has one or more entries in
 * {@code policiesAssignedConsentPolicy}.
 */
public final class ModuleTypeDetector {

    private ModuleTypeDetector() {
        // Utility class
    }

    /**
     * Returns {@code true} if the module is a read-only informational/intro block
     * (i.e., has no assigned FHIR consent policies).
     */
    public static boolean isIntroModule(ConsentModule module) {
        if (module == null) {
            return true;
        }
        return module.getPoliciesAssignedConsentPolicy() == null
                || module.getPoliciesAssignedConsentPolicy().isEmpty();
    }
}