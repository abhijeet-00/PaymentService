package com.practice.paymentservice.service;

import com.practice.paymentservice.dto.CreatePaymentRequest;
import com.practice.paymentservice.exception.GatewayException;
import com.practice.paymentservice.gateway.*;
import com.practice.paymentservice.model.Payment;
import com.practice.paymentservice.model.PaymentStatus;
import com.practice.paymentservice.repository.PaymentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
@Import(PaymentServiceIntegrationTest.MockRegistryConfig.class)
class PaymentServiceIntegrationTest {

    @TestConfiguration
    static class MockRegistryConfig {
        @Bean
        @Primary
        GatewayRegistry gatewayRegistry() {
            return Mockito.mock(GatewayRegistry.class);
        }
    }

    @Autowired
    private PaymentService service;

    @Autowired
    private PaymentRepository repo;

    @Autowired
    private GatewayRegistry gateways; // primary mock

    private PaymentGateway gateway;

    private final String userId = "user-1";
    private final String key = "idem-key-1";

    @BeforeEach
    void setUp() {
        repo.deleteAll();
        Mockito.reset(gateways);
        gateway = mock(PaymentGateway.class);
        lenient().when(gateway.name()).thenReturn("RAZORPAY");
    }

    private CreatePaymentRequest request(String orderRef, long amount, String description, String gatewayName, String currency) {
        return new CreatePaymentRequest(orderRef, amount, description, gatewayName, currency);
    }

    private CreatePaymentRequest defaultRequest() {
        return request("order-123", 49900L, null, "RAZORPAY", "INR");
    }

    private Payment pendingPayment(String owner, String idemKey) {
        Payment p = new Payment();
        p.setUserId(owner);
        p.setIdempotencyKey(idemKey);
        p.setOrderRef("order-123");
        p.setAmount(49900L);
        p.setCurrency("INR");
        p.setGateway("RAZORPAY");
        p.setDescription("Payment for order order-123");
        p.moveTo(PaymentStatus.PENDING);
        return repo.saveAndFlush(p);
    }

    // -------------------- get --------------------

    @Test
    void get_returnsPayment_whenFound() {
        Payment saved = pendingPayment(userId, key);

        Payment result = service.get(userId, saved.getId());

        assertEquals(saved.getId(), result.getId());
        assertEquals(userId, result.getUserId());
        assertEquals(PaymentStatus.PENDING, result.getStatus());
        assertEquals(49900L, result.getAmount());
    }

    @Test
    void get_throwsNotFound_whenMissing() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.get(userId, UUID.randomUUID()));

        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
        assertEquals("No such payment", ex.getReason());
    }

    @Test
    void get_throwsNotFound_whenPaymentBelongsToDifferentUser() {
        Payment saved = pendingPayment("other-user", key);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.get(userId, saved.getId()));

        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
    }

    // -------------------- create (positive / covers newPayment) --------------------

    @Test
    void create_persistsPendingPayment_whenNewAndGatewaySucceeds() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.createLink(any(Payment.class))).thenReturn(new GatewayLink("plink_123", "https://pay.example/plink_123"));

        PaymentService.Result result = service.create(userId, key, defaultRequest());

        assertTrue(result.created());
        assertNotNull(result.payment().getId());

        Payment fromDb = repo.findById(result.payment().getId()).orElseThrow();
        assertEquals(PaymentStatus.PENDING, fromDb.getStatus());
        assertEquals("plink_123", fromDb.getGatewayReference());
        assertEquals("https://pay.example/plink_123", fromDb.getPaymentUrl());
        assertEquals(userId, fromDb.getUserId());
        assertEquals(key, fromDb.getIdempotencyKey());
        assertEquals("order-123", fromDb.getOrderRef());
        assertEquals(49900L, fromDb.getAmount());
        assertEquals("INR", fromDb.getCurrency());
        assertEquals("RAZORPAY", fromDb.getGateway());
        assertEquals("Payment for order order-123", fromDb.getDescription());
        verify(gateway).createLink(any(Payment.class));
    }

    @Test
    void create_usesProvidedDescription_whenPresent() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.createLink(any(Payment.class))).thenReturn(new GatewayLink("plink_1", "https://pay"));

        PaymentService.Result result = service.create(userId, key,
                request("order-123", 49900L, "Custom desc", "RAZORPAY", "INR"));

        Payment fromDb = repo.findById(result.payment().getId()).orElseThrow();
        assertEquals("Custom desc", fromDb.getDescription());
    }

    // -------------------- create (negative) --------------------

    @Test
    void create_marksFailedAndPersists_whenGatewayCreateLinkFails() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.createLink(any(Payment.class))).thenThrow(new GatewayException("gateway down"));

        GatewayException ex = assertThrows(GatewayException.class,
                () -> service.create(userId, key, defaultRequest()));

        assertEquals("gateway down", ex.getMessage());
        assertEquals(1, repo.count());
        Payment fromDb = repo.findAll().get(0);
        assertEquals(PaymentStatus.FAILED, fromDb.getStatus());
        assertEquals("gateway down", fromDb.getFailureReason());
        assertNull(fromDb.getGatewayReference());
    }

    @Test
    void create_throwsBadRequest_whenGatewayUnknown() {
        when(gateways.get("UNKNOWN")).thenThrow(
                new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown gateway: UNKNOWN. Use one of [RAZORPAY]"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(userId, key, request("order-123", 49900L, null, "UNKNOWN", "INR")));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals(0, repo.count());
    }

    // -------------------- repeat / idempotency (via create) --------------------

    @Test
    void create_returnsExisting_whenSameKeyAndSameRequest() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.createLink(any(Payment.class))).thenReturn(new GatewayLink("plink_123", "https://pay.example/plink_123"));

        PaymentService.Result first = service.create(userId, key, defaultRequest());
        PaymentService.Result second = service.create(userId, key, defaultRequest());

        assertTrue(first.created());
        assertFalse(second.created());
        assertEquals(first.payment().getId(), second.payment().getId());
        assertEquals(1, repo.count());
        verify(gateway, times(1)).createLink(any(Payment.class)); // gateway called only once
    }

    @Test
    void create_throwsConflict_whenSameKeyButDifferentAmount() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.createLink(any(Payment.class))).thenReturn(new GatewayLink("plink_123", "https://pay.example/plink_123"));
        service.create(userId, key, defaultRequest());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(userId, key, request("order-123", 100L, null, "RAZORPAY", "INR")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("This Idempotency-Key was already used for a different payment", ex.getReason());
        assertEquals(1, repo.count());
    }

    @Test
    void create_throwsConflict_whenSameKeyButDifferentOrderRef() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.createLink(any(Payment.class))).thenReturn(new GatewayLink("plink_123", "https://pay.example/plink_123"));
        service.create(userId, key, defaultRequest());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(userId, key, request("order-OTHER", 49900L, null, "RAZORPAY", "INR")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void create_throwsConflict_whenSameKeyButDifferentCurrency() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.createLink(any(Payment.class))).thenReturn(new GatewayLink("plink_123", "https://pay.example/plink_123"));
        service.create(userId, key, defaultRequest());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(userId, key, request("order-123", 49900L, null, "RAZORPAY", "USD")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void create_throwsConflict_whenSameKeyButDifferentGateway() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.createLink(any(Payment.class))).thenReturn(new GatewayLink("plink_123", "https://pay.example/plink_123"));
        service.create(userId, key, defaultRequest());

        when(gateways.get("STRIPE")).thenReturn(gateway); // resolve different gateway name
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(userId, key, request("order-123", 49900L, null, "STRIPE", "INR")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void create_returnsExistingOnUniqueConstraintRace_whenConcurrentInsertConflicts() {
        // Deterministic simulation of the race branch: first lookup misses, saveAndFlush hits unique constraint,
        // then second lookup returns the existing row. Uses a local service wired with a mocked repo.
        PaymentRepository raceRepo = mock(PaymentRepository.class);
        GatewayRegistry raceGateways = mock(GatewayRegistry.class);
        PaymentGateway raceGateway = mock(PaymentGateway.class);
        PaymentService raceService = new PaymentService(raceRepo, raceGateways);

        Payment existing = new Payment();
        existing.setUserId(userId);
        existing.setIdempotencyKey(key);
        existing.setOrderRef("order-123");
        existing.setAmount(49900L);
        existing.setCurrency("INR");
        existing.setGateway("RAZORPAY");

        when(raceGateway.name()).thenReturn("RAZORPAY");
        when(raceGateways.get("RAZORPAY")).thenReturn(raceGateway);
        when(raceRepo.findByUserIdAndIdempotencyKey(userId, key))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(existing));
        when(raceRepo.saveAndFlush(any(Payment.class))).thenThrow(new DataIntegrityViolationException("duplicate key"));

        PaymentService.Result result = raceService.create(userId, key, defaultRequest());

        assertFalse(result.created());
        assertSame(existing, result.payment());
        verify(raceGateway, never()).createLink(any());
        verify(raceRepo, never()).save(any());
    }

    // -------------------- sync --------------------

    @Test
    void sync_returnsUnchanged_whenStatusNotPending() {
        Payment paid = pendingPayment(userId, key);
        paid.moveTo(PaymentStatus.PAID);
        repo.saveAndFlush(paid);

        Payment result = service.sync(paid);

        assertEquals(PaymentStatus.PAID, result.getStatus());
        verifyNoInteractions(gateways);
    }

    @Test
    void sync_marksPaidAndPersists_whenGatewayReportsPaidWithMatchingAmountAndCurrency() {
        Payment pending = pendingPayment(userId, key);
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.fetchState(any(Payment.class))).thenReturn(new GatewayState(GatewayStatus.PAID, 49900L, "inr", "pay_123"));

        Payment result = service.sync(pending);

        assertEquals(PaymentStatus.PAID, result.getStatus());
        assertEquals("pay_123", result.getGatewayPaymentId());
        Payment fromDb = repo.findById(pending.getId()).orElseThrow();
        assertEquals(PaymentStatus.PAID, fromDb.getStatus());
        assertEquals("pay_123", fromDb.getGatewayPaymentId());
    }

    @Test
    void sync_doesNotMarkPaid_whenGatewayReportsPaidButAmountMismatch() {
        Payment pending = pendingPayment(userId, key);
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.fetchState(any(Payment.class))).thenReturn(new GatewayState(GatewayStatus.PAID, 100L, "INR", "pay_123"));

        Payment result = service.sync(pending);

        assertEquals(PaymentStatus.PENDING, result.getStatus());
        assertNull(result.getGatewayPaymentId());
        Payment fromDb = repo.findById(pending.getId()).orElseThrow();
        assertEquals(PaymentStatus.PENDING, fromDb.getStatus());
        assertNull(fromDb.getGatewayPaymentId());
    }

    @Test
    void sync_doesNotMarkPaid_whenGatewayReportsPaidButCurrencyMismatch() {
        Payment pending = pendingPayment(userId, key);
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.fetchState(any(Payment.class))).thenReturn(new GatewayState(GatewayStatus.PAID, 49900L, "USD", "pay_123"));

        Payment result = service.sync(pending);

        assertEquals(PaymentStatus.PENDING, result.getStatus());
        Payment fromDb = repo.findById(pending.getId()).orElseThrow();
        assertEquals(PaymentStatus.PENDING, fromDb.getStatus());
    }

    @Test
    void sync_marksExpiredAndPersists_whenGatewayReportsExpired() {
        Payment pending = pendingPayment(userId, key);
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.fetchState(any(Payment.class))).thenReturn(new GatewayState(GatewayStatus.EXPIRED, 0L, "INR", null));

        service.sync(pending);

        Payment fromDb = repo.findById(pending.getId()).orElseThrow();
        assertEquals(PaymentStatus.EXPIRED, fromDb.getStatus());
    }

    @Test
    void sync_marksCancelledAndPersists_whenGatewayReportsCancelled() {
        Payment pending = pendingPayment(userId, key);
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.fetchState(any(Payment.class))).thenReturn(new GatewayState(GatewayStatus.CANCELLED, 0L, "INR", null));

        service.sync(pending);

        Payment fromDb = repo.findById(pending.getId()).orElseThrow();
        assertEquals(PaymentStatus.CANCELLED, fromDb.getStatus());
    }

    @Test
    void sync_returnsUnchanged_whenGatewayReportsOpen() {
        Payment pending = pendingPayment(userId, key);
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.fetchState(any(Payment.class))).thenReturn(new GatewayState(GatewayStatus.OPEN, 0L, "INR", null));

        Payment result = service.sync(pending);

        assertEquals(PaymentStatus.PENDING, result.getStatus());
        Payment fromDb = repo.findById(pending.getId()).orElseThrow();
        assertEquals(PaymentStatus.PENDING, fromDb.getStatus());
    }

    @Test
    void sync_returnsReloadedPayment_whenOptimisticLockOccurs() {
        // Real optimistic-lock scenario: stale instance loses to a concurrent update.
        Payment pending = pendingPayment(userId, key);
        Payment stale = repo.findById(pending.getId()).orElseThrow(); // detached snapshot

        // Concurrent winner updates the same row first (bumps version in DB).
        Payment winner = repo.findById(pending.getId()).orElseThrow();
        winner.moveTo(PaymentStatus.CANCELLED);
        repo.saveAndFlush(winner);

        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.fetchState(any(Payment.class))).thenReturn(new GatewayState(GatewayStatus.PAID, 49900L, "INR", "pay_123"));

        Payment result = service.sync(stale);

        // Service catches OptimisticLockingFailureException and reloads the current row.
        assertEquals(PaymentStatus.CANCELLED, result.getStatus());
        assertNull(result.getGatewayPaymentId()); // winner was CANCELLED, not PAID
        Payment fromDb = repo.findById(pending.getId()).orElseThrow();
        assertEquals(PaymentStatus.CANCELLED, fromDb.getStatus());
    }
}
