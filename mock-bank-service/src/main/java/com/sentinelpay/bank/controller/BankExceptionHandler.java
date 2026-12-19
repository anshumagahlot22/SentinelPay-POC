package com.sentinelpay.bank.controller;

import com.sentinelpay.bank.service.BankDownException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;

/** Error bodies for the mock bank. Kept separate from SentinelPay's ApiError: this plays an outside bank. */
@RestControllerAdvice
public class BankExceptionHandler {

    @ExceptionHandler(BankDownException.class)
    public ResponseEntity<BankError> down(BankDownException ex, HttpServletRequest request) {
        return error(HttpStatus.SERVICE_UNAVAILABLE, "BANK_UNAVAILABLE", ex.getMessage(), request);
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<BankError> badRequest(Exception ex, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "INVALID_CHARGE_REQUEST", "Charge request is missing or has invalid fields", request);
    }

    private static ResponseEntity<BankError> error(HttpStatus status, String code, String message, HttpServletRequest request) {
        return ResponseEntity.status(status)
                .body(new BankError(Instant.now(), status.value(), code, message, request.getRequestURI()));
    }

    public record BankError(Instant timestamp, int status, String errorCode, String message, String path) {
    }
}
