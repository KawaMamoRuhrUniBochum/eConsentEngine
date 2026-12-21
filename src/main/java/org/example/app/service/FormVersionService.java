package org.example.app.service;

import org.example.app.domain.FormVersion;
import org.example.app.domain.SignerRole;
import org.example.app.domain.FormVersionStatus;
import org.example.app.store.FormVersionStore;

import java.time.Clock;
import org.example.app.domain.PolicyValidity;

import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;

public class FormVersionService {

    private final FormVersionStore store;
    private final Clock clock;
    private final Supplier<String> ids;

    public FormVersionService(FormVersionStore store, Clock clock, Supplier<String> ids) {
        this.store = store;
        this.clock = clock;
        this.ids = ids;
    }

    /**
     * Stores a form version as ACTIVE without any check. Production code goes through FormUploadService,
     * which runs the dry run first.
     */
    public FormVersion register(String templateKey, String templateJson, String profileJson) {
        return register(ids.get(), templateKey, templateJson, profileJson);
    }

    /** Same, with an id chosen by the caller (the upload service needs the id before the dry run). */
    public FormVersion register(String id, String templateKey, String templateJson, String profileJson) {
        return register(id, templateKey, templateJson, profileJson, List.of());
    }

    /** Same, with the validity of the policies (stored before the version becomes visible). */
    public FormVersion register(String id, String templateKey, String templateJson, String profileJson,
                                List<PolicyValidity> validity) {
        FormVersion v = new FormVersion(id, templateKey, templateJson, profileJson,
                FormVersionStatus.ACTIVE, clock.instant());
        v.setValidity(validity);
        store.save(v);
        return v;
    }

    /** Takes a form version out of use. Sessions that already started keep working. */
    public FormVersion retire(String id) {
        FormVersion v = get(id);
        if (v.isDraft()) throw new ConflictException("A draft cannot be retired, delete it instead");
        v.setStatus(FormVersionStatus.RETIRED);
        store.save(v);
        return v;
    }

    /** Stores a new DRAFT (not usable until activated). */
    public FormVersion createDraft(String id, String templateKey, String templateJson, String profileJson,
                                   List<PolicyValidity> validity, String createdFrom) {
        FormVersion v = new FormVersion(id, templateKey, templateJson, profileJson, FormVersionStatus.DRAFT, clock.instant());
        v.setValidity(validity);
        v.setCreatedFrom(createdFrom);
        store.save(v);
        return v;
    }

    /**
     * Sets the age range (whole years, either limit may be null). Allowed in every status: it only advises staff which form
     * suits which age and changes nothing about the consent itself.
     */
    public FormVersion setAgeRange(String id, Integer min, Integer max) {
        FormVersion v = get(id);
        v.setAgeRange(min, max);
        store.save(v);
        return v;
    }

    /** Sets who signs the form. Allowed in every status like the age range: it only changes how the next sessions ask for signatures. */
    public FormVersion setSignerRole(String id, SignerRole role) {
        FormVersion v = get(id);
        v.setSignerRole(role);
        store.save(v);
        return v;
    }

    /** DRAFT to ACTIVE. The caller has checked the version. */
    public FormVersion activate(String id) {
        FormVersion v = get(id);
        if (!v.isDraft()) throw new ConflictException("Only a draft can be activated (state " + v.getStatus() + ")");
        v.setStatus(FormVersionStatus.ACTIVE);
        v.setActivatedAt(clock.instant());
        store.save(v);
        return v;
    }

    /** RETIRED to ACTIVE again. A draft was never checked, so it cannot be reactivated this way. */
    public FormVersion reactivate(String id) {
        FormVersion v = get(id);
        if (v.getStatus() != FormVersionStatus.RETIRED) throw new ConflictException("Only a retired version can be reactivated (state " + v.getStatus() + ")");
        v.setStatus(FormVersionStatus.ACTIVE);
        store.save(v);
        return v;
    }

    /** Removes a draft. Versions that were active stay, consents refer to them. */
    public void deleteDraft(String id) {
        FormVersion v = get(id);
        if (!v.isDraft()) throw new ConflictException("Only a draft can be deleted (state " + v.getStatus() + ")");
        store.delete(id);
    }

    /** Writes a version whose validity was changed (a draft). */
    public void update(FormVersion v) { store.save(v); }

    /** Everything, newest first (drafts, active and retired). */
    public List<FormVersion> listAll() {
        return store.findAll().stream().sorted(Comparator.comparing(FormVersion::getCreatedAt,
                Comparator.nullsFirst(Comparator.naturalOrder())).reversed()).toList();
    }

    public String newId() { return ids.get(); }

    public List<FormVersion> listActive() {
        return store.findAll().stream().filter(FormVersion::isActive).toList();
    }

    public FormVersion get(String id) {
        return store.find(id).orElseThrow(() -> new NotFoundException("Form version not found: " + id));
    }
}
