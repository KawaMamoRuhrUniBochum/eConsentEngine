package org.example.app.web;

import org.example.app.auth.AuditStore;
import org.example.app.auth.AuthSessionStore;
import org.example.app.auth.UserStore;
import org.example.app.delivery.DeliveryStore;
import org.example.app.store.ConsentStore;
import org.example.app.store.FormVersionStore;
import org.example.app.store.PdfStore;
import org.example.app.store.PolicyCatalogStore;
import org.example.app.store.SessionStore;
import org.example.app.store.WithdrawalTemplateStore;

/** All stores of the application, either in memory or in PostgreSQL (econsent.storage). Closing releases the connection pool. */
public record Stores(String kind, FormVersionStore formVersions, SessionStore sessions, ConsentStore consents, PdfStore pdfs,
                     PolicyCatalogStore catalog, DeliveryStore delivery, UserStore users, AuthSessionStore authSessions,
                     AuditStore audit, WithdrawalTemplateStore withdrawalTemplates, AutoCloseable resource) implements AutoCloseable {

    public boolean persistent() { return resource != null; }

    @Override
    public void close() throws Exception {
        if (resource != null) resource.close();
    }
}
