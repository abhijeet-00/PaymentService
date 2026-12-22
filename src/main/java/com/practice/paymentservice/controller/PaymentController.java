package com.practice.paymentservice.controller;

import com.practice.paymentservice.dto.CreatePaymentRequest;
import com.practice.paymentservice.dto.PaymentDto;
import com.practice.paymentservice.dto.RefundDto;
import com.practice.paymentservice.dto.RefundRequest;
import com.practice.paymentservice.service.PaymentService;
import com.practice.paymentservice.service.RefundService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/payments")
public class PaymentController {

    private static final Logger log = LoggerFactory.getLogger(PaymentController.class);

    private final PaymentService service;
    private final RefundService refundService;

    public PaymentController(PaymentService service, RefundService refundService) {
        this.service = service;
        this.refundService = refundService;
    }

    @PostMapping
    public ResponseEntity<PaymentDto> create(@AuthenticationPrincipal Jwt jwt,
                                             @RequestHeader("Idempotency-Key") @Size(min = 1, max = 100) String key,
                                             @Valid @RequestBody CreatePaymentRequest request) {
        PaymentService.Result result = service.create(jwt.getSubject(), key, request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(PaymentDto.from(result.payment()));
    }

    @GetMapping("/{id}")
    public PaymentDto get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return PaymentDto.from(service.get(jwt.getSubject(), id));
    }

    // The customer's browser comes back here after paying. Anyone can type this address, so it never changes a status.
    @GetMapping("/callback")
    public Map<String, String> callback(@RequestParam Map<String, String> params) {
        log.info("The browser came back from the gateway with {}. Not trusted.", params);
        return Map.of("message", "Thank you. We are checking your payment. Ask GET /payments/{id} for the status.");
    }

    // 201 for a new refund, 200 when the same Idempotency-Key came again.
    @PostMapping("/{id}/refunds")
    public ResponseEntity<RefundDto> refund(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                            @RequestHeader("Idempotency-Key") @Size(min = 1, max = 100) String key,
                                            @Valid @RequestBody RefundRequest request) {
        RefundService.Result result = refundService.refund(jwt.getSubject(), id, key, request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(RefundDto.from(result.refund()));
    }

    @GetMapping("/{id}/refunds")
    public List<RefundDto> refunds(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return refundService.list(jwt.getSubject(), id).stream().map(RefundDto::from).toList();
    }
}