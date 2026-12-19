package org.example.app.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.example.app.auth.AuthService;
import org.example.app.auth.AuthSettings;
import org.example.app.auth.CurrentUser;
import org.example.app.auth.OidcHolder;
import org.example.app.auth.RequestGate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;

/** Sign in, sign out, who am I, change own password. The filter has already checked the CSRF token of the state-changing calls. */
@RestController
@RequestMapping("/auth")
public class AuthController {
    private final AuthService auth;
    private final AuthSettings settings;
    private final OidcHolder oidc;

    public AuthController(AuthService auth, AuthSettings settings, OidcHolder oidc) {
        this.auth = auth;
        this.settings = settings;
        this.oidc = oidc;
    }

    /** Public: the app asks this first, to know whether to show its own login form or to go to Keycloak. */
    @GetMapping("/config")
    public AuthDtos.AuthConfigDto config() {
        if (!oidc.active()) return new AuthDtos.AuthConfigDto(settings.mode(), null);
        var s = oidc.settings();
        return new AuthDtos.AuthConfigDto(settings.mode(), new AuthDtos.OidcDto(s.authority(), s.clientId(), s.scope()));
    }

    @PostMapping("/login")
    public AuthDtos.MeDto login(@RequestBody AuthDtos.LoginRequest body, HttpServletRequest req, HttpServletResponse res) {
        if (AuthSettings.OFF.equals(settings.mode())) return me();
        if (AuthSettings.OIDC.equals(settings.mode())) throw new IllegalArgumentException("The login is done at Keycloak (econsent.auth.mode=oidc).");
        AuthService.Login l = auth.login(body.username(), body.password(), req.getRemoteAddr());
        res.addHeader(HttpHeaders.SET_COOKIE, cookie(l.token(), settings.absoluteTimeout()).toString());
        return dto(l.principal());
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@CookieValue(name = RequestGate.COOKIE, required = false) String token, HttpServletRequest req,
                                       HttpServletResponse res) {
        auth.logout(token, req.getRemoteAddr());
        res.addHeader(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    public AuthDtos.MeDto me() { return dto(CurrentUser.get()); }

    @PostMapping("/password")
    public ResponseEntity<Void> password(@RequestBody AuthDtos.PasswordChangeRequest body,
                                         @CookieValue(name = RequestGate.COOKIE, required = false) String token, HttpServletRequest req) {
        CurrentUser.Principal p = CurrentUser.get();
        if (AuthSettings.OFF.equals(settings.mode())) throw new IllegalArgumentException("The login is switched off (econsent.auth.mode=off).");
        auth.changeOwnPassword(p.userId(), body.oldPassword(), body.newPassword(), AuthService.tokenHash(token), req.getRemoteAddr());
        return ResponseEntity.noContent().build();
    }

    private ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(RequestGate.COOKIE, value).httpOnly(true).secure(settings.secureCookie()).sameSite("Strict")
                .path("/").maxAge(maxAge).build();
    }

    private static AuthDtos.MeDto dto(CurrentUser.Principal p) {
        return new AuthDtos.MeDto(p.username(), p.displayName(), p.roles().stream().map(Enum::name).sorted().toList(), p.csrfToken(),
                p.mustChangePassword(), p.mode());
    }
}
