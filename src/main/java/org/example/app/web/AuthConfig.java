package org.example.app.web;

import org.example.app.auth.AccessRules;
import org.example.app.auth.AuditService;
import org.example.app.auth.AuthService;
import org.example.app.auth.AuthSettings;
import org.example.app.auth.PasswordHasher;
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
            case AuthSettings.OIDC -> throw new IllegalStateException("econsent.auth.mode=oidc (Keycloak) is not available yet. Use local or off.");
            default -> throw new IllegalStateException("econsent.auth.mode must be local or off, got: " + mode);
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
    RequestGate requestGate(AuthSettings settings, AuthService auth, AuditService audit) {
        return new RequestGate(settings, auth, new AccessRules(), audit);
    }

    /** First start: creates the administrator "admin" when there is no user at all. */
    @Bean
    ApplicationRunner bootstrapAdmin(AuthService auth, AuthSettings settings) {
        return args -> {
            if (!AuthSettings.LOCAL.equals(settings.mode())) return;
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
