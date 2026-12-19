package org.example.app.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Reads the JWKS document of the identity provider (RSA keys only) and keeps it for a while. An unknown kid triggers one new
 * download, but never more often than every 30 seconds, so a stream of forged tokens cannot make the server hammer Keycloak.
 * The jwks address is given, or found through the discovery document of the issuer.
 */
public class HttpJwkSource implements JwkSource {
    private static final Duration MAX_AGE = Duration.ofMinutes(10);
    private static final Duration MIN_REFRESH = Duration.ofSeconds(30);

    /** Fetches a URL and returns the body; replaced in tests. */
    public interface Fetcher { String get(String url) throws Exception; }

    private final Supplier<String> jwksUri;
    private final Fetcher fetcher;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper();
    private Map<String, PublicKey> keys = Map.of();
    private Instant loadedAt = Instant.MIN;
    private Instant lastAttempt = Instant.MIN;

    public HttpJwkSource(String issuerUri, String configuredJwksUri, Fetcher fetcher, Clock clock) {
        this.fetcher = fetcher;
        this.clock = clock;
        this.jwksUri = () -> configuredJwksUri != null && !configuredJwksUri.isBlank() ? configuredJwksUri : discover(issuerUri);
    }

    public static Fetcher defaultFetcher(Duration timeout) {
        HttpClient client = HttpClient.newBuilder().connectTimeout(timeout).build();
        return url -> {
            HttpResponse<String> r = client.send(HttpRequest.newBuilder(URI.create(url)).timeout(timeout).header("Accept", "application/json").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) throw new IllegalStateException("HTTP " + r.statusCode() + " from " + url);
            return r.body();
        };
    }

    @Override
    public synchronized PublicKey key(String kid) {
        Instant now = clock.instant();
        PublicKey k = keys.get(kid == null ? "" : kid);
        boolean fresh = Duration.between(loadedAt, now).compareTo(MAX_AGE) < 0;
        if (k != null && fresh) return k;
        if (Duration.between(lastAttempt, now).compareTo(MIN_REFRESH) < 0) return k;   // use what we have
        lastAttempt = now;
        try {
            keys = load();
            loadedAt = now;
        } catch (Exception e) {
            throw new JwtException("Could not read the signing keys from the identity provider: " + e.getMessage(), e);
        }
        return keys.get(kid == null ? "" : kid);
    }

    private Map<String, PublicKey> load() throws Exception {
        JsonNode doc = mapper.readTree(fetcher.get(jwksUri.get()));
        Map<String, PublicKey> m = new HashMap<>();
        KeyFactory kf = KeyFactory.getInstance("RSA");
        for (JsonNode k : doc.path("keys")) {
            if (!"RSA".equals(k.path("kty").asText()) || (k.has("use") && !"sig".equals(k.path("use").asText()))) continue;
            BigInteger n = new BigInteger(1, Base64.getUrlDecoder().decode(k.path("n").asText()));
            BigInteger e = new BigInteger(1, Base64.getUrlDecoder().decode(k.path("e").asText()));
            m.put(k.path("kid").asText(""), kf.generatePublic(new RSAPublicKeySpec(n, e)));
        }
        return m;
    }

    private String discover(String issuer) {
        try {
            String base = issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer;
            JsonNode d = mapper.readTree(fetcher.get(base + "/.well-known/openid-configuration"));
            String uri = d.path("jwks_uri").asText("");
            if (uri.isBlank()) throw new IllegalStateException("no jwks_uri in the discovery document");
            return uri;
        } catch (Exception e) {
            throw new JwtException("OpenID discovery failed for " + issuer + ": " + e.getMessage(), e);
        }
    }
}
