package com.sentinelpay.bank.controller;

import com.sentinelpay.bank.dto.BankStatusResponse;
import com.sentinelpay.bank.dto.BehaviorRequest;
import com.sentinelpay.bank.service.BankSimulator;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Demo controls for the mock bank. This service is never routed through the API gateway, so these
 * endpoints are reachable only inside the Docker network or from the host during a demo.
 */
@RestController
@RequestMapping("/api/v1/bank/admin")
public class AdminController {

    private final BankSimulator bankSimulator;

    public AdminController(BankSimulator bankSimulator) {
        this.bankSimulator = bankSimulator;
    }

    @GetMapping("/behavior")
    public BankStatusResponse status() {
        return bankSimulator.status();
    }

    @PutMapping("/behavior")
    public BankStatusResponse changeBehavior(@Valid @RequestBody BehaviorRequest request) {
        bankSimulator.changeBehavior(request.mode(), request.delayMs());
        return bankSimulator.status();
    }

    @PostMapping("/reset")
    public ResponseEntity<Void> reset() {
        bankSimulator.reset();
        return ResponseEntity.noContent().build();
    }
}
