package org.example.app.delivery;

/** Where complete consents go. One implementation per kind of server; chosen by `econsent.delivery.target`. */
public interface DeliveryTarget {

    /** Short name used in the API and the logs: "fhir" or "gics". */
    String name();

    /** What the admin sees: the kind of target and its address (never a secret). */
    String describe();

    /** Sends one consent. Returns a short reference of what was created (for the admin page), may be empty. */
    String deliver(DeliveryPayload payload) throws DeliveryException;

    /** Checks that the server answers. Returns a short message. */
    String ping() throws DeliveryException;
}
