package com.practice.paymentservice.exception;

import org.springframework.web.client.RestClientResponseException;

public class GatewayException extends RuntimeException {
    public GatewayException(String message) {
        super(message);
    }

    public GatewayException(String message, Throwable cause) {
        super(message, cause);
    }

    // True when we sent the call and got no answer (a timeout, a broken connection). Then the gateway may have done it.
    // False when it said no, or when we never sent the call. Then nothing happened on its side.
    public boolean outcomeUnknown() {
        return getCause() != null && !(getCause() instanceof RestClientResponseException);
    }
}
