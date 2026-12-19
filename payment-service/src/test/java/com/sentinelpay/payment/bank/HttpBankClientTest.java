package com.sentinelpay.payment.bank;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class HttpBankClientTest {

    private MockRestServiceServer server;
    private HttpBankClient client;
    private final BankChargeRequest request = new BankChargeRequest(
            UUID.randomUUID(), "ORD-1", new BigDecimal("10.00"), "USD", "tok_abc");

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://bank");
        server = MockRestServiceServer.bindTo(builder).build();
        client = new HttpBankClient(builder.build());
    }

    @Test
    void approvedAnswer_isMappedToApprovedResult() {
        server.expect(requestTo("http://bank/api/v1/bank/charges"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.paymentId").value(request.paymentId().toString()))
                .andRespond(withSuccess("{\"approved\":true,\"authorizationCode\":\"AUTH-1\"}",
                        MediaType.APPLICATION_JSON));

        BankChargeResult result = client.charge(request);

        assertThat(result.approved()).isTrue();
        assertThat(result.authorizationCode()).isEqualTo("AUTH-1");
    }

    @Test
    void declineIsANormalResult_notAnException() {
        server.expect(requestTo("http://bank/api/v1/bank/charges"))
                .andRespond(withSuccess("{\"approved\":false,\"declineReason\":\"Insufficient funds\"}",
                        MediaType.APPLICATION_JSON));

        BankChargeResult result = client.charge(request);

        assertThat(result.approved()).isFalse();
        assertThat(result.declineReason()).isEqualTo("Insufficient funds");
    }

    @Test
    void serverError_becomesBankUnavailable() {
        server.expect(requestTo("http://bank/api/v1/bank/charges"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> client.charge(request))
                .isInstanceOf(BankUnavailableException.class)
                .hasMessageContaining("503");
    }

    @Test
    void connectionFailure_becomesBankUnavailable() {
        server.expect(requestTo("http://bank/api/v1/bank/charges"))
                .andRespond(withException(new IOException("Connection refused")));

        assertThatThrownBy(() -> client.charge(request))
                .isInstanceOf(BankUnavailableException.class);
    }

    @Test
    void clientError_isNotTreatedAsTransient() {
        server.expect(requestTo("http://bank/api/v1/bank/charges"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST));

        assertThatThrownBy(() -> client.charge(request))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void cardTokenNeverAppearsInToString() {
        assertThat(request.toString()).doesNotContain("tok_abc");
    }
}
