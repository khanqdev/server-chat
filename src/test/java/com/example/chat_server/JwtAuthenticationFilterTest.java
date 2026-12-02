package com.example.chat_server;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

import java.util.Date;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// M2-01-AC11, M2-02-AC11: không token / token rác / token hết hạn thì 401 UNAUTHORIZED
class JwtAuthenticationFilterTest extends IntegrationTestBase {

    @Value("${app.jwt.secret}") String secret;

    @Test
    void validTokenIsAccepted() throws Exception {
        mvc.perform(get("/api/v1/users/me").header("Authorization", bearer(user("An Nguyen"))))
                .andExpect(status().isOk());
    }

    @Test
    void missingGarbageAndExpiredTokensGet401() throws Exception {
        mvc.perform(get("/api/v1/users/me")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
        mvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer not-a-jwt"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));

        String expired = Jwts.builder().setSubject("someone")
                .setIssuedAt(new Date(System.currentTimeMillis() - 7_200_000))
                .setExpiration(new Date(System.currentTimeMillis() - 3_600_000))
                .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(secret)), SignatureAlgorithm.HS256).compact();
        // Token hết hạn trả TOKEN_EXPIRED để client biết cần refresh
        mvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + expired))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error.code").value("TOKEN_EXPIRED"));
    }
}
