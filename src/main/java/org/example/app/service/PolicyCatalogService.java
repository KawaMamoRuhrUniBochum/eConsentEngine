package org.example.app.service;

import org.example.app.domain.PolicyValidity;
import org.example.app.store.PolicyCatalogStore;
import org.example.consent.model.PolicyPeriod;
import org.example.consent.populator.PolicyPeriodRegistry;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The admin's catalog of validity periods per policy code. New drafts are pre-filled from it.
 * Changing the catalog never changes an existing form version or an existing consent.
 */
public class PolicyCatalogService {

    private final PolicyCatalogStore store;
    private final Clock clock;

    public PolicyCatalogService(PolicyCatalogStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    public List<PolicyCatalogStore.Entry> list() { return store.findAll(); }

    public Optional<PolicyValidity> find(String code) {
        String c = PolicyPeriodRegistry.normalize(code);
        return c == null ? Optional.empty() : store.find(c).map(PolicyCatalogStore.Entry::validity);
    }

    /** Adds or replaces one entry. @throws IllegalArgumentException when the values cannot be used. */
    public PolicyCatalogStore.Entry put(String code, String display, Integer years, Boolean inclusiveEndDay) {
        String c = PolicyPeriodRegistry.normalize(code);
        if (c == null) throw new IllegalArgumentException("code is required");
        PolicyValidity v = new PolicyValidity(c, display, years, inclusiveEndDay, List.of(), null);
        String problem = v.problem();
        if (problem != null) throw new IllegalArgumentException(c + ": " + problem);
        PolicyCatalogStore.Entry e = new PolicyCatalogStore.Entry(v, clock.instant());
        store.save(e);
        return e;
    }

    public void delete(String code) {
        String c = PolicyPeriodRegistry.normalize(code);
        if (c == null || !store.delete(c)) throw new NotFoundException("No catalog entry for policy code " + code);
    }

    /** Adds the entry only when the code is not in the catalog yet. Returns true when something was added. */
    public boolean putIfAbsent(PolicyValidity v) {
        String c = PolicyPeriodRegistry.normalize(v.code());
        if (c == null || store.find(c).isPresent() || v.problem() != null) return false;
        store.save(new PolicyCatalogStore.Entry(
                new PolicyValidity(c, v.display(), v.durationYears(), v.inclusiveEndDay(), List.of(), null), clock.instant()));
        return true;
    }

    /**
     * Imports a rules file (same format as policy-validity-rules.json). Everything is checked first, so a bad file
     * changes nothing. With replace the catalog is emptied before. Returns the number of entries written.
     */
    public int importRules(List<PolicyPeriod> rules, boolean replace) {
        PolicyPeriodRegistry.of(rules); // strict check, throws IllegalArgumentException listing every problem
        List<PolicyValidity> parsed = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (PolicyPeriod r : rules) {
            PolicyValidity v = new PolicyValidity(PolicyPeriodRegistry.normalize(r.getCode()), r.getDisplay(),
                    r.getDurationYears(), r.getInclusiveEndDay(), List.of(), null);
            String p = v.problem();
            if (p != null) problems.add(v.code() + ": " + p);
            parsed.add(v);
        }
        if (!problems.isEmpty()) throw new IllegalArgumentException("Invalid policy validity rules: " + String.join("; ", problems));
        if (replace) store.findAll().forEach(e -> store.delete(PolicyPeriodRegistry.normalize(e.validity().code())));
        parsed.forEach(v -> store.save(new PolicyCatalogStore.Entry(v, clock.instant())));
        return parsed.size();
    }

    /** Fills an empty catalog from a registry (the bundled policy-validity-rules.json at start). */
    public void seedIfEmpty(PolicyPeriodRegistry registry) {
        if (!store.findAll().isEmpty()) return;
        for (String code : registry.codes()) {
            PolicyPeriod r = registry.find(code).orElseThrow();
            store.save(new PolicyCatalogStore.Entry(PolicyValidity.of(code, r.getDisplay(), r.getDurationYears(),
                    r.getInclusiveEndDay()), clock.instant()));
        }
    }
}
