package com.sentinelpay.payment.bank;

/**
 * Port to the (mock) bank gateway. Implementations either return a {@link BankChargeResult}
 * (approved or declined) or throw {@link BankUnavailableException} when the bank could not
 * give an answer (timeout, connection refused, 5xx).
 */
public interface BankClient {

    BankChargeResult charge(BankChargeRequest request);
}
