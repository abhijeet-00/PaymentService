package com.practice.paymentservice.model;

public enum PaymentStatus {
    CREATED, PENDING, PAID, PARTIALLY_REFUNDED, REFUNDED, EXPIRED, CANCELLED, FAILED;

    public boolean canMoveTo(PaymentStatus next) {
        return switch (this) {
            case CREATED -> next == PENDING || next == FAILED;
            case PENDING -> next == PAID || next == EXPIRED || next == CANCELLED;
            case PAID -> next == PARTIALLY_REFUNDED || next == REFUNDED;
            case PARTIALLY_REFUNDED -> next == REFUNDED;
            default -> false; // REFUNDED, EXPIRED, CANCELLED and FAILED are final
        };
    }
}
