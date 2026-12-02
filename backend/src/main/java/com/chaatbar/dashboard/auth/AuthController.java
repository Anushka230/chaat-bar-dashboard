package com.chaatbar.dashboard.auth;

import com.chaatbar.dashboard.AppProps;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private static final Logger log = LoggerFactory.getLogger(AuthController.class);
    private static final int MAX_FAILURES = 8;
    private static final long WINDOW_MS = 15 * 60_000L;

    public record LoginRequest(@NotBlank String email, @NotBlank String password) {}
    public record PasswordRequest(@NotBlank String currentPassword, @NotBlank @Size(min = 10, max = 100) String newPassword) {}

    private final JdbcTemplate jdbc; private final PasswordEncoder encoder; private final JwtService jwt; private final AppProps props;
    private final Map<String, Deque<Long>> failures = new ConcurrentHashMap<>();

    public AuthController(JdbcTemplate jdbc, PasswordEncoder encoder, JwtService jwt, AppProps props) { this.jdbc = jdbc; this.encoder = encoder; this.jwt = jwt; this.props = props; }

    /** Creates the owner account on first start from OWNER_EMAIL / OWNER_PASSWORD (set as environment variables, never committed). */
    @EventListener(ApplicationReadyEvent.class)
    public void seedOwner() {
        String email = props.ownerEmail().trim().toLowerCase(), pw = props.ownerPassword();
        if (email.isEmpty() || pw.isEmpty()) {
            Integer n = jdbc.queryForObject("SELECT count(*) FROM owner_users", Integer.class);
            if (n == null || n == 0) log.warn("No owner account exists. Set OWNER_EMAIL and OWNER_PASSWORD and restart to create one.");
            return;
        }
        if (pw.length() < 10) throw new IllegalStateException("OWNER_PASSWORD must be at least 10 characters");
        Integer n = jdbc.queryForObject("SELECT count(*) FROM owner_users WHERE email = ?", Integer.class, email);
        if (n != null && n > 0) {
            if (props.ownerReset()) { jdbc.update("UPDATE owner_users SET password_hash = ? WHERE email = ?", encoder.encode(pw), email); log.info("Owner password was reset from the environment (OWNER_RESET=true)."); }
            return;
        }
        jdbc.update("INSERT INTO owner_users(email, password_hash, display_name) VALUES (?, ?, ?)", email, encoder.encode(pw), "Owner");
        log.info("Owner account created for {}", email);
    }

    @PostMapping("/login")
    public Map<String, Object> login(@Valid @RequestBody LoginRequest body, HttpServletRequest req) {
        String email = body.email().trim().toLowerCase(), key = req.getRemoteAddr() + "|" + email;
        throttle(key);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, password_hash, display_name FROM owner_users WHERE email = ?", email);
        // same work and same message whether the e-mail or the password is wrong, so accounts cannot be enumerated
        String hash = rows.isEmpty() ? encoder.encode("not-a-real-password") : (String) rows.get(0).get("password_hash");
        boolean ok = encoder.matches(body.password(), hash) && !rows.isEmpty();
        if (!ok) { failures.computeIfAbsent(key, k -> new ArrayDeque<>()).add(System.currentTimeMillis()); throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Incorrect e-mail or password"); }
        failures.remove(key);
        long id = ((Number) rows.get(0).get("id")).longValue();
        jdbc.update("UPDATE owner_users SET last_login_at = now() WHERE id = ?", id);
        JwtService.Issued t = jwt.issue(id, email);
        return Map.of("token", t.token(), "expiresAt", t.expiresAt().toString(), "user", Map.of("email", email, "name", rows.get(0).get("display_name")));
    }

    @GetMapping("/me")
    public Map<String, Object> me(Authentication auth) { return Map.of("email", auth.getName()); }

    @PostMapping("/password")
    public Map<String, Object> changePassword(@Valid @RequestBody PasswordRequest body, Authentication auth) {
        String hash = jdbc.queryForObject("SELECT password_hash FROM owner_users WHERE email = ?", String.class, auth.getName());
        if (!encoder.matches(body.currentPassword(), hash)) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Current password is incorrect");
        jdbc.update("UPDATE owner_users SET password_hash = ? WHERE email = ?", encoder.encode(body.newPassword()), auth.getName());
        return Map.of("changed", true);
    }

    private void throttle(String key) {
        Deque<Long> q = failures.get(key); if (q == null) return;
        long cutoff = System.currentTimeMillis() - WINDOW_MS;
        synchronized (q) { while (!q.isEmpty() && q.peekFirst() < cutoff) q.pollFirst(); if (q.size() >= MAX_FAILURES) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many failed attempts. Try again in 15 minutes."); }
        if (failures.size() > 5000) failures.entrySet().removeIf(e -> e.getValue().isEmpty());
    }

    @SuppressWarnings("unused") private static Instant now() { return Instant.now(); }
}
