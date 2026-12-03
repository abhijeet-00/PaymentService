package com.practice.paymentservice.gateway;

// The truth about one payment link: its status, how much was paid, in which currency, and the gateway's id of the payment.
public record GatewayState(GatewayStatus status, long amountPaid, String currency, String paymentId) {
}
