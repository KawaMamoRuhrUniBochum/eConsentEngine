package org.example.app.service;

import org.example.app.domain.FormVersion;
import org.example.app.domain.FormVersionStatus;
import org.example.app.store.FormVersionStore;

import java.time.Clock;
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
        FormVersion v = new FormVersion(id, templateKey, templateJson, profileJson,
                FormVersionStatus.ACTIVE, clock.instant());
        store.save(v);
        return v;
    }

    /** Takes a form version out of use. Sessions that already started keep working. */
    public FormVersion retire(String id) {
        FormVersion v = get(id);
        v.setStatus(FormVersionStatus.RETIRED);
        return v;
    }

    public String newId() { return ids.get(); }

    public List<FormVersion> listActive() {
        return store.findAll().stream().filter(FormVersion::isActive).toList();
    }

    public FormVersion get(String id) {
        return store.find(id).orElseThrow(() -> new NotFoundException("Form version not found: " + id));
    }
}
