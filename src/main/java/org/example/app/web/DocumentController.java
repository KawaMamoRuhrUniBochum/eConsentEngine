package org.example.app.web;

import org.example.app.service.ConsentPdfService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

@RestController
public class DocumentController {

    private final ConsentPdfService pdfs;

    public DocumentController(ConsentPdfService pdfs) { this.pdfs = pdfs; }

    /**
     * Checks a PDF: `known` is true only if these exact bytes were created by this system.
     * Any change, even one character, makes the hash differ.
     */
    @PostMapping(value = "/documents/verify", consumes = "multipart/form-data")
    public Dtos.VerifyResultDto verify(@RequestParam("file") MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) throw new IllegalArgumentException("No file was sent");
        ConsentPdfService.Verification v = pdfs.verify(file.getBytes());
        return new Dtos.VerifyResultDto(v.known(), v.sha256(), v.consentId(), v.createdAt(), v.sealed());
    }
}
