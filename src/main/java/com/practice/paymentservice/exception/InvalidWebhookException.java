package com.practice.paymentservice.exception;

// The signature of a webhook call is wrong, or missing, or too old. The call is refused with 400.
public class InvalidWebhookException extends RuntimeException {

    public InvalidWebhookException(String message) {
        super(message);
    }
}
