package com.practice.paymentservice.webhooks;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

// Checks that a webhook call really comes from Razorpay: the signature is the HMAC SHA256 of the raw body.
// Razorpay sends no time, so a replay is stopped by the event id, not here.
@Component
public class RazorpayWebhookVerifier {

    private final byte[] secret;

    public RazorpayWebhookVerifier(@Value("${razorpay.webhook-secret}") String secret) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    public boolean matches(String rawBody, String signature) {
        if (secret.length == 0) {
            return false; // no secret is set, so nobody can be trusted
        }
        String expected = Hmac.hex(secret, rawBody);
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), signature.getBytes(StandardCharsets.UTF_8));
    }
}
