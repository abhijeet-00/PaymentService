package com.practice.paymentservice.service;

import com.practice.paymentservice.model.Payment;
import com.practice.paymentservice.model.PaymentStatus;
import com.practice.paymentservice.repository.PaymentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Component
public class ReconciliationJob {
    private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);

    private final PaymentRepository repo;
    private final PaymentService service;
    private final long minAgeMinutes;

    public ReconciliationJob(PaymentRepository repo, PaymentService service,
                             @Value("${payment.reconcile.min-age-minutes}") long minAgeMinutes) {
        this.repo = repo;
        this.service = service;
        this.minAgeMinutes = minAgeMinutes;
    }

    @Scheduled(fixedDelayString = "${payment.reconcile.interval}")
    public void run() {
        List<Payment> waiting = repo.findByStatusAndCreatedAtBefore(PaymentStatus.PENDING,
                Instant.now().minus(Duration.ofMinutes(minAgeMinutes)));
        for (Payment payment : waiting) {
            try {
                service.sync(payment);
            } catch (RuntimeException e) {
                log.warn("Could not check payment {}: {}", payment.getId(), e.getMessage());
            }
        }
        if (!waiting.isEmpty()) {
            log.info("Reconciliation: asked the gateway about {} waiting payments", waiting.size());
        }
    }
}
