package org.example.app.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OidcTest {
    static final String ISS = "http://kc.test/realms/econsent";
    static final ObjectMapper M = new ObjectMapper();
    static final KeyPair KEY = gen();
    static final KeyPair OTHER = gen();

    static KeyPair gen() {
        try { KeyPairGenerator g = KeyPairGenerator.getInstance("RSA"); g.initialize(2048); return g.generateKeyPair(); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    final AuthServiceTest.TestClock clock = new AuthServiceTest.TestClock();
    final OidcSettings settings = new OidcSettings(ISS, null, ISS, "econsent-app", "", "openid profile", OidcSettings.DEFAULT_ROLES_CLAIM,
            OidcSettings.defaultRoleMap(), "preferred_username", "name", Duration.ofSeconds(60));
    final JwtValidator validator = new JwtValidator(kid -> "k1".equals(kid) ? KEY.getPublic() : null, settings, clock);
    final InMemoryAuditStore auditStore = new InMemoryAuditStore();
    final AuditService audit = new AuditService(auditStore, clock);
    final OidcAuthenticator authn = new OidcAuthenticator(validator, settings, audit);

    ObjectNode claims() {
        long now = clock.now.getEpochSecond();
        ObjectNode c = M.createObjectNode();
        c.put("iss", ISS).put("sub", "sub-1").put("azp", "econsent-app").put("exp", now + 300).put("iat", now)
                .put("preferred_username", "dora").put("name", "Dr. Dora Doktor").put("sid", "sess-12345678");
        c.putObject("realm_access").putArray("roles").add("DOCTOR").add("offline_access");
        return c;
    }

    static String b64(byte[] b) { return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }

    static String sign(ObjectNode header, ObjectNode claims, KeyPair kp) {
        try {
            String h = b64(M.writeValueAsBytes(header)), p = b64(M.writeValueAsBytes(claims));
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initSign(kp.getPrivate());
            s.update((h + "." + p).getBytes(StandardCharsets.US_ASCII));
            return h + "." + p + "." + b64(s.sign());
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    static ObjectNode rs256(String kid) { return M.createObjectNode().put("alg", "RS256").put("typ", "JWT").put("kid", kid); }
    String token(ObjectNode c) { return sign(rs256("k1"), c, KEY); }
    void refused(String t, String contains) {
        JwtException e = assertThrows(JwtException.class, () -> validator.validate(t));
        assertTrue(e.getMessage().contains(contains), e.getMessage());
    }

    // ------------------------------------------------------------------ validator

    @Test void validTokenIsAccepted() {
        assertEquals("sub-1", validator.validate(token(claims())).path("sub").asText());
    }

    @Test void signatureFromAnotherKeyIsRefused() { refused(sign(rs256("k1"), claims(), OTHER), "signature"); }

    @Test void changedPayloadIsRefused() {
        String[] p = token(claims()).split("\\.");
        ObjectNode c = claims(); c.put("preferred_username", "admin");
        refused(p[0] + "." + b64(c.toString().getBytes(StandardCharsets.UTF_8)) + "." + p[2], "signature");
    }

    @Test void algorithmNoneAndHmacAreRefused() {
        ObjectNode none = M.createObjectNode().put("alg", "none").put("kid", "k1");
        refused(b64(none.toString().getBytes()) + "." + b64(claims().toString().getBytes()) + ".AAAA", "algorithm");
        ObjectNode hs = M.createObjectNode().put("alg", "HS256").put("kid", "k1");
        refused(b64(hs.toString().getBytes()) + "." + b64(claims().toString().getBytes()) + ".AAAA", "algorithm");
    }

    @Test void unknownKeyIdIsRefused() { refused(sign(rs256("zzz"), claims(), KEY), "unknown signing key"); }

    @Test void expiredAndNotYetValid() {
        ObjectNode c = claims(); c.put("exp", clock.now.getEpochSecond() - 61);
        refused(token(c), "expired");
        ObjectNode ok = claims(); ok.put("exp", clock.now.getEpochSecond() - 30);       // inside the 60 s clock skew
        assertDoesNotThrow(() -> validator.validate(token(ok)));
        ObjectNode n = claims(); n.put("nbf", clock.now.getEpochSecond() + 120);
        refused(token(n), "not valid yet");
        ObjectNode noExp = claims(); noExp.remove("exp");
        refused(token(noExp), "no expiry");
    }

    @Test void wrongIssuerIsRefused() { ObjectNode c = claims(); c.put("iss", "http://evil/realms/x"); refused(token(c), "issuer"); }

    @Test void audienceDefaultsToTheClientOfTheToken() {
        ObjectNode c = claims(); c.put("azp", "some-other-client");
        refused(token(c), "not meant for this application");
    }

    @Test void configuredAudienceMustBeInAud() {
        OidcSettings s = new OidcSettings(ISS, null, ISS, "econsent-app", "econsent-api", "openid", OidcSettings.DEFAULT_ROLES_CLAIM,
                OidcSettings.defaultRoleMap(), "preferred_username", "name", Duration.ofSeconds(60));
        JwtValidator v = new JwtValidator(kid -> KEY.getPublic(), s, clock);
        ObjectNode c = claims();
        assertThrows(JwtException.class, () -> v.validate(token(c)));
        c.putArray("aud").add("account").add("econsent-api");
        assertDoesNotThrow(() -> v.validate(token(c)));
        c.put("aud", "econsent-api");
        assertDoesNotThrow(() -> v.validate(token(c)));
        c.put("aud", "account");
        assertThrows(JwtException.class, () -> v.validate(token(c)));
    }

    @Test void malformedTokensAreRefused() {
        for (String t : new String[]{"", "a.b", "a.b.c.d", "..", "not a token", null}) assertThrows(JwtException.class, () -> validator.validate(t));
        refused("e30.e30.AAAA", "algorithm");
    }

    // ------------------------------------------------------------------ key source

    static String jwks(String kid, PublicKey k) {
        RSAPublicKey r = (RSAPublicKey) k;
        return "{\"keys\":[{\"kty\":\"RSA\",\"use\":\"sig\",\"kid\":\"" + kid + "\",\"alg\":\"RS256\",\"n\":\"" + b64(unsigned(r.getModulus().toByteArray()))
                + "\",\"e\":\"" + b64(unsigned(r.getPublicExponent().toByteArray())) + "\"},{\"kty\":\"EC\",\"kid\":\"ec\",\"crv\":\"P-256\",\"x\":\"AA\",\"y\":\"AA\"}]}";
    }

    static byte[] unsigned(byte[] b) { return b.length > 1 && b[0] == 0 ? java.util.Arrays.copyOfRange(b, 1, b.length) : b; }

    @Test void keySourceReadsJwksAndFindsTheKeyThroughDiscovery() {
        int[] calls = {0};
        HttpJwkSource src = new HttpJwkSource(ISS, null, url -> {
            calls[0]++;
            if (url.endsWith("/.well-known/openid-configuration")) return "{\"jwks_uri\":\"http://kc.test/certs\"}";
            assertEquals("http://kc.test/certs", url);
            return jwks("k1", KEY.getPublic());
        }, clock);
        PublicKey k = src.key("k1");
        assertEquals(KEY.getPublic(), k);
        assertEquals(KEY.getPublic(), src.key("k1"));
        assertEquals(2, calls[0], "discovery + jwks, then cached");
        assertNull(src.key("other"));                   // unknown: tries one refresh ... but not more often than every 30 s
        int after = calls[0];
        assertNull(src.key("other2"));
        assertEquals(after, calls[0], "no second download within 30 s");
        clock.advance(Duration.ofSeconds(31));
        assertNull(src.key("other3"));
        assertTrue(calls[0] > after);
    }

    @Test void keysAreReloadedAfterTenMinutes() {
        int[] n = {0};
        HttpJwkSource src = new HttpJwkSource(ISS, "http://kc.test/certs", url -> { n[0]++; return jwks("k1", KEY.getPublic()); }, clock);
        src.key("k1"); src.key("k1");
        assertEquals(1, n[0]);
        clock.advance(Duration.ofMinutes(11));
        src.key("k1");
        assertEquals(2, n[0]);
    }

    @Test void keyRotationIsPickedUp() {
        String[] doc = {jwks("old", KEY.getPublic())};
        HttpJwkSource src = new HttpJwkSource(ISS, "http://kc.test/certs", url -> doc[0], clock);
        assertNotNull(src.key("old"));
        doc[0] = jwks("new", OTHER.getPublic());
        clock.advance(Duration.ofSeconds(31));
        assertEquals(OTHER.getPublic(), src.key("new"));
    }

    @Test void unreachableProviderIsAJwtExceptionNotAServerError() {
        HttpJwkSource src = new HttpJwkSource(ISS, "http://kc.test/certs", url -> { throw new java.io.IOException("connection refused"); }, clock);
        assertThrows(JwtException.class, () -> src.key("k1"));
        JwtValidator v = new JwtValidator(src, settings, clock);
        assertTrue(new OidcAuthenticator(v, settings, audit).authenticate(token(claims()), null).isEmpty());
    }

    // ------------------------------------------------------------------ authenticator

    @Test void principalFromTokenWithRoleMapping() {
        CurrentUser.Principal p = authn.authenticate(token(claims()), "1.2.3.4").orElseThrow();
        assertEquals("dora", p.username());
        assertEquals("Dr. Dora Doktor", p.displayName());
        assertEquals("sub-1", p.userId());
        assertEquals(java.util.Set.of(Role.DOCTOR), p.roles(), "offline_access is not an application role");
        assertEquals("oidc", p.mode());
        assertNull(p.csrfToken());
    }

    @Test void severalRolesAndAlternativeNames() {
        ObjectNode c = claims();
        ((com.fasterxml.jackson.databind.node.ArrayNode) c.path("realm_access").path("roles")).add("econsent-admin").add("staff");
        assertEquals(java.util.Set.of(Role.DOCTOR, Role.ADMIN, Role.STAFF), authn.authenticate(token(c), null).orElseThrow().roles());
        ObjectNode d = claims(); d.remove("name"); d.remove("preferred_username"); d.put("email", "d@x.de");
        CurrentUser.Principal p = authn.authenticate(token(d), null).orElseThrow();
        assertEquals("d@x.de", p.username());
        assertEquals("d@x.de", p.displayName());
    }

    @Test void customRolesClaimAndMap() {
        OidcSettings s = new OidcSettings(ISS, null, ISS, "econsent-app", "", "openid", "groups", Map.of("/Klinik/Aufnahme", Role.STAFF),
                "preferred_username", "name", Duration.ofSeconds(60));
        OidcAuthenticator a = new OidcAuthenticator(new JwtValidator(kid -> KEY.getPublic(), s, clock), s, audit);
        ObjectNode c = claims(); c.putArray("groups").add("/Klinik/Aufnahme").add("/Klinik/Sonstige");
        assertEquals(java.util.Set.of(Role.STAFF), a.authenticate(token(c), null).orElseThrow().roles());
    }

    @Test void tokenWithoutApplicationRoleGivesAPersonWithNoRights() {
        ObjectNode c = claims(); ((com.fasterxml.jackson.databind.node.ArrayNode) c.path("realm_access").path("roles")).removeAll();
        assertTrue(authn.authenticate(token(c), null).orElseThrow().roles().isEmpty());
    }

    @Test void invalidTokenGivesNoPerson() {
        assertTrue(authn.authenticate("garbage", null).isEmpty());
        assertTrue(authn.authenticate(null, null).isEmpty());
        assertTrue(authn.authenticate(sign(rs256("k1"), claims(), OTHER), null).isEmpty());
    }

    @Test void oneLoginLinePerIdentityProviderSession() {
        authn.authenticate(token(claims()), "1.1.1.1"); authn.authenticate(token(claims()), "1.1.1.1");
        assertEquals(1L, auditStore.count(new AuditStore.Query(null, null, "dora", "auth.login", "SUCCESS", 10, 0)));
        ObjectNode c = claims(); c.put("sid", "another-session");
        authn.authenticate(token(c), null);
        assertEquals(2L, auditStore.count(new AuditStore.Query(null, null, "dora", "auth.login", "SUCCESS", 10, 0)));
    }

    // ------------------------------------------------------------------ gate in oidc mode

    final AuthSettings oidcMode = new AuthSettings("oidc", 5, Duration.ofMinutes(15), Duration.ofMinutes(30), Duration.ofHours(12), false, null, 1000);
    final AuthService local = new AuthService(new InMemoryUserStore(), new InMemoryAuthSessionStore(), audit, new PasswordHasher(1000), oidcMode, clock);
    final RequestGate gate = new RequestGate(oidcMode, local, new AccessRules(), audit, authn);

    ObjectNode withRoles(String... roles) {
        ObjectNode c = claims();
        com.fasterxml.jackson.databind.node.ArrayNode arr = ((ObjectNode) c.get("realm_access")).putArray("roles");
        for (String r : roles) arr.add(r);
        return c;
    }

    @Test void gateNeedsABearerToken() {
        assertEquals(401, gate.check("GET", "/consents", null, null, null, null).status());
        assertEquals(401, gate.check("GET", "/consents", null, null, "garbage", null).status());
        assertTrue(gate.check("GET", "/auth/config", null, null, null, null).allowed());
        assertTrue(gate.check("GET", "/sessions/s1/form", null, null, null, null).allowed(), "tablet stays open");
    }

    @Test void gateAppliesRolesFromTheTokenAndNeedsNoCsrfToken() {
        String doctor = token(withRoles("DOCTOR"));
        assertTrue(gate.check("POST", "/consents/c1/countersignature", null, null, doctor, null).allowed());
        assertEquals(403, gate.check("POST", "/sessions", null, null, doctor, null).status());
        assertEquals(403, gate.check("GET", "/admin/audit", null, null, doctor, null).status());
        String auditor = token(withRoles("auditor"));
        assertTrue(gate.check("GET", "/admin/audit", null, null, auditor, null).allowed());
        assertEquals(403, gate.check("POST", "/consents/c1/countersignature", null, null, auditor, null).status());
        String none = token(withRoles("offline_access"));
        assertEquals(403, gate.check("GET", "/consents", null, null, none, null).status());
        assertTrue(gate.check("GET", "/auth/me", null, null, none, null).allowed());
    }

    @Test void cookiesAreNotAcceptedInOidcMode() {
        assertEquals(401, gate.check("GET", "/consents", "some-cookie", null, null, null).status());
    }

    @Test void userAdministrationAndPasswordsBelongToKeycloak() {
        String admin = token(withRoles("ADMIN"));
        assertEquals(404, gate.check("GET", "/admin/users", null, null, admin, null).status());
        assertEquals(404, gate.check("POST", "/admin/users", null, null, admin, null).status());
        assertEquals(404, gate.check("POST", "/auth/password", null, null, admin, null).status());
        assertTrue(gate.check("GET", "/admin/audit", null, null, admin, null).allowed());
    }

    @Test void expiredTokenIsA401() {
        String t = token(withRoles("ADMIN"));
        clock.advance(Duration.ofMinutes(10));
        assertEquals(401, gate.check("GET", "/admin/audit", null, null, t, null).status());
    }
}
