package com.practice.paymentservice.gateway;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.practice.paymentservice.dto.WebhookPayload;
import com.practice.paymentservice.exception.GatewayException;
import com.practice.paymentservice.exception.InvalidWebhookException;
import com.practice.paymentservice.model.Payment;
import com.practice.paymentservice.model.RefundStatus;
import com.practice.paymentservice.webhooks.RazorpayWebhookVerifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

@Component
public class RazorpayGateway implements PaymentGateway {
    // The two things we need from Razorpay's answer to "make a link".
    private record CreatedLink(String id, @JsonProperty("short_url") String shortUrl) {
    }
    // The refund that Razorpay made: its id (rfnd_...) and its status: pending, processed or failed.
    private record RazorpayRefund(String id, String status) {
    }

    // The part of Razorpay's answer to "what happened to this link" that we read.
    private record LinkAnswer(String status, long amount, String currency,
                              @JsonProperty("amount_paid") long amountPaid, List<LinkPayment> payments) {
    }

    private record LinkPayment(@JsonProperty("payment_id") String paymentId, String status) {
    }


    private final RestClient restClient;
    private final boolean hasKeys;
    private final long expiryMinutes;
    private final String callbackUrl;
    private final RazorpayWebhookVerifier verifier;
    private final JsonMapper jsonMapper;

    public RazorpayGateway(RestClient.Builder builder,
                           @Value("${razorpay.base-url}") String baseUrl,
                           @Value("${razorpay.key-id}") String keyId,
                           @Value("${razorpay.key-secret}") String keySecret,
                           @Value("${payment.link-expiry-minutes}") long expiryMinutes,
                           @Value("${payment.callback-url}") String callbackUrl,
                           RazorpayWebhookVerifier verifier, JsonMapper jsonMapper) {
        this.restClient = builder.baseUrl(baseUrl).defaultHeaders(h -> h.setBasicAuth(keyId, keySecret)).build();
        this.hasKeys = !keyId.isBlank() && !keySecret.isBlank();
        this.expiryMinutes = expiryMinutes;
        this.callbackUrl = callbackUrl;
        this.verifier = verifier;
        this.jsonMapper = jsonMapper;
    }

    // The same fields as our curl. The reference is our payment id: Razorpay refuses a second link with it.
    private Map<String, Object> body(Payment payment) {
        return Map.of(
                "amount", payment.getAmount(),
                "currency", payment.getCurrency(),
                "description", payment.getDescription(),
                "reference_id", payment.getId().toString(),
                "expire_by", Instant.now().plus(Duration.ofMinutes(expiryMinutes)).getEpochSecond(),
                "callback_url", callbackUrl,
                "callback_method", "get");
    }

    // Every call to Razorpay goes through here: the keys are checked, and every failure becomes one GatewayException.
    private <T> T call(Supplier<T> request) {
        if (!hasKeys) {
            throw new GatewayException("RAZORPAY_KEY_ID and RAZORPAY_KEY_SECRET are not set");
        }
        try {
            return request.get();
        } catch (RestClientResponseException e) {
            throw new GatewayException("Razorpay answered " + e.getStatusCode().value() + ": "
                    + e.getResponseBodyAsString(), e);
        } catch (RestClientException e) {
            throw new GatewayException("Razorpay did not answer: " + e.getMessage(), e);
        }
    }

    @Override
    public String name() {
        return "RAZORPAY";
    }

    @Override
    public GatewayLink createLink(Payment payment) {
        CreatedLink link = call(() -> restClient.post().uri("/v1/payment_links").body(body(payment)).retrieve()
                .body(CreatedLink.class));
        return new GatewayLink(link.id(), link.shortUrl());
    }

    // We ask: what happened to this link? Razorpay answers with the truth, not with a guess.
    @Override
    public GatewayState fetchState(Payment payment) {
        LinkAnswer answer = call(() -> restClient
                .get()
                .uri("/v1/payment_links/{id}", payment.getGatewayReference())
                .retrieve().body(LinkAnswer.class));
        String paymentId = answer.payments() == null ? null : answer.payments().stream()
                .filter(p -> "captured".equals(p.status())).map(LinkPayment::paymentId).findFirst().orElse(null);
        return new GatewayState(statusOf(answer), answer.amountPaid(), answer.currency(), paymentId);
    }

    // Razorpay's words become our words. A link that is created, or partly paid, is still OPEN: nothing to change yet.
    private static GatewayStatus statusOf(LinkAnswer answer) {
        return switch (answer.status()) {
            case "paid" -> GatewayStatus.PAID;
            case "expired" -> GatewayStatus.EXPIRED;
            case "cancelled" -> GatewayStatus.CANCELLED;
            default -> GatewayStatus.OPEN;
        };
    }
    // The signature is checked first. Then we read only which event it is, and which link it is about.
    @Override
    public GatewayEvent parseEvent(String rawBody, HttpHeaders headers) {
        String signature = headers.getFirst("X-Razorpay-Signature");
        if (signature == null || !verifier.matches(rawBody, signature)) {
            throw new InvalidWebhookException("Bad signature");
        }
        String eventId = headers.getFirst("x-razorpay-event-id");
        if (eventId == null || eventId.isBlank()) {
            throw new InvalidWebhookException("The call has no event id");
        }
        WebhookPayload payload;
        try {
            payload = jsonMapper.readValue(rawBody, WebhookPayload.class);
        } catch (RuntimeException e) {
            return null; // signed by Razorpay, but not a body that we understand: not for us
        }
        return payload.linkId() == null ? null : new GatewayEvent(eventId, payload.event(), payload.linkId());
    }
    // Gives money back for one payment. The amount is in paise. The receipt is our own id of the refund.
    @Override
    public GatewayRefund refund(Payment payment, long amount, String refundKey) {
        RazorpayRefund refund = call(() -> restClient.post().uri("/v1/payments/{id}/refund", payment.getGatewayPaymentId())
                .body(Map.of("amount", amount, "receipt", refundKey)).retrieve().body(RazorpayRefund.class));
        return new GatewayRefund(refund.id(), switch (refund.status()) {
            case "processed" -> RefundStatus.PROCESSED;
            case "failed" -> RefundStatus.FAILED;
            default -> RefundStatus.PENDING;
        });
    }
}
