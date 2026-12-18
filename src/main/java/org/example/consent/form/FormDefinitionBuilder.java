package org.example.consent.form;

import org.example.consent.model.ConsentModule;
import org.example.consent.model.ConsentTemplate;
import org.example.consent.model.ModuleAssignment;
import org.example.consent.populator.ModuleResolver;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * Turns a template into the form definition for the tablet.
 *
 * A module with no policies has nothing to permit or deny, so it is an INFO block.
 * A module with policies is a QUESTION block. This rule looks only at the structure
 * of the template, never at module names.
 *
 * The text renderer resolves placeholders such as the institution name.
 * It is passed in so this class has no dependency on HAPI or on the narrative code.
 */
public class FormDefinitionBuilder {

    private final ModuleResolver resolver;
    private final UnaryOperator<String> textRenderer;

    public FormDefinitionBuilder(ModuleResolver resolver, UnaryOperator<String> textRenderer) {
        if (resolver == null) throw new IllegalArgumentException("resolver is required");
        this.resolver = resolver;
        this.textRenderer = textRenderer != null ? textRenderer : UnaryOperator.identity();
    }

    public FormDefinition build(String templateKey) {
        ConsentTemplate template = resolver.getTemplate(templateKey);
        if (template == null) {
            throw new IllegalArgumentException("Template not found: " + templateKey);
        }

        List<ModuleAssignment> assignments = new ArrayList<>();
        if (template.getModulesAssignedConsentModule() != null) {
            assignments.addAll(template.getModulesAssignedConsentModule());
        }
        assignments.sort(Comparator.comparingInt(ModuleAssignment::getOrderNumber));

        List<FormBlock> blocks = new ArrayList<>();
        for (ModuleAssignment a : assignments) {
            ConsentModule module = resolver.getModule(a.getModuleKey());
            if (module == null) {
                // A form with a missing question must never reach a patient.
                throw new IllegalStateException("Template " + templateKey
                        + " assigns module " + a.getModuleKey() + " which is not defined in the file");
            }
            BlockType type = isIntro(module) ? BlockType.INFO : BlockType.QUESTION;
            blocks.add(new FormBlock(
                    type,
                    a.getModuleKey(),
                    module.getName(),
                    render(module.getTitle()),
                    render(module.getText()),
                    a.isMandatory(),
                    a.getOrderNumber(),
                    module.getLabel(),
                    module.getShortText()));
        }

        return new FormDefinition(templateKey, render(template.getHeader()), render(template.getTitle()), blocks);
    }

    /** True when the module controls no policies, so there is nothing to answer. */
    static boolean isIntro(ConsentModule module) {
        return module.getPoliciesAssignedConsentPolicy() == null
                || module.getPoliciesAssignedConsentPolicy().isEmpty();
    }

    private String render(String raw) {
        return raw == null ? "" : textRenderer.apply(raw);
    }
}
