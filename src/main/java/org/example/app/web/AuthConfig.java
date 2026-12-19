package org.example.app.web;

import org.example.app.auth.AccessRules;
import org.example.app.auth.AuditService;
import org.example.app.auth.AuthService;
import org.example.app.auth.AuthSettings;
import org.example.app.auth.HttpJwkSource;
import org.example.app.auth.JwtValidator;
import org.example.app.auth.OidcAuthenticator;
import org.example.app.auth.OidcHolder;
import org.example.app.auth.OidcSettings;
import org.example.app.auth.PasswordHasher;
import org.example.app.auth.Role;
import org.example.app.auth.RequestGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

/** econsent.auth.*: login mode and the objects behind it. */
@Configuration
public class AuthConfig {
    private static final Logger logger = LoggerFactory.getLogger(AuthConfig.class);

    @Bean
    AuthSettings authSettings(@Value("${econsent.auth.mode:local}") String mode,
                              @Value("${econsent.auth.max-failed-logins:5}") int maxFailed,
                              @Value("${econsent.auth.lock-minutes:15}") int lockMinutes,
                              @Value("${econsent.auth.idle-timeout-minutes:30}") int idleMinutes,
                              @Value("${econsent.auth.absolute-timeout-hours:12}") int absoluteHours,
                              @Value("${econsent.auth.secure-cookie:false}") boolean secureCookie,
                              @Value("${econsent.auth.initial-admin-password:}") String initialAdminPassword,
                              @Value("${econsent.auth.pbkdf2-iterations:" + PasswordHasher.DEFAULT_ITERATIONS + "}") int iterations,
                              @Value("${server.address:}") String serverAddress) {
        String m = mode == null ? "" : mode.trim().toLowerCase(Locale.ROOT);
        switch (m) {
            case AuthSettings.LOCAL -> { }
            case AuthSettings.OFF -> {
                Set<String> local = Set.of("127.0.0.1", "localhost", "::1", "[::1]");
                if (!serverAddress.isBlank() && !local.contains(serverAddress.trim())) {
                    throw new IllegalStateException("econsent.auth.mode=off is only allowed while server.address is a loopback address (now: "
                            + serverAddress + "). Anyone who can reach the server would see all patient data.");
                }
                logger.warn("""

                        ####################################################################
                        #  econsent.auth.mode=off : THERE IS NO LOGIN. Every request is    #
                        #  treated as an administrator. Only for development and tests.   #
                        ####################################################################""");
            }
            case AuthSettings.OIDC -> { }
            default -> throw new IllegalStateException("econsent.auth.mode must be local, oidc or off, got: " + mode);
        }
        return new AuthSettings(m, Math.max(1, maxFailed), Duration.ofMinutes(Math.max(1, lockMinutes)), Duration.ofMinutes(Math.max(1, idleMinutes)),
                Duration.ofHours(Math.max(1, absoluteHours)), secureCookie, initialAdminPassword, Math.max(1000, iterations));
    }

    @Bean
    AuditService auditService(Stores stores, Clock clock) { return new AuditService(stores.audit(), clock); }

    @Bean
    AuthService authService(Stores stores, AuditService audit, AuthSettings settings, Clock clock) {
        return new AuthService(stores.users(), stores.authSessions(), audit, new PasswordHasher(settings.pbkdf2Iterations()), settings, clock);
    }

    @Bean
    RequestGate requestGate(AuthSettings settings, AuthService auth, AuditService audit, OidcHolder oidc) {
        return new RequestGate(settings, auth, new AccessRules(), audit, oidc.authenticator());
    }

    /** econsent.auth.oidc.*: only read when the mode is oidc. */
    @Bean
    OidcHolder oidcHolder(AuthSettings settings, AuditService audit, Clock clock,
                          @Value("${econsent.auth.oidc.issuer-uri:}") String issuerUri,
                          @Value("${econsent.auth.oidc.jwks-uri:}") String jwksUri,
                          @Value("${econsent.auth.oidc.authority:}") String authority,
                          @Value("${econsent.auth.oidc.client-id:econsent-app}") String clientId,
                          @Value("${econsent.auth.oidc.audience:}") String audience,
                          @Value("${econsent.auth.oidc.scope:openid profile}") String scope,
                          @Value("${econsent.auth.oidc.roles-claim:" + OidcSettings.DEFAULT_ROLES_CLAIM + "}") String rolesClaim,
                          @Value("${econsent.auth.oidc.role-map:}") String roleMap,
                          @Value("${econsent.auth.oidc.username-claim:preferred_username}") String usernameClaim,
                          @Value("${econsent.auth.oidc.name-claim:name}") String nameClaim,
                          @Value("${econsent.auth.oidc.clock-skew-seconds:60}") int skewSeconds,
                          @Value("${econsent.auth.oidc.http-timeout-seconds:5}") int timeoutSeconds) {
        if (!AuthSettings.OIDC.equals(settings.mode())) return new OidcHolder(null, null);
        if (issuerUri.isBlank()) {
            throw new IllegalStateException("econsent.auth.mode=oidc needs econsent.auth.oidc.issuer-uri, e.g. http://localhost:8180/realms/econsent");
        }
        String issuer = issuerUri.trim();
        java.util.Map<String, Role> map = OidcSettings.defaultRoleMap();
        for (String pair : roleMap.split(",")) {          // keycloakRole=ROLE, e.g. Aufnahme=STAFF
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && !kv[0].isBlank()) {
                try { map.put(kv[0].trim(), Role.valueOf(kv[1].trim().toUpperCase(Locale.ROOT))); }
                catch (IllegalArgumentException e) { throw new IllegalStateException("econsent.auth.oidc.role-map: unknown role " + kv[1]); }
            }
        }
        OidcSettings os = new OidcSettings(issuer, jwksUri.isBlank() ? null : jwksUri.trim(), authority.isBlank() ? issuer : authority.trim(), clientId.trim(),
                audience.trim(), scope.trim(), rolesClaim.trim(), map, usernameClaim.trim(), nameClaim.trim(), Duration.ofSeconds(Math.max(0, skewSeconds)));
        HttpJwkSource keys = new HttpJwkSource(issuer, os.jwksUri(), HttpJwkSource.defaultFetcher(Duration.ofSeconds(Math.max(1, timeoutSeconds))), clock);
        logger.info("Login through Keycloak/OIDC: issuer {}, client {}", issuer, clientId);
        return new OidcHolder(os, new OidcAuthenticator(new JwtValidator(keys, os, clock), os, audit));
    }

    /** First start: creates the administrator "admin" when there is no user at all. */
    @Bean
    ApplicationRunner bootstrapAdmin(AuthService auth, AuthSettings settings) {
        return args -> {
            if (!AuthSettings.LOCAL.equals(settings.mode())) return;   // with oidc the users live in Keycloak
            String pw = auth.bootstrapAdmin(settings.initialAdminPassword());
            if (pw == null) return;
            boolean generated = settings.initialAdminPassword() == null || settings.initialAdminPassword().isBlank();
            logger.warn("""

                    ====================================================================
                    First administrator created.   user name: admin
                    {}
                    You must change the password at the first login.
                    ====================================================================""",
                    generated ? "password: " + pw + "   (shown only once)" : "password: the value of econsent.auth.initial-admin-password");
        };
    }
}
