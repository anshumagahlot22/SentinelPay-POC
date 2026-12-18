package com.sentinelpay.bank.controller;

import com.sentinelpay.bank.dto.ChargeRequest;
import com.sentinelpay.bank.dto.ChargeResponse;
import com.sentinelpay.bank.service.BankSimulator;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The charge endpoint payment-service calls: {@code POST /api/v1/bank/charges}. */
@RestController
@RequestMapping("/api/v1/bank/charges")
public class ChargeController {

    private final BankSimulator bankSimulator;

    public ChargeController(BankSimulator bankSimulator) {
        this.bankSimulator = bankSimulator;
    }

    @PostMapping
    public ChargeResponse charge(@Valid @RequestBody ChargeRequest request) {
        return bankSimulator.charge(request);
    }
}
