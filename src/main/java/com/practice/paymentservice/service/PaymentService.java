package com.practice.paymentservice.service;

import com.practice.paymentservice.dto.CreatePaymentRequest;
import com.practice.paymentservice.exception.GatewayException;
import com.practice.paymentservice.gateway.GatewayLink;
import com.practice.paymentservice.gateway.GatewayState;
import com.practice.paymentservice.gateway.RazorpayGateway;
import com.practice.paymentservice.model.Payment;
import com.practice.paymentservice.model.PaymentStatus;
import com.practice.paymentservice.repository.PaymentRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.UUID;

@Service
public class PaymentService {

    // created = true for a new payment, false when the same key came again.
    public record Result(Payment payment, boolean created) {
    }

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final PaymentRepository repo;
    private final RazorpayGateway gateway;

    public PaymentService(PaymentRepository repo, RazorpayGateway gateway) {
        this.repo = repo;
        this.gateway = gateway;
    }

    public Payment get(String userId, UUID id) {
        return repo.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such payment"));
    }

    // Copies the request into a new row. The status starts as CREATED.
    private Payment newPayment(String userId, String key, CreatePaymentRequest request) {
        Payment payment = new Payment();
        payment.setUserId(userId);
        payment.setIdempotencyKey(key);
        payment.setOrderRef(request.orderRef());
        payment.setAmount(request.amount());
        payment.setCurrency("INR");
        payment.setDescription(request.description() == null ? "Payment for order " + request.orderRef()
                : request.description());
        return payment;
    }

    // No database transaction stays open while we wait for the gateway: three short saves.
    public Result create(String userId, String key, CreatePaymentRequest request) {
        Optional<Payment> earlier = repo.findByUserIdAndIdempotencyKey(userId, key);
        if (earlier.isPresent()) {
            return repeat(earlier.get(), request);
        }
        Payment payment = newPayment(userId, key, request);
        try {
            payment = repo.saveAndFlush(payment);
        } catch (DataIntegrityViolationException e) {
            // Two requests with the same key came at the same moment. The unique key let only one in.
            return repeat(repo.findByUserIdAndIdempotencyKey(userId, key).orElseThrow(), request);
        }

        try {
            GatewayLink link = gateway.createLink(payment);
            payment.setGatewayReference(link.id());
            payment.setPaymentUrl(link.url());
            payment.moveTo(PaymentStatus.PENDING);
        } catch (GatewayException e) {
            payment.setFailureReason(e.getMessage());
            payment.moveTo(PaymentStatus.FAILED);
            repo.save(payment);
            throw e;
        }
        return new Result(repo.save(payment), true);
    }

    // The same key is only the same payment if the order and the amount are the same too.
    private Result repeat(Payment earlier, CreatePaymentRequest request) {
        if (earlier.getAmount() != request.amount() || !earlier.getOrderRef().equals(request.orderRef())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This Idempotency-Key was already used for a different payment");
        }
        return new Result(earlier, false);
    }

    // sync
    // PENDING -> reconcile
    // anything else -> ignore
    public Payment sync(Payment payment) {
        if (payment.getStatus() != PaymentStatus.PENDING) {
            return payment;
        }
        GatewayState state = gateway.fetchState(payment);  // GET API call
        return apply(payment, state) ? repo.save(payment) : payment;
    }


    // Turns the gateway's state into our status. Returns true when our payment changed.
    private boolean apply(Payment payment, GatewayState state) {
        switch (state.status()) {
            case PAID -> {
                if (state.amountPaid() != payment.getAmount() || !payment.getCurrency().equalsIgnoreCase(state.currency())) {
                    log.warn("Payment {}: the gateway says {} {} paid, we expected {} {}. Not marked as paid.",
                            payment.getId(), state.amountPaid(), state.currency(), payment.getAmount(), payment.getCurrency());
                    return false;
                }
                payment.moveTo(PaymentStatus.PAID);
                payment.setGatewayPaymentId(state.paymentId());
            }
            case EXPIRED -> payment.moveTo(PaymentStatus.EXPIRED);
            case CANCELLED -> payment.moveTo(PaymentStatus.CANCELLED);
            case OPEN -> {
                return false; // nothing to change yet
            }
        }
        log.info("Payment {} moved to {}", payment.getId(), payment.getStatus());
        return true;
    }
}
