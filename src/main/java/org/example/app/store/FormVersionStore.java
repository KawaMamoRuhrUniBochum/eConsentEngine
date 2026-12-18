package org.example.app.store;

import org.example.app.domain.FormVersion;

import java.util.List;
import java.util.Optional;

public interface FormVersionStore {
    void save(FormVersion version);
    Optional<FormVersion> find(String id);
    /** In order of creation. */
    List<FormVersion> findAll();
    /** Removes a version (only drafts are ever removed). */
    void delete(String id);
}
