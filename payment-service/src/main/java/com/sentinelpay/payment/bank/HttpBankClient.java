package com.sentinelpay.payment.bank;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Calls mock-bank-service over HTTP: {@code POST /api/v1/bank/charges}.
 *
 * <ul>
 *   <li>200 with {@code approved=true|false} → a {@link BankChargeResult} (decline included)</li>
 *   <li>5xx, connection refused, read timeout → {@link BankUnavailableException}</li>
 *   <li>4xx → {@link IllegalStateException}: our request was wrong, retrying won't help</li>
 * </ul>
 *
 * <p>Not a Spring bean by itself: {@code BankClientConfig} wraps it in {@link ResilientBankClient}.
 */
public class HttpBankClient implements BankClient {

    private static final Logger log = LoggerFactory.getLogger(HttpBankClient.class);
    static final String CHARGES_PATH = "/api/v1/bank/charges";

    private final RestClient bankRestClient;

    public HttpBankClient(RestClient bankRestClient) {
        this.bankRestClient = bankRestClient;
    }

    @Override
    public BankChargeResult charge(BankChargeRequest request) {
        try {
            BankChargeResponse body = bankRestClient.post()
                    .uri(CHARGES_PATH)
                    .body(request)
                    .retrieve()
                    .onStatus(HttpStatusCode::is5xxServerError, (req, res) -> {
                        throw new BankUnavailableException("Bank returned HTTP " + res.getStatusCode().value());
                    })
                    .onStatus(HttpStatusCode::is4xxClientError, (req, res) -> {
                        throw new IllegalStateException("Bank rejected the request with HTTP "
                                + res.getStatusCode().value());
                    })
                    .body(BankChargeResponse.class);
            if (body == null) {
                throw new BankUnavailableException("Bank returned an empty response");
            }
            log.info("Bank answered for paymentId={}: approved={}", request.paymentId(), body.approved());
            return body.approved()
                    ? BankChargeResult.approved(body.authorizationCode())
                    : BankChargeResult.declined(body.declineReason() != null ? body.declineReason() : "Declined by bank");
        } catch (ResourceAccessException e) {
            // connection refused, read timeout, DNS failure
            throw new BankUnavailableException("Bank unreachable: " + e.getMessage(), e);
        } catch (BankUnavailableException | IllegalStateException e) {
            throw e;
        } catch (RestClientException e) {
            throw new BankUnavailableException("Bank call failed: " + e.getMessage(), e);
        }
    }

    /** Wire format of the mock bank's answer. */
    record BankChargeResponse(String paymentId, boolean approved, String authorizationCode, String declineReason) {
    }
}
