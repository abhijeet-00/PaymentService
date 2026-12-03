package com.practice.paymentservice.gateway;

import com.practice.paymentservice.model.Payment;

public interface PaymentGateway {
    String name();

    GatewayLink createLink(Payment payment);

    GatewayState fetchState(Payment payment);
}
