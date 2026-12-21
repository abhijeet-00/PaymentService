package com.practice.paymentservice.repository;

import com.practice.paymentservice.model.Payment;
import com.practice.paymentservice.model.PaymentStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {
    Optional<Payment> findByUserIdAndIdempotencyKey(String userId, String idempotencyKey);

    // Somebody else's payment is "not found", not "forbidden".
    Optional<Payment> findByIdAndUserId(UUID id, String userId);

    // The payments that wait too long for news. The job asks the gateway about these.
    List<Payment> findByStatusAndCreatedAtBefore(PaymentStatus status, Instant cutoff);

    // The webhook tells us the gateway's id of the link or the session.
    Optional<Payment> findByGatewayAndGatewayReference(String gateway, String gatewayReference);
}
