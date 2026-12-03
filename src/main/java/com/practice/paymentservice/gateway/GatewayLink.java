package com.practice.paymentservice.gateway;

// What a gateway gives back when we ask for a payment link: its id for the link, and the address the customer opens.
public record GatewayLink(String id, String url) {
}