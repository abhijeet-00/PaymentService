package com.practice.paymentservice.dto;

import jakarta.validation.constraints.Min;

// How much to give back, in paise.
public record RefundRequest(@Min(1) long amount) {
}
