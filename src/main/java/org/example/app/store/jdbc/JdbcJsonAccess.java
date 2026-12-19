package org.example.app.store.jdbc;

import org.example.app.domain.PolicyValidity;
import org.example.consent.submission.TabletSubmission;

import java.io.IOException;
import java.util.List;

/** The JSON conversions of the database stores, public so that they can be tested without a database. */
public final class JdbcJsonAccess {
    private JdbcJsonAccess() { }

    public static String validityJson(List<PolicyValidity> list) { return JdbcFormVersionStore.validityJson(list); }

    public static List<PolicyValidity> validityOf(String json) throws IOException { return JdbcFormVersionStore.validityOf(json); }

    public static String submissionJson(TabletSubmission s) { return JdbcConsentStore.submissionJson(s); }

    public static TabletSubmission submissionOf(String json) throws IOException { return JdbcConsentStore.submissionOf(json); }
}
