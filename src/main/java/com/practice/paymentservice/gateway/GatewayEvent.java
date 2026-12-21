package com.practice.paymentservice.gateway;

public record GatewayEvent(String eventId, String type, String reference) {
}