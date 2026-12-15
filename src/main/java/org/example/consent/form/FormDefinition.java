package org.example.consent.form;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * Everything the tablet needs to show one consent form. Immutable.
 * Derived from a template; it does not depend on the profile.
 */
public final class FormDefinition {

    private final String templateKey;
    private final String headerHtml;
    private final String titleHtml;
    private final List<FormBlock> blocks;

    public FormDefinition(String templateKey, String headerHtml, String titleHtml, List<FormBlock> blocks) {
        this.templateKey = templateKey;
        this.headerHtml = headerHtml == null ? "" : headerHtml;
        this.titleHtml = titleHtml == null ? "" : titleHtml;
        this.blocks = Collections.unmodifiableList(new ArrayList<>(blocks));
    }

    public String getTemplateKey() { return templateKey; }
    public String getHeaderHtml() { return headerHtml; }
    public String getTitleHtml() { return titleHtml; }
    public List<FormBlock> getBlocks() { return blocks; }

    public List<FormBlock> questions() {
        List<FormBlock> out = new ArrayList<>();
        for (FormBlock b : blocks) if (b.isQuestion()) out.add(b);
        return out;
    }

    public Optional<FormBlock> findBlock(String moduleKey) {
        for (FormBlock b : blocks) if (b.getModuleKey().equals(moduleKey)) return Optional.of(b);
        return Optional.empty();
    }
}
