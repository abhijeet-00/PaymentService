package com.practice.paymentservice.gateway;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;

// Spring gives us every PaymentGateway that exists. We keep them by name, and hand out the right one.
@Component
public class GatewayRegistry {

    private final Map<String, PaymentGateway> byName;

    public GatewayRegistry(List<PaymentGateway> gateways) {
        this.byName = gateways.stream().collect(Collectors.toMap(PaymentGateway::name, gateway -> gateway));
    }

    public PaymentGateway get(String name) {
        PaymentGateway gateway = name == null ? null : byName.get(name.toUpperCase());
        if (gateway == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Unknown gateway: " + name + ". Use one of " + new TreeSet<>(byName.keySet()));
        }
        return gateway;
    }
}