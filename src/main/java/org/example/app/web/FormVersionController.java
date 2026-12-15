package org.example.app.web;

import org.example.app.service.FormVersionService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class FormVersionController {

    private final FormVersionService formVersions;

    public FormVersionController(FormVersionService formVersions) { this.formVersions = formVersions; }

    @GetMapping("/form-versions")
    public List<Dtos.FormVersionDto> list() {
        return formVersions.listActive().stream()
                .map(v -> new Dtos.FormVersionDto(v.getId(), v.getTemplateKey(), v.getStatus(), v.getCreatedAt()))
                .toList();
    }
}
