package com.sentinelpay.payment.security;

import com.sentinelpay.payment.exception.GlobalExceptionHandler;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = SecurityConfigTest.TestPaymentEndpoint.class)
@Import({
        SecurityConfig.class,
        JwtAuthenticationFilter.class,
        JwtTokenValidator.class,
        CorrelationIdFilter.class,
        GlobalExceptionHandler.class,
        SecurityConfigTest.TestPaymentEndpoint.class
})
@TestPropertySource(properties = {
        "jwt.secret=my-super-secret-jwt-key-that-should-be-at-least-256-bits-long-for-hs256"
})
class SecurityConfigTest {

    private static final String SECRET = "my-super-secret-jwt-key-that-should-be-at-least-256-bits-long-for-hs256";
    private final SecretKey signingKey = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));

    @Autowired
    private MockMvc mockMvc;

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = {
            DataSourceAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class
    })
    static class TestApplication {
    }

    @RestController
    @RequestMapping("/api/v1/payments")
    static class TestPaymentEndpoint {

        @GetMapping("/me")
        public String currentPrincipal(Authentication authentication) {
            return authentication.getName();
        }

        @PostMapping("/admin-only")
        @PreAuthorize("hasRole('ADMIN')")
        public String adminAction() {
            return "refund-allowed";
        }
    }

    @Test
    void requestWithoutToken_returns401ApiErrorWithCorrelationId() throws Exception {
        mockMvc.perform(get("/api/v1/payments/me")
                        .header("X-Correlation-Id", "corr-401-test"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-Correlation-Id", "corr-401-test"))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"))
                .andExpect(jsonPath("$.correlationId").value("corr-401-test"))
                .andExpect(jsonPath("$.path").value("/api/v1/payments/me"));
    }

    @Test
    void requestWithInvalidToken_returns401() throws Exception {
        mockMvc.perform(get("/api/v1/payments/me")
                        .header("Authorization", "Bearer invalid.jwt.token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    void requestWithUserRole_allowsUserEndpointAndSetsUserIdPrincipal() throws Exception {
        UUID userId = UUID.randomUUID();
        String jwt = createJwt(userId, "user", List.of("ROLE_USER"));

        mockMvc.perform(get("/api/v1/payments/me")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(jsonPath("$").value(userId.toString()));
    }

    @Test
    void userRoleCallingAdminEndpoint_returns403ApiError() throws Exception {
        UUID userId = UUID.randomUUID();
        String jwt = createJwt(userId, "user", List.of("ROLE_USER"));

        mockMvc.perform(post("/api/v1/payments/admin-only")
                        .header("Authorization", "Bearer " + jwt)
                        .header("X-Correlation-Id", "corr-403-test"))
                .andExpect(status().isForbidden())
                .andExpect(header().string("X-Correlation-Id", "corr-403-test"))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.correlationId").value("corr-403-test"));
    }

    @Test
    void adminRoleCallingAdminEndpoint_returns200() throws Exception {
        UUID adminId = UUID.randomUUID();
        String jwt = createJwt(adminId, "admin", List.of("ROLE_ADMIN", "ROLE_USER"));

        mockMvc.perform(post("/api/v1/payments/admin-only")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").value("refund-allowed"));
    }

    private String createJwt(UUID userId, String username, List<String> roles) {
        return Jwts.builder()
                .subject(username)
                .claim("userId", userId.toString())
                .claim("roles", roles)
                .issuedAt(Date.from(Instant.now()))
                .expiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();
    }
}
