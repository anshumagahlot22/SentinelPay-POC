package com.sentinelpay.payment.controller;

import com.sentinelpay.payment.dto.PageResponse;
import com.sentinelpay.payment.dto.PaymentRequest;
import com.sentinelpay.payment.dto.PaymentResponse;
import com.sentinelpay.payment.dto.RefundRequest;
import com.sentinelpay.payment.dto.RefundResponse;
import com.sentinelpay.payment.security.CorrelationIdFilter;
import com.sentinelpay.payment.service.PaymentResult;
import com.sentinelpay.payment.service.PaymentService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.UUID;

/**
 * Payment REST API. Role rules are enforced here with {@code @PreAuthorize} (defense in depth:
 * the gateway checks the token too, but this service never trusts that alone). Ownership
 * ("a USER sees only their own payments") is checked in {@link PaymentService}.
 */
@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

    public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
    private static final int MAX_PAGE_SIZE = 100;

    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    /**
     * 201 + Location for a new payment; 200 with the same body when the Idempotency-Key was
     * already used with the same payload (no new charge).
     */
    @PostMapping
    @PreAuthorize("hasRole('USER')")
    public ResponseEntity<PaymentResponse> create(@RequestHeader(IDEMPOTENCY_KEY_HEADER) UUID idempotencyKey,
                                                  @Valid @RequestBody PaymentRequest request,
                                                  Authentication authentication,
                                                  HttpServletRequest httpRequest) {
        PaymentResult result = paymentService.createPayment(callerId(authentication), idempotencyKey, request,
                CorrelationIdFilter.currentCorrelationId(httpRequest));
        if (!result.created()) {
            return ResponseEntity.ok(result.payment());
        }
        return ResponseEntity.created(URI.create("/api/v1/payments/" + result.payment().paymentId()))
                .body(result.payment());
    }

    @GetMapping("/{paymentId}")
    public PaymentResponse get(@PathVariable UUID paymentId, Authentication authentication) {
        return paymentService.getPayment(paymentId, callerId(authentication), isAdmin(authentication));
    }

    /** USER: own payments only. ADMIN: all payments. Newest first. */
    @GetMapping
    public PageResponse<PaymentResponse> list(@RequestParam(defaultValue = "0") int page,
                                      @RequestParam(defaultValue = "20") int size,
                                      Authentication authentication) {
        PageRequest pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE),
                Sort.by(Sort.Direction.DESC, "createdAt"));
        return PageResponse.from(paymentService.listPayments(callerId(authentication), isAdmin(authentication), pageable));
    }

    @PostMapping("/{paymentId}/refunds")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<RefundResponse> refund(@PathVariable UUID paymentId,
                                                 @Valid @RequestBody RefundRequest request,
                                                 Authentication authentication,
                                                 HttpServletRequest httpRequest) {
        RefundResponse response = paymentService.refund(paymentId, callerId(authentication), request,
                CorrelationIdFilter.currentCorrelationId(httpRequest));
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    private static UUID callerId(Authentication authentication) {
        return UUID.fromString(authentication.getName());
    }

    private static boolean isAdmin(Authentication authentication) {
        return authentication.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }
}
