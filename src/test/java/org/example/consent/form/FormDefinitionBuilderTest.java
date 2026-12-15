package org.example.consent.form;

import org.example.consent.model.*;
import org.example.consent.populator.ModuleResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("FormDefinitionBuilder")
class FormDefinitionBuilderTest {

    private static final String TPL = "D;Template;1";

    private static ConsentModule module(String name, String title, String text, boolean withPolicy) {
        ConsentModule m = new ConsentModule();
        m.setDomainName("D");
        m.setName(name);
        m.setVersion("1");
        m.setTitle(title);
        m.setText(text);
        if (withPolicy) {
            PolicyAssignment p = new PolicyAssignment();
            p.setPolicyKey("D;P;1");
            m.setPoliciesAssignedConsentPolicy(List.of(p));
        }
        return m;
    }

    private static ModuleAssignment assign(String name, int order, boolean mandatory) {
        ModuleAssignment a = new ModuleAssignment();
        a.setModuleKey("D;" + name + ";1");
        a.setOrderNumber(order);
        a.setMandatory(mandatory);
        return a;
    }

    private static ModuleResolver resolver(List<ConsentModule> modules, List<ModuleAssignment> assignments) {
        Map<String, ConsentModule> moduleMap = new HashMap<>();
        for (ConsentModule m : modules) moduleMap.put("D;" + m.getName() + ";1", m);
        ConsentTemplate t = new ConsentTemplate();
        t.setDomainName("D");
        t.setName("Template");
        t.setVersion("1");
        t.setHeader("<p>Header</p>");
        t.setTitle("<h1>Title</h1>");
        t.setModulesAssignedConsentModule(assignments);
        return new ModuleResolver(new HashMap<>(), moduleMap, Map.of(TPL, t));
    }

    @Test
    @DisplayName("a module without policies is INFO, a module with policies is QUESTION")
    void typeFollowsStructure() {
        ModuleResolver r = resolver(
                List.of(module("Intro_A", "<h3>A</h3>", "a", false), module("Q_A", "<h3>Q</h3>", "q", true)),
                List.of(assign("Intro_A", 0, false), assign("Q_A", 1, true)));
        FormDefinition f = new FormDefinitionBuilder(r, null).build(TPL);
        assertEquals(BlockType.INFO, f.getBlocks().get(0).getType());
        assertEquals(BlockType.QUESTION, f.getBlocks().get(1).getType());
    }

    @Test
    @DisplayName("module names do not matter: a question named 'Intro' stays a question")
    void namesAreIgnored() {
        ModuleResolver r = resolver(
                List.of(module("Intro_Looks_Like_Text", "t", "x", true), module("Question_Looks_Like_Q", "t", "x", false)),
                List.of(assign("Intro_Looks_Like_Text", 0, false), assign("Question_Looks_Like_Q", 1, false)));
        FormDefinition f = new FormDefinitionBuilder(r, null).build(TPL);
        assertEquals(BlockType.QUESTION, f.getBlocks().get(0).getType());
        assertEquals(BlockType.INFO, f.getBlocks().get(1).getType());
    }

    @Test
    @DisplayName("an empty policy list counts as no policies")
    void emptyPolicyListIsInfo() {
        ConsentModule m = module("M", "t", "x", false);
        m.setPoliciesAssignedConsentPolicy(new ArrayList<>());
        FormDefinition f = new FormDefinitionBuilder(resolver(List.of(m), List.of(assign("M", 0, false))), null).build(TPL);
        assertEquals(BlockType.INFO, f.getBlocks().get(0).getType());
    }

    @Test
    @DisplayName("blocks follow orderNumber, not the order in the file")
    void sortedByOrderNumber() {
        ModuleResolver r = resolver(
                List.of(module("A", "t", "x", true), module("B", "t", "x", true), module("C", "t", "x", true)),
                List.of(assign("C", 30, false), assign("A", 10, false), assign("B", 20, false)));
        FormDefinition f = new FormDefinitionBuilder(r, null).build(TPL);
        assertEquals(List.of("D;A;1", "D;B;1", "D;C;1"),
                f.getBlocks().stream().map(FormBlock::getModuleKey).toList());
    }

    @Test
    @DisplayName("mandatory is kept for questions and never set on info blocks")
    void mandatoryOnlyOnQuestions() {
        ModuleResolver r = resolver(
                List.of(module("I", "t", "x", false), module("Q1", "t", "x", true), module("Q2", "t", "x", true)),
                List.of(assign("I", 0, true), assign("Q1", 1, true), assign("Q2", 2, false)));
        FormDefinition f = new FormDefinitionBuilder(r, null).build(TPL);
        assertFalse(f.getBlocks().get(0).isMandatory());
        assertTrue(f.getBlocks().get(1).isMandatory());
        assertFalse(f.getBlocks().get(2).isMandatory());
    }

    @Test
    @DisplayName("the text renderer is applied to header, title, module titles and texts")
    void rendererApplied() {
        ModuleResolver r = resolver(List.of(module("Q", "[X] title", "[X] text", true)), List.of(assign("Q", 0, false)));
        FormDefinition f = new FormDefinitionBuilder(r, s -> s.replace("[X]", "Klinik")).build(TPL);
        assertEquals("Klinik title", f.getBlocks().get(0).getTitleHtml());
        assertEquals("Klinik text", f.getBlocks().get(0).getTextHtml());
        assertEquals("<p>Header</p>", f.getHeaderHtml());
    }

    @Test
    @DisplayName("missing title or text becomes an empty string")
    void nullTextIsEmpty() {
        ModuleResolver r = resolver(List.of(module("Q", null, null, true)), List.of(assign("Q", 0, false)));
        FormBlock b = new FormDefinitionBuilder(r, s -> "RENDERED").build(TPL).getBlocks().get(0);
        assertEquals("", b.getTitleHtml());
        assertEquals("", b.getTextHtml());
    }

    @Test
    @DisplayName("a module that the file does not define stops the build")
    void missingModuleFails() {
        ModuleResolver r = resolver(List.of(module("A", "t", "x", true)), List.of(assign("A", 0, false), assign("GONE", 1, false)));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> new FormDefinitionBuilder(r, null).build(TPL));
        assertTrue(e.getMessage().contains("D;GONE;1"));
    }

    @Test
    @DisplayName("an unknown template stops the build")
    void unknownTemplateFails() {
        ModuleResolver r = resolver(List.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> new FormDefinitionBuilder(r, null).build("D;Nope;1"));
    }

    @Test
    @DisplayName("questions() returns only questions, findBlock finds both kinds")
    void helpers() {
        ModuleResolver r = resolver(List.of(module("I", "t", "x", false), module("Q", "t", "x", true)),
                List.of(assign("I", 0, false), assign("Q", 1, false)));
        FormDefinition f = new FormDefinitionBuilder(r, null).build(TPL);
        assertEquals(1, f.questions().size());
        assertTrue(f.findBlock("D;I;1").isPresent());
        assertTrue(f.findBlock("D;none;1").isEmpty());
    }
}
