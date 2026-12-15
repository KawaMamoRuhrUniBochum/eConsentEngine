package org.example.consent.submission;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Thrown when a submission is not acceptable. Carries every problem, not only the first. */
public class SubmissionRejectedException extends RuntimeException {
    private final List<SubmissionProblem> problems;

    public SubmissionRejectedException(List<SubmissionProblem> problems) {
        super("Submission rejected: " + problems);
        this.problems = Collections.unmodifiableList(new ArrayList<>(problems));
    }

    public List<SubmissionProblem> getProblems() { return problems; }

    public boolean has(SubmissionProblem.Code code) {
        for (SubmissionProblem p : problems) if (p.getCode() == code) return true;
        return false;
    }
}
