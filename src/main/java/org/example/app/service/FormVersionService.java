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
     * Registers a form version as ACTIVE. No check yet: the upload-and-check workflow (dry run) comes in step 3.
     */
    public FormVersion register(String templateKey, String templateResource, String profileResource) {
        FormVersion v = new FormVersion(ids.get(), templateKey, templateResource, profileResource,
                FormVersionStatus.ACTIVE, clock.instant());
        store.save(v);
        return v;
    }

    public List<FormVersion> listActive() {
        return store.findAll().stream().filter(FormVersion::isActive).toList();
    }

    public FormVersion get(String id) {
        return store.find(id).orElseThrow(() -> new NotFoundException("Form version not found: " + id));
    }
}
