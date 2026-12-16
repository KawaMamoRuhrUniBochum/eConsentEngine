package org.example.app.service;

import org.example.app.domain.FormVersion;
import org.example.app.domain.FormVersionStatus;
import org.example.app.store.FormVersionStore;
import org.example.app.store.InMemoryFormVersionStore;
import org.example.consent.form.BlockType;
import org.example.consent.form.FormBlock;
import org.example.consent.form.FormDefinition;
import org.example.consent.populator.ConsentRequest;
import org.example.consent.populator.ModuleDecision;
import org.example.consent.submission.SessionContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("FormUploadService (fake engine)")
class FormUploadServiceTest {

    private static final String INTRO = "D;Intro;1", MUST = "D;Must;1", OPT = "D;Opt;1";
    private static final String KEY = "D;T;1";
    private static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");

    private static final Clock CLOCK = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return T0; }
    };

    static class FakeRuntime implements FormRuntime {
        final List<ConsentRequest> requests = new ArrayList<>();
        final List<String> discarded = new ArrayList<>();
        volatile RuntimeException formFailure;
        volatile RuntimeException assembleFailure;
        volatile FormDefinition form = new FormDefinition(KEY, "", "", List.of(
                new FormBlock(BlockType.INFO, INTRO, "Intro", "", "", false, 0),
                new FormBlock(BlockType.QUESTION, MUST, "Must", "", "", true, 1),
                new FormBlock(BlockType.QUESTION, OPT, "Opt", "", "", false, 2)));
        /** Decides the outcome per request. */
        volatile java.util.function.Function<ConsentRequest, AssembledConsent> outcome =
                r -> new AssembledConsent("{\"resourceType\":\"Consent\"}", "h", true, List.of());

        @Override public FormDefinition formFor(FormVersion v, SessionContext c) {
            if (formFailure != null) throw formFailure;
            return form;
        }

        @Override public AssembledConsent assemble(FormVersion v, ConsentRequest r) {
            if (assembleFailure != null) throw assembleFailure;
            requests.add(r);
            return outcome.apply(r);
        }

        @Override public void discard(String id) { discarded.add(id); }
    }

    private final FakeRuntime runtime = new FakeRuntime();
    private final FormVersionStore store = new InMemoryFormVersionStore();
    private final AtomicInteger ids = new AtomicInteger();
    private final FormVersionService versions = new FormVersionService(store, CLOCK, () -> "v" + ids.incrementAndGet());
    private volatile List<String> keysInFile = List.of(KEY);
    private final FormUploadService service = new FormUploadService(versions, runtime, CLOCK, json -> {
        if (json.contains("BROKEN")) throw new IllegalStateException("cannot parse");
        return keysInFile;
    });

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private static final byte[] TEMPLATE = bytes("{\"template\":true}");
    private static final byte[] PROFILE = bytes("{\"resourceType\":\"StructureDefinition\"}");

    private FormCheckFailedException rejected(byte[] t, byte[] p, String key) {
        return assertThrows(FormCheckFailedException.class, () -> service.upload(t, p, key));
    }

    private static boolean mentions(FormCheckFailedException e, String stage, String text) {
        return e.getProblems().stream().anyMatch(p -> p.stage().startsWith(stage) && p.message().contains(text));
    }

    // ---- accepted ----

    @Test
    @DisplayName("a passing upload is stored as ACTIVE with both files and their hashes")
    void accepted() {
        UploadResult r = service.upload(TEMPLATE, PROFILE, null);
        FormVersion v = r.version();
        assertEquals(KEY, v.getTemplateKey());
        assertEquals(FormVersionStatus.ACTIVE, v.getStatus());
        assertEquals("{\"template\":true}", v.getTemplateJson());
        assertEquals("{\"resourceType\":\"StructureDefinition\"}", v.getProfileJson());
        assertEquals(64, v.getTemplateSha256().length());
        assertFalse(v.getTemplateSha256().equals(v.getProfileSha256()));
        assertEquals(3, r.blocks());
        assertEquals(2, r.questions());
        assertEquals(2, r.dryRuns().size());
        assertEquals(1, versions.listActive().size());
        assertEquals(v.getId(), versions.get(v.getId()).getId());
        assertTrue(runtime.discarded.isEmpty());
    }

    @Test
    @DisplayName("dry run 1 answers everything YES, dry run 2 only the mandatory question")
    void dryRunAnswers() {
        service.upload(TEMPLATE, PROFILE, null);
        assertEquals(2, runtime.requests.size());
        assertEquals("ACCEPTED", status(runtime.requests.get(0), MUST));
        assertEquals("ACCEPTED", status(runtime.requests.get(0), OPT));
        assertEquals("ACCEPTED", status(runtime.requests.get(1), MUST));
        assertEquals("DECLINED", status(runtime.requests.get(1), OPT));
    }

    private static String status(ConsentRequest r, String moduleKey) {
        for (ModuleDecision d : r.getModuleDecisions()) {
            if (d.getModuleKey().equals(moduleKey)) return d.getStatus();
        }
        return null;
    }

    @Test
    @DisplayName("validation warnings of an accepted upload are reported, not hidden")
    void warningsReported() {
        runtime.outcome = r -> new AssembledConsent("{}", "h", true, List.of("WARNING Consent: something odd"));
        UploadResult r = service.upload(TEMPLATE, PROFILE, null);
        assertFalse(r.warnings().isEmpty());
        assertTrue(r.warnings().get(0).contains("something odd"));
    }

    @Test
    @DisplayName("uploading twice makes two versions with different ids")
    void twoVersions() {
        String a = service.upload(TEMPLATE, PROFILE, null).version().getId();
        String b = service.upload(TEMPLATE, PROFILE, null).version().getId();
        assertFalse(a.equals(b));
        assertEquals(2, versions.listActive().size());
    }

    // ---- rejected: nothing is stored ----

    @Test
    @DisplayName("an invalid Consent in a dry run rejects the upload with the validator messages")
    void invalidConsent() {
        runtime.outcome = r -> new AssembledConsent("{}", "h", false, List.of("ERROR Consent.category: bad slice"));
        FormCheckFailedException e = rejected(TEMPLATE, PROFILE, null);
        assertTrue(mentions(e, "dry run", "bad slice"));
        assertTrue(store.findAll().isEmpty());
        assertEquals(1, runtime.discarded.size());
    }

    @Test
    @DisplayName("a problem only in the 'mandatory only' run (declined provisions) is found too")
    void invalidOnlyWithDeclined() {
        runtime.outcome = r -> "DECLINED".equals(status(r, OPT))
                ? new AssembledConsent("{}", "h", false, List.of("ERROR deny provision invalid"))
                : new AssembledConsent("{}", "h", true, List.of());
        FormCheckFailedException e = rejected(TEMPLATE, PROFILE, null);
        assertTrue(mentions(e, "dry run (only mandatory", "deny provision invalid"));
        assertTrue(store.findAll().isEmpty());
    }

    @Test
    @DisplayName("an engine that cannot load template or profile rejects the upload")
    void engineFails() {
        runtime.formFailure = new IllegalStateException("Cannot build engine: bad profile");
        FormCheckFailedException e = rejected(TEMPLATE, PROFILE, null);
        assertTrue(mentions(e, "engine", "bad profile"));
        assertTrue(store.findAll().isEmpty());
        assertEquals(1, runtime.discarded.size());
    }

    @Test
    @DisplayName("an engine failure while building the Consent (missing policy period) rejects the upload")
    void assembleFails() {
        runtime.assembleFailure = new IllegalStateException("No validity rule for policy 2.16.x");
        FormCheckFailedException e = rejected(TEMPLATE, PROFILE, null);
        assertTrue(mentions(e, "dry run", "No validity rule for policy"));
        assertTrue(store.findAll().isEmpty());
    }

    @Test
    @DisplayName("a template without questions is rejected")
    void noQuestions() {
        runtime.form = new FormDefinition(KEY, "", "", List.of(
                new FormBlock(BlockType.INFO, INTRO, "Intro", "", "", false, 0)));
        FormCheckFailedException e = rejected(TEMPLATE, PROFILE, null);
        assertTrue(mentions(e, "form", "no questions"));
    }

    @Test
    @DisplayName("missing, empty, oversized and non-JSON files are all reported together")
    void badFiles() {
        FormCheckFailedException e = rejected(new byte[0], bytes("not json"), null);
        assertTrue(mentions(e, "template", "missing or empty"));
        assertTrue(mentions(e, "profile", "not a JSON object"));
        FormCheckFailedException big = rejected(TEMPLATE, new byte[FormUploadService.MAX_FILE_BYTES + 1], null);
        assertTrue(mentions(big, "profile", "larger than"));
        assertThrows(FormCheckFailedException.class, () -> service.upload(null, null, null));
        assertTrue(store.findAll().isEmpty());
    }

    @Test
    @DisplayName("a UTF-8 byte order mark in front of the JSON is accepted")
    void bom() {
        byte[] withBom = bytes("﻿{\"template\":true}");
        assertEquals(KEY, service.upload(withBom, PROFILE, null).version().getTemplateKey());
    }

    // ---- template selection ----

    @Test
    @DisplayName("several templates in one file need a templateKey, and the key must exist")
    void templateSelection() {
        keysInFile = List.of("D;A;1", "D;B;2");
        FormCheckFailedException none = rejected(TEMPLATE, PROFILE, null);
        assertTrue(mentions(none, "template", "choose one of"));
        FormCheckFailedException unknown = rejected(TEMPLATE, PROFILE, "D;C;3");
        assertTrue(mentions(unknown, "template", "not in the file"));
        runtime.form = new FormDefinition("D;B;2", "", "", runtime.form.getBlocks());
        assertEquals("D;B;2", service.upload(TEMPLATE, PROFILE, " D;B;2 ").version().getTemplateKey());
    }

    @Test
    @DisplayName("an unreadable template file or one without templates is rejected")
    void unreadableTemplate() {
        FormCheckFailedException broken = rejected(bytes("{\"BROKEN\":1}"), PROFILE, null);
        assertTrue(mentions(broken, "template", "Not a readable"));
        keysInFile = List.of();
        FormCheckFailedException empty = rejected(TEMPLATE, PROFILE, null);
        assertTrue(mentions(empty, "template", "no consent template"));
        assertTrue(store.findAll().isEmpty());
        assertTrue(runtime.requests.isEmpty());
    }

    // ---- retire ----

    @Test
    @DisplayName("retire takes a version out of the active list; unknown id is not found")
    void retire() {
        FormVersion v = service.upload(TEMPLATE, PROFILE, null).version();
        assertEquals(FormVersionStatus.RETIRED, versions.retire(v.getId()).getStatus());
        assertTrue(versions.listActive().isEmpty());
        assertThrows(NotFoundException.class, () -> versions.retire("nope"));
    }
}
