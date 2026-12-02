package com.example.chat_server.security;

import com.example.chat_server.exception.ApiException;
import com.example.chat_server.exception.ErrorCode;
import io.jsonwebtoken.*;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.security.Key;
import java.time.Instant;
import java.util.Date;

@Component
public class JwtTokenProvider {

    private static final Logger log = LoggerFactory.getLogger(JwtTokenProvider.class);

    // Kết quả của một access token hợp lệ: subject là user id
    public record AccessToken(String userId, Instant expiresAt) {}

    private final Key jwtSecret;
    private final long jwtExpirationInMs;

    public JwtTokenProvider(@Value("${app.jwt.secret}") String secret,
                            @Value("${app.jwt.expiration-ms}") long jwtExpirationInMs) {
        // hmacShaKeyFor throws WeakKeyException if the key is shorter than 256 bits
        this.jwtSecret = Keys.hmacShaKeyFor(Decoders.BASE64.decode(secret));
        this.jwtExpirationInMs = jwtExpirationInMs;
    }

    public long getExpirationSeconds() {
        return jwtExpirationInMs / 1000;
    }

    // Subject là user id (bất biến), dùng chung cho REST và Principal của STOMP
    public String generateToken(String userId) {
        Date now = new Date();
        return Jwts.builder()
                .setSubject(userId)
                .setIssuedAt(now)
                .setExpiration(new Date(now.getTime() + jwtExpirationInMs))
                .signWith(jwtSecret, SignatureAlgorithm.HS256)
                .compact();
    }

    // Ném ApiException 401 với mã TOKEN_EXPIRED (hết hạn) hoặc UNAUTHORIZED (sai chữ ký, sai định dạng)
    public AccessToken parse(String token) {
        try {
            Claims claims = Jwts.parserBuilder()
                    .setSigningKey(jwtSecret)
                    .build()
                    .parseClaimsJws(token)
                    .getBody();
            if (claims.getSubject() == null || claims.getExpiration() == null) {
                throw invalid();
            }
            return new AccessToken(claims.getSubject(), claims.getExpiration().toInstant());
        } catch (ExpiredJwtException e) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, ErrorCode.TOKEN_EXPIRED, "Access token has expired");
        } catch (JwtException | IllegalArgumentException e) {
            log.warn("Invalid JWT token: {}", e.getMessage());
            throw invalid();
        }
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, "Access token is invalid");
    }
}
