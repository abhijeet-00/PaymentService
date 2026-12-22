package com.practice.paymentservice.gateway;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.practice.paymentservice.exception.GatewayException;
import com.practice.paymentservice.exception.InvalidWebhookException;
import com.practice.paymentservice.model.Payment;
import com.practice.paymentservice.model.RefundStatus;
import com.practice.paymentservice.webhooks.StripeWebhookVerifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.function.Supplier;

// Stripe Checkout Session: POST /v1/checkout/sessions. The login is the secret key (and an empty password).
// The body is NOT json: it is a form, like  line_items[0][quantity]=1
@Component
public class StripeGateway implements PaymentGateway {

    // The part of Stripe's answer that we read, for a new session and for an old one.
    private record Session(String id, String url, String status,
                           @JsonProperty("payment_status") String paymentStatus,
                           @JsonProperty("amount_total") Long amountTotal, String currency,
                           @JsonProperty("payment_intent") String paymentIntent) {
    }

    private final RestClient restClient;
    private final boolean hasKey;
    private final long expiryMinutes;
    private final String callbackUrl;
    private final StripeWebhookVerifier verifier;
    private final JsonMapper jsonMapper;

    private record StripeRefund(String id, String status) {
    }


    public StripeGateway(RestClient.Builder builder,
                         @Value("${stripe.base-url}") String baseUrl,
                         @Value("${stripe.secret-key}") String secretKey,
                         @Value("${stripe.session-expiry-minutes}") long expiryMinutes,
                         @Value("${payment.callback-url}") String callbackUrl,
                         StripeWebhookVerifier verifier, JsonMapper jsonMapper) {
        this.verifier = verifier;
        this.jsonMapper = jsonMapper;
        this.restClient = builder.baseUrl(baseUrl).defaultHeaders(h -> h.setBasicAuth(secretKey, "")).build();
        this.hasKey = !secretKey.isBlank();
        this.expiryMinutes = expiryMinutes;
        this.callbackUrl = callbackUrl;
    }
    // The events that tell us a session changed. Stripe sends many more types: we answer 200 and ignore them.
    private static final Set<String> OUR_EVENTS = Set.of("checkout.session.completed", "checkout.session.expired",
            "checkout.session.async_payment_succeeded", "checkout.session.async_payment_failed");

    @Override
    public String name() {
        return "STRIPE";
    }

    // Every call to Stripe goes through here, like for Razorpay: the same check, and the same one GatewayException.
    private <T> T call(Supplier<T> request) {
        if (!hasKey) {
            throw new GatewayException("STRIPE_SECRET_KEY is not set");
        }
        try {
            return request.get();
        } catch (RestClientResponseException e) {
            throw new GatewayException("Stripe answered " + e.getStatusCode().value() + ": "
                    + e.getResponseBodyAsString(), e);
        } catch (RestClientException e) {
            throw new GatewayException("Stripe did not answer: " + e.getMessage(), e);
        }
    }

    // The form for a one-time payment. The amount is in the smallest unit of the currency: cents for usd.
    private MultiValueMap<String, String> form(Payment payment) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("mode", "payment");
        form.add("success_url", callbackUrl + "?session_id={CHECKOUT_SESSION_ID}");
        form.add("client_reference_id", payment.getId().toString());
        // The time comes from the payment, and not from the clock. A repeated call must have exactly the same fields,
        // or Stripe refuses the key (idempotency_error).
        Instant start = payment.getCreatedAt() != null ? payment.getCreatedAt() : Instant.now();
        form.add("expires_at", String.valueOf(start.plus(Duration.ofMinutes(expiryMinutes)).getEpochSecond()));
        form.add("line_items[0][quantity]", "1");
        form.add("line_items[0][price_data][currency]", payment.getCurrency().toLowerCase());
        form.add("line_items[0][price_data][unit_amount]", String.valueOf(payment.getAmount()));
        form.add("line_items[0][price_data][product_data][name]", payment.getDescription());
        return form;
    }

    // The Idempotency-Key is our payment id. If we send this call twice, Stripe makes one session and answers the same.
    @Override
    public GatewayLink createLink(Payment payment) {
        Session session = call(() -> restClient
                .post()
                .uri("/v1/checkout/sessions")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .header("Idempotency-Key", payment.getId().toString())
                .body(form(payment)).retrieve().body(Session.class));
        return new GatewayLink(session.id(), session.url());
    }

    // We ask: what happened to this session?
    @Override
    public GatewayState fetchState(Payment payment) {
        Session session = call(() -> restClient
                .get()
                .uri("/v1/checkout/sessions/{id}", payment.getGatewayReference())
                .retrieve().body(Session.class));
        GatewayStatus status = statusOf(session);
        long paid = status == GatewayStatus.PAID && session.amountTotal() != null ? session.amountTotal() : 0;
        return new GatewayState(status, paid, session.currency() == null ? null : session.currency().toUpperCase(),
                session.paymentIntent());
    }

    // The signature is checked first. Then we read only the event, and the id of the session that it is about.
    @Override
    public GatewayEvent parseEvent(String rawBody, HttpHeaders headers) {
        if (!verifier.matches(rawBody, headers.getFirst("Stripe-Signature"), Instant.now())) {
            throw new InvalidWebhookException("Bad signature");
        }
        try {
            tools.jackson.databind.JsonNode event = jsonMapper.readTree(rawBody);
            String type = event.path("type").asString("");
            String sessionId = event.path("data").path("object").path("id").asString("");
            if (!OUR_EVENTS.contains(type) || sessionId.isEmpty()) {
                return null;
            }
            return new GatewayEvent(event.path("id").asString(), type, sessionId);
        } catch (RuntimeException e) {
            return null; // signed by Stripe, but not a body that we understand: not for us
        }
    }

    // Stripe wants the payment intent (pi_...) of the payment, and the amount in the smallest unit.
    // The Idempotency-Key is our own id of the refund: the same refund can never be made twice.
    @Override
    public GatewayRefund refund(Payment payment, long amount, String refundKey) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("payment_intent", payment.getGatewayPaymentId());
        form.add("amount", String.valueOf(amount));
        StripeRefund refund = call(() -> restClient.post().uri("/v1/refunds")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .header("Idempotency-Key", refundKey)
                .body(form).retrieve().body(StripeRefund.class));
        return new GatewayRefund(refund.id(), switch (refund.status()) {
            case "succeeded" -> RefundStatus.PROCESSED;
            case "failed", "canceled" -> RefundStatus.FAILED;
            default -> RefundStatus.PENDING;
        });
    }

    private static GatewayStatus statusOf(Session session) {
        return switch (session.status()) {
            case "complete" -> "paid".equals(session.paymentStatus()) ? GatewayStatus.PAID : GatewayStatus.OPEN;
            case "expired" -> GatewayStatus.EXPIRED;
            default -> GatewayStatus.OPEN;
        };
    }

}
