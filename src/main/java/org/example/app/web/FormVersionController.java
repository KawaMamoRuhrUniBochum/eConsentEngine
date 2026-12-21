package org.example.app.web;

import org.example.app.service.FormUploadService;
import org.example.app.service.FormVersionService;
import org.example.app.service.UploadResult;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

@RestController
public class FormVersionController {

    private final FormVersionService formVersions;
    private final FormUploadService uploads;

    public FormVersionController(FormVersionService formVersions, FormUploadService uploads) {
        this.formVersions = formVersions;
        this.uploads = uploads;
    }

    @GetMapping("/form-versions")
    public List<Dtos.FormVersionDto> list() {
        return formVersions.listActive().stream().map(FormVersionController::dto).toList();
    }

    /**
     * Upload a template (gICS exchange format JSON) and a profile (MII Consent StructureDefinition JSON).
     * The engine builds test Consents from them and validates them. 201 if they pass, 422 with the
     * problems if not (nothing is stored).
     */
    @PostMapping(value = "/form-versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Dtos.UploadResultDto> upload(
            @RequestParam("template") MultipartFile template,
            @RequestParam("profile") MultipartFile profile,
            @RequestParam(value = "templateKey", required = false) String templateKey) throws IOException {
        UploadResult r = uploads.upload(template.getBytes(), profile.getBytes(), templateKey);
        return ResponseEntity.status(HttpStatus.CREATED).body(new Dtos.UploadResultDto(
                dto(r.version()), r.blocks(), r.questions(), r.dryRuns(), r.warnings()));
    }

    /** Takes the version out of use. Sessions that already started can still be submitted. */
    @PostMapping("/form-versions/{id}/retire")
    public Dtos.FormVersionDto retire(@PathVariable("id") String id) {
        return dto(formVersions.retire(id));
    }

    private static Dtos.FormVersionDto dto(org.example.app.domain.FormVersion v) {
        return new Dtos.FormVersionDto(v.getId(), v.getTemplateKey(), v.getStatus(), v.getCreatedAt(), v.getMinAgeYears(), v.getMaxAgeYears(), v.getSignerRole().name());
    }
}
