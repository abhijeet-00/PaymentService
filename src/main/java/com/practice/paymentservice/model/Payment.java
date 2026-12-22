package com.practice.paymentservice.model;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Entity
@Table(name = "payment")
public class Payment {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    private String userId;
    private String idempotencyKey;
    private String orderRef;

    // Money is a whole number of paise. 49900 means 499.00 rupees.
    private long amount;
    private String currency;
    private String description;

    // No setter: the status changes only through moveTo, so a move that is not allowed is refused.
    @Setter(AccessLevel.NONE)
    @Enumerated(EnumType.STRING)
    private PaymentStatus status = PaymentStatus.CREATED;
    // The gateway's id of the link (plink_...) or of the session (cs_...).
    private String gatewayReference;
    private String paymentUrl;
    private String failureReason;
    // The gateway's id of the payment itself (pay_... or pi_...). We learn it when the payment is paid. A refund needs it.
    private String gatewayPaymentId;
    @Version
    private Long version;
    // Which gateway has this payment: RAZORPAY or STRIPE. The job needs it, to know whom to ask.
    private String gateway;
    // How much is already given back, or on its way back. Never more than the amount.
    private long refundedAmount;
    @CreationTimestamp
    private Instant createdAt;

    @UpdateTimestamp
    private Instant updatedAt;

    public void moveTo(PaymentStatus next) {
        if (!status.canMoveTo(next)) {
            throw new IllegalStateException("A payment cannot move from " + status + " to " + next);
        }
        status = next;
    }

}
