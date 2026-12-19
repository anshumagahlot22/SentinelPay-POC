package com.sentinelpay.payment.controller;

import com.sentinelpay.payment.dto.PaymentResponse;
import com.sentinelpay.payment.dto.RefundResponse;
import com.sentinelpay.payment.enums.PaymentStatus;
import com.sentinelpay.payment.exception.GlobalExceptionHandler;
import com.sentinelpay.payment.exception.IdempotencyConflictException;
import com.sentinelpay.payment.exception.IdempotencyRequestInProgressException;
import com.sentinelpay.payment.exception.PaymentGatewayUnavailableException;
import com.sentinelpay.payment.exception.UnauthorizedPaymentAccessException;
import com.sentinelpay.payment.security.CorrelationIdFilter;
import com.sentinelpay.payment.security.JwtAuthenticationFilter;
import com.sentinelpay.payment.security.JwtTokenValidator;
import com.sentinelpay.payment.security.SecurityConfig;
import com.sentinelpay.payment.service.PaymentResult;
import com.sentinelpay.payment.service.PaymentService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import javax.crypto.SecretKey;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Web-layer tests with the real security chain: status codes, error bodies and the 401/403 role matrix.
 */
@WebMvcTest(PaymentController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtTokenValidator.class,
        CorrelationIdFilter.class, GlobalExceptionHandler.class})
@TestPropertySource(properties = "jwt.secret=" + PaymentControllerTest.SECRET)
class PaymentControllerTest {

    static final String SECRET = "test-only-secret-key-for-payment-controller-tests-256-bits";
    private static final SecretKey KEY = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID ADMIN_ID = UUID.randomUUID();
    private static final UUID IDEMPOTENCY_KEY = UUID.randomUUID();

    private static final String BODY = """
            {"merchantOrderId":"ORD-2026-000123","amount":249.99,"currency":"USD",
             "paymentMethod":{"type":"CARD","cardToken":"tok_4f9a1c2e7b","last4":"4242","brand":"VISA"},
             "description":"checkout"}
            """;

    @Autowired MockMvc mvc;
    @MockBean PaymentService paymentService;

    private static String token(UUID userId, String... roles) {
        return "Bearer " + Jwts.builder().subject("someone").claim("userId", userId.toString())
                .claim("roles", List.of(roles))
                .issuedAt(new Date()).expiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(KEY).compact();
    }

    private static PaymentResponse captured(UUID id) {
        return new PaymentResponse(id, "ORD-2026-000123", PaymentStatus.CAPTURED, new BigDecimal("249.99"), "USD",
                "**** **** **** 4242", null, Instant.now(), Instant.now());
    }

    private MockHttpServletRequestBuilder createAs(String token) {
        return post("/api/v1/payments").header("Authorization", token)
                .header("Idempotency-Key", IDEMPOTENCY_KEY.toString())
                .contentType(MediaType.APPLICATION_JSON).content(BODY);
    }

    // ------------------------------------------------------------- create

    @Test
    void newPayment_returns201WithLocation_andNeverEchoesTheCardToken() throws Exception {
        UUID id = UUID.randomUUID();
        when(paymentService.createPayment(eq(USER_ID), eq(IDEMPOTENCY_KEY), any(), any()))
                .thenReturn(new PaymentResult(captured(id), true));

        mvc.perform(createAs(token(USER_ID, "ROLE_USER")))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/payments/" + id))
                .andExpect(jsonPath("$.status").value("CAPTURED"))
                .andExpect(jsonPath("$.maskedCard").value("**** **** **** 4242"))
                .andExpect(jsonPath("$.cardToken").doesNotExist());
    }

    @Test
    void replay_returns200WithSamePaymentId() throws Exception {
        UUID id = UUID.randomUUID();
        when(paymentService.createPayment(any(), any(), any(), any())).thenReturn(new PaymentResult(captured(id), false));

        mvc.perform(createAs(token(USER_ID, "ROLE_USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentId").value(id.toString()));
    }

    @Test
    void conflictingPayload_returns409() throws Exception {
        when(paymentService.createPayment(any(), any(), any(), any()))
                .thenThrow(new IdempotencyConflictException("Idempotency-Key was already used with a different request payload"));

        mvc.perform(createAs(token(USER_ID, "ROLE_USER")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_CONFLICT"));
    }

    @Test
    void requestInProgress_returns409WithRetryAfter() throws Exception {
        when(paymentService.createPayment(any(), any(), any(), any()))
                .thenThrow(new IdempotencyRequestInProgressException("still running"));

        mvc.perform(createAs(token(USER_ID, "ROLE_USER")))
                .andExpect(status().isConflict())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_REQUEST_IN_PROGRESS"));
    }

    @Test
    void bankDown_returns503() throws Exception {
        when(paymentService.createPayment(any(), any(), any(), any()))
                .thenThrow(new PaymentGatewayUnavailableException(UUID.randomUUID()));

        mvc.perform(createAs(token(USER_ID, "ROLE_USER")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorCode").value("PAYMENT_GATEWAY_UNAVAILABLE"));
    }

    @Test
    void missingIdempotencyKey_returns400() throws Exception {
        mvc.perform(post("/api/v1/payments").header("Authorization", token(USER_ID, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("MISSING_REQUIRED_HEADER"));
        verifyNoInteractions(paymentService);
    }

    @Test
    void idempotencyKeyThatIsNotAUuid_returns400() throws Exception {
        mvc.perform(post("/api/v1/payments").header("Authorization", token(USER_ID, "ROLE_USER"))
                        .header("Idempotency-Key", "abc")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(paymentService);
    }

    @Test
    void invalidFields_includingNestedCardFields_return400() throws Exception {
        String bad = """
                {"merchantOrderId":"ORD-1","amount":0,"currency":"JPY",
                 "paymentMethod":{"type":"CARD","cardToken":"","last4":"42","brand":"VISA"}}
                """;
        mvc.perform(post("/api/v1/payments").header("Authorization", token(USER_ID, "ROLE_USER"))
                        .header("Idempotency-Key", IDEMPOTENCY_KEY.toString())
                        .contentType(MediaType.APPLICATION_JSON).content(bad))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("paymentMethod.cardToken")))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("currency")))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("amount")));
        verifyNoInteractions(paymentService);
    }

    // ------------------------------------------------------------- 401 / 403 matrix

    @Test
    void noToken_returns401() throws Exception {
        mvc.perform(post("/api/v1/payments").header("Idempotency-Key", IDEMPOTENCY_KEY.toString())
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"));
        verifyNoInteractions(paymentService);
    }

    @Test
    void tamperedToken_returns401() throws Exception {
        String t = token(USER_ID, "ROLE_USER");
        mvc.perform(createAs(t.substring(0, t.length() - 3) + "abc"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(paymentService);
    }

    @Test
    void userReadingAnotherUsersPayment_returns403() throws Exception {
        UUID id = UUID.randomUUID();
        when(paymentService.getPayment(id, USER_ID, false))
                .thenThrow(new UnauthorizedPaymentAccessException("not yours"));

        mvc.perform(get("/api/v1/payments/" + id).header("Authorization", token(USER_ID, "ROLE_USER")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
    }

    @Test
    void adminReadingAnyPayment_passesAdminFlag() throws Exception {
        UUID id = UUID.randomUUID();
        when(paymentService.getPayment(id, ADMIN_ID, true)).thenReturn(captured(id));

        mvc.perform(get("/api/v1/payments/" + id).header("Authorization", token(ADMIN_ID, "ROLE_ADMIN", "ROLE_USER")))
                .andExpect(status().isOk());
    }

    @Test
    void userRefund_returns403() throws Exception {
        mvc.perform(post("/api/v1/payments/" + UUID.randomUUID() + "/refunds")
                        .header("Authorization", token(USER_ID, "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":10,\"reason\":\"x\"}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(paymentService);
    }

    @Test
    void adminRefund_returns201() throws Exception {
        UUID id = UUID.randomUUID();
        when(paymentService.refund(eq(id), eq(ADMIN_ID), any(), any())).thenReturn(new RefundResponse(UUID.randomUUID(),
                id, new BigDecimal("10.00"), "USD", "x", PaymentStatus.PARTIALLY_REFUNDED, new BigDecimal("10.00"),
                Instant.now()));

        mvc.perform(post("/api/v1/payments/" + id + "/refunds")
                        .header("Authorization", token(ADMIN_ID, "ROLE_ADMIN", "ROLE_USER"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":10,\"reason\":\"x\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentStatus").value("PARTIALLY_REFUNDED"));
    }

    @Test
    void adminOnlyRoleCannotCreatePayments() throws Exception {
        mvc.perform(createAs(token(ADMIN_ID, "ROLE_ADMIN")))
                .andExpect(status().isForbidden());
    }

    @Test
    void unknownPath_returns404NotFound_not500() throws Exception {
        mvc.perform(get("/api/v1/nope").header("Authorization", token(USER_ID, "ROLE_USER")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
    }
}
