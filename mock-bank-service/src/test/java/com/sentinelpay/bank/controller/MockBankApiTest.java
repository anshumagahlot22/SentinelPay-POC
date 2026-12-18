package com.sentinelpay.bank.controller;

import com.sentinelpay.bank.config.BankMode;
import com.sentinelpay.bank.service.BankSimulator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class MockBankApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private BankSimulator bankSimulator;

    @BeforeEach
    void resetBank() {
        bankSimulator.reset();
        bankSimulator.changeBehavior(BankMode.SUCCESS, 0L);
    }

    private static String charge(UUID paymentId, String amount, String cardToken) {
        return """
                {"paymentId":"%s","merchantOrderId":"order-42","amount":%s,"currency":"USD","cardToken":"%s"}
                """.formatted(paymentId, amount, cardToken);
    }

    @Test
    void approvedChargeMatchesTheContractPaymentServiceExpects() throws Exception {
        UUID paymentId = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/bank/charges")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(charge(paymentId, "120.50", "tok_visa_4242")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentId").value(paymentId.toString()))
                .andExpect(jsonPath("$.approved").value(true))
                .andExpect(jsonPath("$.authorizationCode").exists());
    }

    @Test
    void declineIsAnOrdinary200Answer() throws Exception {
        mockMvc.perform(post("/api/v1/bank/charges")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(charge(UUID.randomUUID(), "10", "tok_decline_stolen_card")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approved").value(false))
                .andExpect(jsonPath("$.declineReason").value("Card declined"));
    }

    @Test
    void downModeAnswers503() throws Exception {
        mockMvc.perform(put("/api/v1/bank/admin/behavior")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"DOWN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("DOWN"));

        mockMvc.perform(post("/api/v1/bank/charges")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(charge(UUID.randomUUID(), "10", "tok_visa_4242")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorCode").value("BANK_UNAVAILABLE"));
    }

    @Test
    void invalidChargeIsRejectedWith400() throws Exception {
        mockMvc.perform(post("/api/v1/bank/charges")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(charge(UUID.randomUUID(), "-5", "tok_visa_4242")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_CHARGE_REQUEST"));
    }

    @Test
    void statusShowsCountersAndSlowDelay() throws Exception {
        mockMvc.perform(put("/api/v1/bank/admin/behavior")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"SLOW\",\"delayMs\":4000}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/bank/admin/behavior"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("SLOW"))
                .andExpect(jsonPath("$.delayMs").value(4000))
                .andExpect(jsonPath("$.chargesApproved").value(0));
    }

    @Test
    void unknownModeIsRejected() throws Exception {
        mockMvc.perform(put("/api/v1/bank/admin/behavior")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"EXPLODE\"}"))
                .andExpect(status().isBadRequest());
    }
}
