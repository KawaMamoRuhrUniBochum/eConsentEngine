package org.example.app.web;

import org.example.app.auth.AuthException;
import org.example.app.patient.PatientLookupException;
import org.example.app.service.ConflictException;
import org.example.app.service.FormCheckFailedException;
import org.example.app.service.NotFoundException;
import org.example.app.service.SessionExpiredException;
import org.example.consent.submission.SubmissionProblem;
import org.example.consent.submission.SubmissionRejectedException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Turns service exceptions into RFC 9457 problem responses. */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(NotFoundException.class)
    ProblemDetail notFound(NotFoundException e) { return problem(HttpStatus.NOT_FOUND, e.getMessage()); }

    @ExceptionHandler(AuthException.class)
    ProblemDetail auth(AuthException e) {
        HttpStatus st = switch (e.getKind()) {
            case BAD_CREDENTIALS -> HttpStatus.UNAUTHORIZED;
            case LOCKED -> HttpStatus.TOO_MANY_REQUESTS;
            case DISABLED, FORBIDDEN -> HttpStatus.FORBIDDEN;
            case PASSWORD_POLICY -> HttpStatus.UNPROCESSABLE_ENTITY;
            case CONFLICT -> HttpStatus.CONFLICT;
        };
        ProblemDetail p = problem(st, e.getMessage());
        p.setProperty("code", e.getKind().name());
        return p;
    }

    /** The hospital system is down or refuses: staff can still type the patient reference by hand. */
    @ExceptionHandler(PatientLookupException.class)
    ProblemDetail patientLookup(PatientLookupException e) {
        ProblemDetail p = problem(HttpStatus.BAD_GATEWAY, e.getMessage());
        p.setProperty("code", "PATIENT_LOOKUP_FAILED");
        return p;
    }

    @ExceptionHandler(ConflictException.class)
    ProblemDetail conflict(ConflictException e) { return problem(HttpStatus.CONFLICT, e.getMessage()); }

    @ExceptionHandler(SessionExpiredException.class)
    ProblemDetail expired(SessionExpiredException e) { return problem(HttpStatus.GONE, e.getMessage()); }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) { return problem(HttpStatus.BAD_REQUEST, e.getMessage()); }

    /** The submission is not acceptable. The tablet shows the problems and lets the patient correct them. */
    @ExceptionHandler(SubmissionRejectedException.class)
    ProblemDetail rejected(SubmissionRejectedException e) {
        ProblemDetail p = problem(HttpStatus.UNPROCESSABLE_ENTITY, "The submission is not complete or not valid");
        List<Map<String, String>> list = e.getProblems().stream().map(ApiExceptionHandler::describe).toList();
        p.setProperty("problems", list);
        return p;
    }

    /** The upload did not pass the dry run. */
    @ExceptionHandler(FormCheckFailedException.class)
    ProblemDetail checkFailed(FormCheckFailedException e) {
        ProblemDetail p = problem(HttpStatus.UNPROCESSABLE_ENTITY, "The template and profile did not pass the check");
        List<Map<String, String>> list = e.getProblems().stream()
                .map(x -> Map.of("stage", x.stage(), "message", x.message())).toList();
        p.setProperty("problems", list);
        return p;
    }

    private static Map<String, String> describe(SubmissionProblem p) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("code", p.getCode().name());
        m.put("moduleKey", p.getModuleKey());
        m.put("message", p.getMessage());
        return m;
    }

    private static ProblemDetail problem(HttpStatus status, String detail) {
        return ProblemDetail.forStatusAndDetail(status, detail);
    }
}
