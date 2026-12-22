package com.practice.paymentservice.gateway;

import com.practice.paymentservice.model.Payment;
import org.springframework.http.HttpHeaders;

public interface PaymentGateway {
    String name();

    GatewayLink createLink(Payment payment);

    GatewayState fetchState(Payment payment);
    // The signature is checked first. Then we read only the event, and the id of the session that it is about.
    GatewayEvent parseEvent(String rawBody, HttpHeaders headers);
    // Gives money back for one payment. The key makes a repeated call safe.
    GatewayRefund refund(Payment payment, long amount, String refundKey);
}
