package com.chaatbar.dashboard.auth;

import com.chaatbar.dashboard.AppProps;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;

/** Issues and verifies the owner's session token (HS256). The signing secret exists only in the backend environment. */
@Service
public class JwtService {
    private final SecretKey key;
    private final long ttlSeconds;

    public JwtService(AppProps props) {
        String secret = props.jwtSecret();
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32)
            throw new IllegalStateException("JWT_SECRET must be set to a random value of at least 32 characters");
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.ttlSeconds = props.jwtTtlHours() * 3600L;
    }

    public record Issued(String token, Instant expiresAt) {}

    public Issued issue(long userId, String email) {
        Instant now = Instant.now(), exp = now.plusSeconds(ttlSeconds);
        String token = Jwts.builder().subject(email).claim("uid", userId).issuedAt(Date.from(now)).expiration(Date.from(exp)).signWith(key).compact();
        return new Issued(token, exp);
    }

    /** @return the owner's email if the token is valid and not expired */
    public Optional<String> verify(String token) {
        try {
            Claims c = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
            return Optional.ofNullable(c.getSubject());
        } catch (JwtException | IllegalArgumentException e) { return Optional.empty(); }
    }
}
