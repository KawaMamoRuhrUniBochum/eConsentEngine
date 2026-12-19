package org.example.app.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Clock;
import java.util.Base64;

/**
 * Checks an access token of the identity provider: format, algorithm (RS256 only, never "none" or HS256), signature with the
 * key of the issuer, issuer, audience, expiry, not-before. Returns the claims; anything wrong throws {@link JwtException}.
 */
public class JwtValidator {
    private final JwkSource keys;
    private final OidcSettings settings;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper();

    public JwtValidator(JwkSource keys, OidcSettings settings, Clock clock) {
        this.keys = keys;
        this.settings = settings;
        this.clock = clock;
    }

    public JsonNode validate(String token) {
        if (token == null) throw new JwtException("no token");
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) throw new JwtException("not a signed JWT");
        JsonNode header;
        JsonNode claims;
        byte[] signature;
        try {
            Base64.Decoder d = Base64.getUrlDecoder();
            header = mapper.readTree(d.decode(parts[0]));
            claims = mapper.readTree(d.decode(parts[1]));
            signature = d.decode(parts[2]);
        } catch (Exception e) {
            throw new JwtException("token is not readable", e);
        }
        if (!"RS256".equals(header.path("alg").asText())) throw new JwtException("algorithm not allowed: " + header.path("alg").asText());
        PublicKey key = keys.key(header.path("kid").asText(null));
        if (key == null) throw new JwtException("unknown signing key " + header.path("kid").asText());
        try {
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initVerify(key);
            sig.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            if (!sig.verify(signature)) throw new JwtException("signature is wrong");
        } catch (JwtException e) {
            throw e;
        } catch (Exception e) {
            throw new JwtException("signature could not be checked", e);
        }
        long now = clock.instant().getEpochSecond();
        long skew = settings.clockSkew().toSeconds();
        if (!settings.issuerUri().equals(claims.path("iss").asText())) throw new JwtException("wrong issuer: " + claims.path("iss").asText());
        if (!claims.path("exp").isNumber()) throw new JwtException("no expiry");
        if (now - skew >= claims.path("exp").asLong()) throw new JwtException("token expired");
        if (claims.path("nbf").isNumber() && now + skew < claims.path("nbf").asLong()) throw new JwtException("token not valid yet");
        if (!audienceOk(claims)) throw new JwtException("token is not meant for this application");
        if (claims.path("sub").asText("").isBlank()) throw new JwtException("no subject");
        return claims;
    }

    /** With an audience configured it must be in aud; otherwise the client that asked for the token (azp) must be ours. */
    private boolean audienceOk(JsonNode c) {
        String wanted = settings.audience();
        if (wanted != null && !wanted.isBlank()) {
            JsonNode aud = c.path("aud");
            if (aud.isTextual()) return wanted.equals(aud.asText());
            for (JsonNode a : aud) if (wanted.equals(a.asText())) return true;
            return false;
        }
        return settings.clientId().equals(c.path("azp").asText());
    }
}
