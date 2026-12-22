package com.practice.paymentservice.gateway;

import com.practice.paymentservice.model.RefundStatus;

// The refund that a gateway made: its id, and its status in our words.
public record GatewayRefund(String id, RefundStatus status) {
}