package org.example.app.web;

import org.example.app.patient.PatientLookupService;
import org.example.app.patient.PatientQuery;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/** Patient search in the hospital system. POST so that names and birth dates never appear in an address, a proxy log or the browser history. */
@RestController
public class PatientController {
    public record ConfigDto(boolean enabled, String source) { }
    public record SearchRequest(String caseNumber, String familyName, String givenName, String birthDate) { }

    private final PatientLookupService service;

    public PatientController(PatientLookupService service) { this.service = service; }

    @GetMapping("/patients/config")
    public ConfigDto config() { return new ConfigDto(service.enabled(), service.describe()); }

    @PostMapping("/patients/search")
    public PatientLookupService.Result search(@RequestBody SearchRequest body) {
        LocalDate dob = null;
        if (body.birthDate() != null && !body.birthDate().isBlank()) {
            try { dob = LocalDate.parse(body.birthDate().trim()); }
            catch (DateTimeParseException e) { throw new IllegalArgumentException("The birth date must look like 1980-02-29"); }
        }
        return service.search(new PatientQuery(body.caseNumber(), body.familyName(), body.givenName(), dob));
    }
}
