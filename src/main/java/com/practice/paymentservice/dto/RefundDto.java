package com.practice.paymentservice.dto;


import com.practice.paymentservice.model.Refund;

import java.time.Instant;
import java.util.UUID;

// What we send back for a refund.
public record RefundDto(UUID id, UUID paymentId, long amount, String status, String gatewayRefundId,
                        String failureReason, Instant createdAt) {

    public static RefundDto from(Refund r) {
        return new RefundDto(r.getId(), r.getPaymentId(), r.getAmount(), r.getStatus().name(),
                r.getGatewayRefundId(), r.getFailureReason(), r.getCreatedAt());
    }
}