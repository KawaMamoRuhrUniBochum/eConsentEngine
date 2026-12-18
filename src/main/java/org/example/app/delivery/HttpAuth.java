package org.example.app.delivery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

/**
 * How requests to a target authenticate: none, HTTP basic, a fixed bearer token, or OAuth2 client credentials
 * (for a Keycloak in front of the server; the token is fetched when needed and cached until shortly before it expires).
 */
public final class HttpAuth {

    public enum Type { NONE, BASIC, BEARER, OAUTH2 }

    private final Type type;
    private final String username, password, token, tokenUrl, clientId, clientSecret, scope;
    private final HttpClient client;
    private final Clock clock;
    private final Duration timeout;
    private String cached;
    private Instant cachedUntil = Instant.MIN;

    private HttpAuth(Type type, String username, String password, String token, String tokenUrl, String clientId,
                     String clientSecret, String scope, HttpClient client, Clock clock, Duration timeout) {
        this.type = type; this.username = username; this.password = password; this.token = token; this.tokenUrl = tokenUrl;
        this.clientId = clientId; this.clientSecret = clientSecret; this.scope = scope; this.client = client; this.clock = clock; this.timeout = timeout;
    }

    public static HttpAuth none() { return new HttpAuth(Type.NONE, null, null, null, null, null, null, null, null, Clock.systemUTC(), Duration.ofSeconds(10)); }

    /** @throws IllegalArgumentException when the type needs a value that is blank */
    public static HttpAuth of(String type, String username, String password, String token, String tokenUrl,
                              String clientId, String clientSecret, String scope, HttpClient client, Clock clock, Duration timeout) {
        Type t;
        try { t = Type.valueOf((type == null || type.isBlank() ? "none" : type.trim()).toUpperCase(java.util.Locale.ROOT)); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("auth type must be none, basic, bearer or oauth2, got: " + type); }
        switch (t) {
            case BASIC -> { need(username, "username"); need(password, "password"); }
            case BEARER -> need(token, "token");
            case OAUTH2 -> { need(tokenUrl, "token-url"); need(clientId, "client-id"); need(clientSecret, "client-secret"); }
            default -> { }
        }
        return new HttpAuth(t, username, password, token, tokenUrl, clientId, clientSecret, scope, client, clock, timeout);
    }

    private static void need(String v, String name) {
        if (v == null || v.isBlank()) throw new IllegalArgumentException("auth." + name + " is required for this auth type");
    }

    public Type type() { return type; }

    /** Adds the Authorization header (if any). */
    public void apply(HttpRequest.Builder request) throws DeliveryException {
        switch (type) {
            case BASIC -> request.header("Authorization", "Basic " + Base64.getEncoder()
                    .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8)));
            case BEARER -> request.header("Authorization", "Bearer " + token);
            case OAUTH2 -> request.header("Authorization", "Bearer " + accessToken());
            default -> { }
        }
    }

    private synchronized String accessToken() throws DeliveryException {
        if (cached != null && clock.instant().isBefore(cachedUntil)) return cached;
        StringBuilder form = new StringBuilder("grant_type=client_credentials");
        form.append("&client_id=").append(enc(clientId)).append("&client_secret=").append(enc(clientSecret));
        if (scope != null && !scope.isBlank()) form.append("&scope=").append(enc(scope));
        HttpRequest req = HttpRequest.newBuilder(URI.create(tokenUrl)).timeout(timeout)
                .header("Content-Type", "application/x-www-form-urlencoded").header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(form.toString())).build();
        try {
            HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                throw new DeliveryException("The token server answered " + res.statusCode() + " (check client id and secret)",
                        res.statusCode() >= 500 || res.statusCode() == 429);
            }
            JsonNode json = new ObjectMapper().readTree(res.body());
            String access = json.path("access_token").asText("");
            if (access.isEmpty()) throw new DeliveryException("The token server sent no access_token", false);
            long seconds = json.path("expires_in").asLong(60);
            cached = access;
            cachedUntil = clock.instant().plusSeconds(Math.max(5, seconds - 30));
            return cached;
        } catch (IOException e) {
            throw new DeliveryException("The token server cannot be reached: " + e.getMessage(), true, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DeliveryException("Interrupted", true, e);
        }
    }

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }
}
