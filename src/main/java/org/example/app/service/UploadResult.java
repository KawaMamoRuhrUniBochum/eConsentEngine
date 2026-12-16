package org.example.app.service;

import org.example.app.domain.FormVersion;

import java.util.List;

/** An accepted upload: the stored version and what the dry run looked at. */
public record UploadResult(FormVersion version, int blocks, int questions, List<String> dryRuns, List<String> warnings) { }
