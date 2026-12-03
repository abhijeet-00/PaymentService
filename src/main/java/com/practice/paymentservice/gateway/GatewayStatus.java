package com.practice.paymentservice.gateway;

// What a gateway says about a payment link, in our own four words. Every gateway is translated into these.
public enum GatewayStatus {
    OPEN, PAID, EXPIRED, CANCELLED
}