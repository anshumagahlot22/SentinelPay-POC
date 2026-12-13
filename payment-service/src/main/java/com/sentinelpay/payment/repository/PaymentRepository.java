package com.sentinelpay.payment.repository;

import com.sentinelpay.payment.entity.Payment;
import com.sentinelpay.payment.enums.PaymentStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    Optional<Payment> findById(UUID paymentId);

    Page<Payment> findByUserId(UUID userId, Pageable pageable);

    List<Payment> findByUserIdAndStatusIn(UUID userId, List<PaymentStatus> statuses);

    List<Payment> findByStatusIn(List<PaymentStatus> statuses);

    @Query("SELECT p FROM Payment p WHERE p.userId = :userId AND p.paymentId = :paymentId")
    Optional<Payment> findByUserIdAndPaymentId(@Param("userId") UUID userId, @Param("paymentId") UUID paymentId);
}