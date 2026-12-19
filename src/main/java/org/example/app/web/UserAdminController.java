package org.example.app.web;

import jakarta.servlet.http.HttpServletRequest;
import org.example.app.auth.AppUser;
import org.example.app.auth.AuthService;
import org.example.app.auth.CurrentUser;
import org.example.app.auth.Role;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** User administration (role ADMIN, checked by the filter). */
@RestController
@RequestMapping("/admin/users")
public class UserAdminController {
    private final AuthService auth;
    private final Clock clock;

    public UserAdminController(AuthService auth, Clock clock) {
        this.auth = auth;
        this.clock = clock;
    }

    @GetMapping
    public List<AuthDtos.UserDto> list() { return auth.listUsers().stream().map(u -> AuthDtos.UserDto.of(u, clock)).toList(); }

    @PostMapping
    public ResponseEntity<AuthDtos.UserDto> create(@RequestBody AuthDtos.CreateUserRequest b, HttpServletRequest req) {
        AppUser u = auth.createUser(actor(), b.username(), b.displayName(), roles(b.roles()), b.password(),
                b.mustChangePassword() == null || b.mustChangePassword(), req.getRemoteAddr());
        return ResponseEntity.status(HttpStatus.CREATED).body(AuthDtos.UserDto.of(u, clock));
    }

    @PutMapping("/{id}")
    public AuthDtos.UserDto update(@PathVariable("id") String id, @RequestBody AuthDtos.UpdateUserRequest b, HttpServletRequest req) {
        AppUser u = auth.updateUser(actor(), CurrentUser.get().userId(), id, b.displayName(), roles(b.roles()),
                b.enabled() == null || b.enabled(), req.getRemoteAddr());
        return AuthDtos.UserDto.of(u, clock);
    }

    @PostMapping("/{id}/password")
    public ResponseEntity<Void> resetPassword(@PathVariable("id") String id, @RequestBody AuthDtos.ResetPasswordRequest b, HttpServletRequest req) {
        auth.resetPassword(actor(), id, b.password(), req.getRemoteAddr());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/unlock")
    public ResponseEntity<Void> unlock(@PathVariable("id") String id, HttpServletRequest req) {
        auth.unlock(actor(), id, req.getRemoteAddr());
        return ResponseEntity.noContent().build();
    }

    private static String actor() { return CurrentUser.get().username(); }

    private static Set<Role> roles(List<String> names) {
        Set<Role> r = EnumSet.noneOf(Role.class);
        if (names != null) for (String n : names) {
            try { r.add(Role.valueOf(n.trim().toUpperCase())); }
            catch (IllegalArgumentException e) { throw new IllegalArgumentException("Unknown role: " + n); }
        }
        return r;
    }
}
