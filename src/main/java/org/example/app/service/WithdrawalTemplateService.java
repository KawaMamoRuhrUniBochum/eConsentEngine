package org.example.app.service;

import org.example.app.delivery.TemplateModules;
import org.example.app.delivery.WithdrawalTemplate;
import org.example.app.domain.FormVersion;
import org.example.app.store.FormVersionStore;
import org.example.app.store.WithdrawalTemplateStore;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The two gICS withdrawal templates (type REVOCATION) the engine needs to deliver a Widerruf to gICS: PARTIAL (some modules)
 * and FULL (everything). They are uploaded as exchange format files, checked, stored, and compared with the active forms:
 * a policy of an active form that no module of the partial template covers could not be withdrawn in gICS.
 */
public class WithdrawalTemplateService {
    public static final List<String> SLOTS = List.of("PARTIAL", "FULL");
    static final int MAX_BYTES = 2 * 1024 * 1024;

    /** Policies of one active form version that no module of the partial withdrawal template covers. */
    public record Uncovered(String formVersionId, String templateKey, List<String> policies) { }

    public record Info(String slot, boolean uploaded, String templateKey, int moduleCount, int withdrawalModuleCount, String sha256,
                       Instant uploadedAt, List<Uncovered> uncovered, List<PlaceholderScanner.Finding> placeholders,
                       org.example.app.domain.PlaceholderConfirmation placeholderConfirmation) { }

    private final WithdrawalTemplateStore store;
    private final FormVersionStore forms;
    private final Clock clock;

    public WithdrawalTemplateService(WithdrawalTemplateStore store, FormVersionStore forms, Clock clock) {
        this.store = store;
        this.forms = forms;
        this.clock = clock;
    }

    /** Checks and stores the file in the slot, replacing the earlier one. Nothing is stored when the check fails. */
    public Info put(String slot, String json) { return put(slot, json, null, null); }

    /**
     * Same, with the confirmation for leftover placeholders in the text (red placeholders, "falls zutreffend" ...): without a reason
     * (at least 10 characters) the file is refused while the scanner finds any.
     */
    public Info put(String slot, String json, String placeholderReason, String actor) {
        String s = slotOf(slot);
        if (json == null || json.isBlank()) throw new FormCheckFailedException(List.of(new CheckProblem("template", "The file is empty")));
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) throw new FormCheckFailedException(List.of(new CheckProblem("template", "The file is larger than 2 MB")));
        WithdrawalTemplate t;
        try {
            t = WithdrawalTemplate.parse(json, "the uploaded file");
        } catch (IllegalArgumentException e) {
            throw new FormCheckFailedException(List.of(new CheckProblem("template", e.getMessage())));
        }
        if (t.modules().stream().noneMatch(m -> !m.policies().isEmpty()))
            throw new FormCheckFailedException(List.of(new CheckProblem("template", "No module of the withdrawal template has a policy, so it could not withdraw anything")));
        List<PlaceholderScanner.Finding> leftovers = PlaceholderScanner.scan(json, null);
        PlaceholderScanner.require(leftovers, "the withdrawal template", placeholderReason);
        org.example.app.domain.PlaceholderConfirmation conf = leftovers.isEmpty() ? null : new org.example.app.domain.PlaceholderConfirmation(
                placeholderReason.trim(), actor == null || actor.isBlank() ? "unknown" : actor, clock.instant(), leftovers.size());
        store.save(new WithdrawalTemplateStore.Stored(s, t.key(), json, sha256(json), clock.instant(), conf));
        return info(s);
    }

    public List<Info> list() { return SLOTS.stream().map(this::info).toList(); }

    public void delete(String slot) {
        if (!store.delete(slotOf(slot))) throw new NotFoundException("No withdrawal template in slot " + slot);
    }

    /** The template of the slot, parsed; empty if none was uploaded. Used by the delivery to gICS at every Widerruf. */
    public Optional<WithdrawalTemplate> template(String slot) {
        return store.find(slotOf(slot)).map(s -> WithdrawalTemplate.parse(s.json(), "the stored template " + s.slot()));
    }

    private Info info(String slot) {
        Optional<WithdrawalTemplateStore.Stored> st = store.find(slot);
        if (st.isEmpty()) return new Info(slot, false, null, 0, 0, null, null, List.of(), List.of(), null);
        WithdrawalTemplate t = WithdrawalTemplate.parse(st.get().json(), slot);
        int withPolicies = (int) t.modules().stream().filter(m -> !m.policies().isEmpty()).count();
        return new Info(slot, true, t.key(), t.modules().size(), withPolicies, st.get().sha256(), st.get().uploadedAt(),
                "PARTIAL".equals(slot) ? uncovered(t) : List.of(), PlaceholderScanner.scan(st.get().json(), null), st.get().confirmation());
    }

    private List<Uncovered> uncovered(WithdrawalTemplate t) {
        Set<String> covered = new LinkedHashSet<>();
        t.modules().forEach(m -> covered.addAll(m.policies()));
        List<Uncovered> out = new ArrayList<>();
        for (FormVersion v : forms.findAll()) {
            if (!v.isActive()) continue;
            Map<String, List<String>> byModule = TemplateModules.policiesByModule(v.getTemplateJson());
            Set<String> missing = new LinkedHashSet<>();
            for (var ref : TemplateModules.of(v.getTemplateJson(), v.getTemplateKey())) {
                if (!ref.hasPolicies()) continue;
                for (String p : byModule.getOrDefault(ref.key(), List.of())) if (!covered.contains(p)) missing.add(p);
            }
            if (!missing.isEmpty()) out.add(new Uncovered(v.getId(), v.getTemplateKey(), List.copyOf(missing)));
        }
        return out;
    }

    private static String slotOf(String slot) {
        String s = slot == null ? "" : slot.trim().toUpperCase(Locale.ROOT);
        if (!SLOTS.contains(s)) throw new NotFoundException("Unknown withdrawal template slot: " + slot + " (use PARTIAL or FULL)");
        return s;
    }

    private static String sha256(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
