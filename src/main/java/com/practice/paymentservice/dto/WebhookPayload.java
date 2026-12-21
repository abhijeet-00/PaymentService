package com.practice.paymentservice.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record WebhookPayload(String event, Payload payload) {

    public record Payload(@JsonProperty("payment_link") LinkEntity paymentLink) {
    }

    public record LinkEntity(Link entity) {
    }

    public record Link(String id) {
    }

    // The id of the payment link that this event is about, or null when the event has none.
    public String linkId() {
        if (payload == null || payload.paymentLink() == null || payload.paymentLink().entity() == null) {
            return null;
        }
        return payload.paymentLink().entity().id();
    }
}