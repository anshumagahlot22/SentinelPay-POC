package com.sentinelpay.payment.service;

import com.sentinelpay.common.event.PaymentEvent;
import com.sentinelpay.common.util.CardMaskingUtil;
import com.sentinelpay.payment.bank.BankChargeRequest;
import com.sentinelpay.payment.bank.BankChargeResult;
import com.sentinelpay.payment.bank.BankClient;
import com.sentinelpay.payment.bank.BankUnavailableException;
import com.sentinelpay.payment.dto.PaymentRequest;
import com.sentinelpay.payment.dto.PaymentResponse;
import com.sentinelpay.payment.dto.RefundRequest;
import com.sentinelpay.payment.dto.RefundResponse;
import com.sentinelpay.payment.entity.IdempotencyKey;
import com.sentinelpay.payment.entity.Payment;
import com.sentinelpay.payment.entity.Refund;
import com.sentinelpay.payment.enums.IdempotencyStatus;
import com.sentinelpay.payment.enums.PaymentStatus;
import com.sentinelpay.payment.exception.IdempotencyConflictException;
import com.sentinelpay.payment.exception.IdempotencyRequestInProgressException;
import com.sentinelpay.payment.exception.PaymentGatewayUnavailableException;
import com.sentinelpay.payment.exception.PaymentNotFoundException;
import com.sentinelpay.payment.exception.UnauthorizedPaymentAccessException;
import com.sentinelpay.payment.repository.IdempotencyKeyRepository;
import com.sentinelpay.payment.repository.PaymentRepository;
import com.sentinelpay.payment.repository.RefundRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Payment orchestration: idempotency → bank call → persist result + outbox event.
 *
 * <h2>Why three short transactions instead of one</h2>
 * <ol>
 *   <li><b>Claim</b> — insert the payment (CREATED) and the Idempotency-Key row (PENDING) and commit.
 *       The key is the table's primary key, so when N requests race with the same key PostgreSQL
 *       lets exactly one insert win; the others fail with a unique-constraint violation and are
 *       turned into a replay / 409. Only the winner ever reaches the bank.</li>
 *   <li><b>Bank call</b> — outside any transaction, so a slow bank never holds a DB connection or
 *       row lock.</li>
 *   <li><b>Record</b> — update the payment, mark the key COMPLETED and write the outbox event in one
 *       transaction, so the status change and its event can't be split by a crash.</li>
 * </ol>
 *
 * <p>Transaction boundaries are explicit ({@link TransactionTemplate}) rather than
 * {@code @Transactional} on private methods, which Spring would silently ignore (self-invocation).
 */
@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final PaymentRepository paymentRepository;
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final RefundRepository refundRepository;
    private final OutboxEventWriter outboxEventWriter;
    private final BankClient bankClient;
    private final TransactionTemplate tx;
    private final Duration idempotencyTtl;
    private final Clock clock;

    public PaymentService(PaymentRepository paymentRepository,
                          IdempotencyKeyRepository idempotencyKeyRepository,
                          RefundRepository refundRepository,
                          OutboxEventWriter outboxEventWriter,
                          BankClient bankClient,
                          PlatformTransactionManager transactionManager,
                          @Value("${payment.idempotency.ttl:24h}") Duration idempotencyTtl,
                          Clock clock) {
        this.paymentRepository = paymentRepository;
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.refundRepository = refundRepository;
        this.outboxEventWriter = outboxEventWriter;
        this.bankClient = bankClient;
        this.tx = new TransactionTemplate(transactionManager);
        this.idempotencyTtl = idempotencyTtl;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ create

    public PaymentResult createPayment(UUID userId, UUID idempotencyKey, PaymentRequest request, String correlationId) {
        String fingerprint = RequestFingerprint.of(userId, request);

        Optional<IdempotencyKey> existing = idempotencyKeyRepository.findById(idempotencyKey);
        if (existing.isPresent()) {
            if (!existing.get().isExpired(clock.instant())) {
                return replay(existing.get(), fingerprint);
            }
            // Past its TTL: forget the old key and treat this as a brand-new request.
            tx.executeWithoutResult(s -> idempotencyKeyRepository.deleteIfExpired(idempotencyKey, clock.instant()));
        }

        Payment payment;
        try {
            payment = tx.execute(s -> claim(userId, idempotencyKey, fingerprint, request, correlationId));
        } catch (DataIntegrityViolationException e) {
            // Lost the race: another request with this key committed first.
            log.info("Idempotency-Key {} claimed concurrently; replaying", idempotencyKey);
            // If no key row exists, the violation came from something else: don't hide it.
            IdempotencyKey winner = idempotencyKeyRepository.findById(idempotencyKey).orElseThrow(() -> e);
            return replay(winner, fingerprint);
        }

        return new PaymentResult(chargeAndRecord(payment, idempotencyKey, correlationId), true);
    }

    private Payment claim(UUID userId, UUID idempotencyKey, String fingerprint,
                          PaymentRequest request, String correlationId) {
        PaymentRequest.PaymentMethod method = request.paymentMethod();
        Payment payment = paymentRepository.save(new Payment(
                userId, request.amount(), request.currency(), PaymentStatus.CREATED,
                method.cardToken(), CardMaskingUtil.maskFromLast4(method.last4()), correlationId,
                request.merchantOrderId(), request.description(), method.brand()));
        idempotencyKeyRepository.saveAndFlush(
                new IdempotencyKey(idempotencyKey, payment.getPaymentId(), fingerprint, idempotencyTtl,
                        clock.instant()));
        log.info("Created payment {} for merchantOrderId={} amount={} {} card={}",
                payment.getPaymentId(), payment.getMerchantOrderId(), payment.getAmount(),
                payment.getCurrency(), payment.getMaskedCard());
        return payment;
    }

    private PaymentResponse chargeAndRecord(Payment created, UUID idempotencyKey, String correlationId) {
        BankChargeRequest bankRequest = new BankChargeRequest(created.getPaymentId(),
                created.getMerchantOrderId(), created.getAmount(), created.getCurrency(), created.getCardToken());

        BankChargeResult result;
        try {
            result = bankClient.charge(bankRequest);
        } catch (BankUnavailableException e) {
            log.warn("Bank unavailable for payment {}: {}", created.getPaymentId(), e.getMessage());
            record(created.getPaymentId(), idempotencyKey, correlationId,
                    p -> p.fail("Payment gateway unavailable"), PaymentEvent.PAYMENT_FAILED);
            throw new PaymentGatewayUnavailableException(created.getPaymentId());
        }

        Payment recorded = result.approved()
                ? record(created.getPaymentId(), idempotencyKey, correlationId, p -> {
                    p.authorize();
                    p.capture();
                }, PaymentEvent.PAYMENT_CAPTURED)
                : record(created.getPaymentId(), idempotencyKey, correlationId,
                    p -> p.decline(result.declineReason()), PaymentEvent.PAYMENT_DECLINED);
        log.info("Payment {} finished with status {}", recorded.getPaymentId(), recorded.getStatus());
        return PaymentResponse.from(recorded);
    }

    private Payment record(UUID paymentId, UUID idempotencyKey, String correlationId,
                           Consumer<Payment> transition, String eventType) {
        return tx.execute(s -> {
            Payment payment = paymentRepository.findById(paymentId)
                    .orElseThrow(() -> new IllegalStateException("Payment " + paymentId + " vanished"));
            transition.accept(payment);
            idempotencyKeyRepository.findById(idempotencyKey).ifPresent(IdempotencyKey::markCompleted);
            outboxEventWriter.write(eventType, payment, payment.getAmount(), correlationId);
            return payment;
        });
    }

    private PaymentResult replay(IdempotencyKey key, String fingerprint) {
        if (!key.matchesPayload(fingerprint)) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key was already used with a different request payload");
        }
        if (key.getStatus() == IdempotencyStatus.PENDING) {
            throw new IdempotencyRequestInProgressException(
                    "A request with this Idempotency-Key is still being processed; retry shortly");
        }
        Payment payment = paymentRepository.findById(key.getPaymentId())
                .orElseThrow(() -> new PaymentNotFoundException("Payment " + key.getPaymentId() + " not found"));
        if (payment.getStatus() == PaymentStatus.FAILED) {
            // Same answer as the original request: nothing was charged.
            throw new PaymentGatewayUnavailableException(payment.getPaymentId());
        }
        log.info("Replaying payment {} for Idempotency-Key {}", payment.getPaymentId(), key.getIdempotencyKey());
        return new PaymentResult(PaymentResponse.from(payment), false);
    }

    // ------------------------------------------------------------------ read

    public PaymentResponse getPayment(UUID paymentId, UUID callerId, boolean callerIsAdmin) {
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new PaymentNotFoundException("Payment " + paymentId + " not found"));
        if (!callerIsAdmin && !payment.getUserId().equals(callerId)) {
            throw new UnauthorizedPaymentAccessException(
                    "User " + callerId + " may not read payment " + paymentId);
        }
        return PaymentResponse.from(payment);
    }

    public Page<PaymentResponse> listPayments(UUID callerId, boolean callerIsAdmin, Pageable pageable) {
        Page<Payment> page = callerIsAdmin
                ? paymentRepository.findAll(pageable)
                : paymentRepository.findByUserId(callerId, pageable);
        return page.map(PaymentResponse::from);
    }

    // ------------------------------------------------------------------ refund

    /**
     * Admin refund. The payment's {@code @Version} column makes two racing refunds (or a refund
     * racing any other update) fail with an optimistic-lock error instead of both succeeding.
     */
    public RefundResponse refund(UUID paymentId, UUID adminId, RefundRequest request, String correlationId) {
        return tx.execute(s -> {
            Payment payment = paymentRepository.findById(paymentId)
                    .orElseThrow(() -> new PaymentNotFoundException("Payment " + paymentId + " not found"));
            payment.refund(request.amount());
            Refund refund = refundRepository.save(new Refund(paymentId, request.amount(),
                    payment.getCurrency(), request.reason(), correlationId, adminId));
            outboxEventWriter.write(PaymentEvent.PAYMENT_REFUNDED, payment, request.amount(), correlationId);
            paymentRepository.flush();
            log.info("Refunded {} {} on payment {} (status now {})", request.amount(), payment.getCurrency(),
                    paymentId, payment.getStatus());
            return RefundResponse.from(refund, payment);
        });
    }
}
