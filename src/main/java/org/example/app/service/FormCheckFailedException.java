package org.example.app.service;

import java.util.List;

/** The uploaded template and profile did not pass the dry run. Nothing was stored. */
public class FormCheckFailedException extends RuntimeException {
    private final List<CheckProblem> problems;

    public FormCheckFailedException(List<CheckProblem> problems) {
        super("The upload did not pass the check: " + problems);
        this.problems = List.copyOf(problems);
    }

    public List<CheckProblem> getProblems() { return problems; }
}
