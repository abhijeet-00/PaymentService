package com.practice.paymentservice.service;

import com.practice.paymentservice.dto.CreatePaymentRequest;
import com.practice.paymentservice.exception.GatewayException;
import com.practice.paymentservice.gateway.*;
import com.practice.paymentservice.model.Payment;
import com.practice.paymentservice.model.PaymentStatus;
import com.practice.paymentservice.repository.PaymentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    @Mock
    private PaymentRepository repo;

    @Mock
    private GatewayRegistry gateways;

    @Mock
    private PaymentGateway gateway;

    @InjectMocks
    private PaymentService service;

    private final String userId = "user-1";
    private final String key = "idem-key-1";
    private final UUID paymentId = UUID.randomUUID();

    private CreatePaymentRequest request;
    private Payment pendingPayment;

    @BeforeEach
    void setUp() {
        request = new CreatePaymentRequest("order-123", 49900L, null, "RAZORPAY", "INR");
        pendingPayment = newPaymentInStatus(PaymentStatus.PENDING);
        lenient().when(gateway.name()).thenReturn("RAZORPAY");
    }

    private Payment newPaymentInStatus(PaymentStatus status) {
        Payment p = new Payment();
        p.setUserId(userId);
        p.setIdempotencyKey(key);
        p.setOrderRef("order-123");
        p.setAmount(49900L);
        p.setCurrency("INR");
        p.setGateway("RAZORPAY");
        p.setDescription("Payment for order order-123");
        if (status == PaymentStatus.PENDING) {
            p.moveTo(PaymentStatus.PENDING);
        } else if (status == PaymentStatus.PAID) {
            p.moveTo(PaymentStatus.PENDING);
            p.moveTo(PaymentStatus.PAID);
        } else if (status == PaymentStatus.FAILED) {
            p.moveTo(PaymentStatus.FAILED);
        } else if (status == PaymentStatus.EXPIRED) {
            p.moveTo(PaymentStatus.PENDING);
            p.moveTo(PaymentStatus.EXPIRED);
        } else if (status == PaymentStatus.CANCELLED) {
            p.moveTo(PaymentStatus.PENDING);
            p.moveTo(PaymentStatus.CANCELLED);
        }
        // CREATED is the default
        return p;
    }

    // -------------------- get --------------------

    @Test
    void get_returnsPayment_whenFound() {
        Payment payment = new Payment();
        when(repo.findByIdAndUserId(paymentId, userId)).thenReturn(Optional.of(payment));

        Payment result = service.get(userId, paymentId);

        assertSame(payment, result);
        verify(repo).findByIdAndUserId(paymentId, userId);
    }

    @Test
    void get_throwsNotFound_whenMissing() {
        when(repo.findByIdAndUserId(paymentId, userId)).thenReturn(Optional.empty());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.get(userId, paymentId));

        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
        assertEquals("No such payment", ex.getReason());
    }

    // -------------------- create (happy path / covers newPayment) --------------------

    @Test
    void create_createsPendingPayment_whenNewAndGatewaySucceeds() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(repo.findByUserIdAndIdempotencyKey(userId, key)).thenReturn(Optional.empty());
        when(repo.saveAndFlush(any(Payment.class))).thenAnswer(inv -> {
            Payment p = inv.getArgument(0);
            assertEquals(PaymentStatus.CREATED, p.getStatus(), "payment should be persisted as CREATED before gateway call");
            return p;
        });
        when(gateway.createLink(any(Payment.class))).thenReturn(new GatewayLink("plink_123", "https://pay.example/plink_123"));
        when(repo.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        PaymentService.Result result = service.create(userId, key, request);

        assertTrue(result.created());
        Payment saved = result.payment();
        assertEquals(PaymentStatus.PENDING, saved.getStatus());
        assertEquals("plink_123", saved.getGatewayReference());
        assertEquals("https://pay.example/plink_123", saved.getPaymentUrl());
        assertEquals(userId, saved.getUserId());
        assertEquals(key, saved.getIdempotencyKey());
        assertEquals("order-123", saved.getOrderRef());
        assertEquals(49900L, saved.getAmount());
        assertEquals("INR", saved.getCurrency());
        assertEquals("RAZORPAY", saved.getGateway());
        assertEquals("Payment for order order-123", saved.getDescription()); // default description

        verify(repo).saveAndFlush(any(Payment.class));
        verify(gateway).createLink(any(Payment.class));
        verify(repo).save(saved);
    }

    @Test
    void create_usesProvidedDescription_whenPresent() {
        CreatePaymentRequest reqWithDesc = new CreatePaymentRequest("order-123", 49900L, "Custom desc", "RAZORPAY", "INR");
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(repo.findByUserIdAndIdempotencyKey(userId, key)).thenReturn(Optional.empty());
        when(repo.saveAndFlush(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(gateway.createLink(any(Payment.class))).thenReturn(new GatewayLink("plink_1", "https://pay"));
        when(repo.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        PaymentService.Result result = service.create(userId, key, reqWithDesc);

        assertEquals("Custom desc", result.payment().getDescription());
    }

    // -------------------- create (negative) --------------------

    @Test
    void create_marksFailedAndRethrows_whenGatewayCreateLinkFails() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(repo.findByUserIdAndIdempotencyKey(userId, key)).thenReturn(Optional.empty());
        when(repo.saveAndFlush(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(gateway.createLink(any(Payment.class))).thenThrow(new GatewayException("gateway down"));
        when(repo.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        GatewayException ex = assertThrows(GatewayException.class,
                () -> service.create(userId, key, request));

        assertEquals("gateway down", ex.getMessage());
        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(repo).save(captor.capture());
        Payment failed = captor.getValue();
        assertEquals(PaymentStatus.FAILED, failed.getStatus());
        assertEquals("gateway down", failed.getFailureReason());
        // only the failure save should happen (no second "success" save)
        verify(repo, times(1)).save(any(Payment.class));
    }

    @Test
    void create_throwsBadRequest_whenGatewayUnknown() {
        when(gateways.get("UNKNOWN")).thenThrow(
                new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown gateway: UNKNOWN. Use one of [RAZORPAY]"));
        CreatePaymentRequest badReq = new CreatePaymentRequest("order-123", 49900L, null, "UNKNOWN", "INR");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(userId, key, badReq));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(repo, never()).findByUserIdAndIdempotencyKey(any(), any());
        verify(repo, never()).saveAndFlush(any());
        verify(repo, never()).save(any());
    }

    @Test
    void create_returnsExistingOnUniqueKeyRace_whenConcurrentInsertConflicts() {
        Payment existing = newPaymentInStatus(PaymentStatus.PENDING);
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(repo.findByUserIdAndIdempotencyKey(userId, key))
                .thenReturn(Optional.empty())   // first check
                .thenReturn(Optional.of(existing)); // after race
        when(repo.saveAndFlush(any(Payment.class))).thenThrow(new DataIntegrityViolationException("duplicate key"));

        PaymentService.Result result = service.create(userId, key, request);

        assertFalse(result.created());
        assertSame(existing, result.payment());
        verify(gateway, never()).createLink(any());
        verify(repo, never()).save(any());
    }

    // -------------------- repeat (idempotency, via create) --------------------

    @Test
    void create_returnsExisting_whenSameKeyAndSameRequest() {
        Payment existing = newPaymentInStatus(PaymentStatus.PENDING);
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(repo.findByUserIdAndIdempotencyKey(userId, key)).thenReturn(Optional.of(existing));

        PaymentService.Result result = service.create(userId, key, request);

        assertFalse(result.created());
        assertSame(existing, result.payment());
        verify(repo, never()).saveAndFlush(any());
        verify(repo, never()).save(any());
        verify(gateway, never()).createLink(any());
    }

    @Test
    void create_throwsConflict_whenSameKeyButDifferentAmount() {
        Payment existing = newPaymentInStatus(PaymentStatus.PENDING);
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(repo.findByUserIdAndIdempotencyKey(userId, key)).thenReturn(Optional.of(existing));
        CreatePaymentRequest differentAmount = new CreatePaymentRequest("order-123", 100L, null, "RAZORPAY", "INR");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(userId, key, differentAmount));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("This Idempotency-Key was already used for a different payment", ex.getReason());
    }

    @Test
    void create_throwsConflict_whenSameKeyButDifferentOrderRef() {
        Payment existing = newPaymentInStatus(PaymentStatus.PENDING);
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(repo.findByUserIdAndIdempotencyKey(userId, key)).thenReturn(Optional.of(existing));
        CreatePaymentRequest differentOrder = new CreatePaymentRequest("order-OTHER", 49900L, null, "RAZORPAY", "INR");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(userId, key, differentOrder));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void create_throwsConflict_whenSameKeyButDifferentCurrency() {
        Payment existing = newPaymentInStatus(PaymentStatus.PENDING);
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(repo.findByUserIdAndIdempotencyKey(userId, key)).thenReturn(Optional.of(existing));
        CreatePaymentRequest differentCurrency = new CreatePaymentRequest("order-123", 49900L, null, "RAZORPAY", "USD");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(userId, key, differentCurrency));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void create_throwsConflict_whenSameKeyButDifferentGateway() {
        Payment existing = newPaymentInStatus(PaymentStatus.PENDING);
        when(gateways.get("STRIPE")).thenReturn(gateway);
        when(repo.findByUserIdAndIdempotencyKey(userId, key)).thenReturn(Optional.of(existing));
        CreatePaymentRequest differentGateway = new CreatePaymentRequest("order-123", 49900L, null, "STRIPE", "INR");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(userId, key, differentGateway));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    // -------------------- sync --------------------

    @Test
    void sync_returnsPaymentUnchanged_whenStatusNotPending() {
        Payment paid = newPaymentInStatus(PaymentStatus.PAID);

        Payment result = service.sync(paid);

        assertSame(paid, result);
        assertEquals(PaymentStatus.PAID, result.getStatus());
        verifyNoInteractions(gateways);
        verify(repo, never()).save(any());
    }

    @Test
    void sync_marksPaidAndSaves_whenGatewayReportsPaidWithMatchingAmountAndCurrency() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.fetchState(pendingPayment)).thenReturn(new GatewayState(GatewayStatus.PAID, 49900L, "inr", "pay_123"));
        when(repo.save(pendingPayment)).thenReturn(pendingPayment);

        Payment result = service.sync(pendingPayment);

        assertEquals(PaymentStatus.PAID, result.getStatus());
        assertEquals("pay_123", result.getGatewayPaymentId());
        verify(repo).save(pendingPayment);
    }

    @Test
    void sync_doesNotMarkPaid_whenGatewayReportsPaidButAmountMismatch() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.fetchState(pendingPayment)).thenReturn(new GatewayState(GatewayStatus.PAID, 100L, "INR", "pay_123"));

        Payment result = service.sync(pendingPayment);

        assertEquals(PaymentStatus.PENDING, result.getStatus());
        assertNull(result.getGatewayPaymentId());
        verify(repo, never()).save(any());
        assertSame(pendingPayment, result);
    }

    @Test
    void sync_doesNotMarkPaid_whenGatewayReportsPaidButCurrencyMismatch() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.fetchState(pendingPayment)).thenReturn(new GatewayState(GatewayStatus.PAID, 49900L, "USD", "pay_123"));

        Payment result = service.sync(pendingPayment);

        assertEquals(PaymentStatus.PENDING, result.getStatus());
        assertNull(result.getGatewayPaymentId());
        verify(repo, never()).save(any());
    }

    @Test
    void sync_marksExpiredAndSaves_whenGatewayReportsExpired() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.fetchState(pendingPayment)).thenReturn(new GatewayState(GatewayStatus.EXPIRED, 0L, "INR", null));
        when(repo.save(pendingPayment)).thenReturn(pendingPayment);

        Payment result = service.sync(pendingPayment);

        assertEquals(PaymentStatus.EXPIRED, result.getStatus());
        verify(repo).save(pendingPayment);
    }

    @Test
    void sync_marksCancelledAndSaves_whenGatewayReportsCancelled() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.fetchState(pendingPayment)).thenReturn(new GatewayState(GatewayStatus.CANCELLED, 0L, "INR", null));
        when(repo.save(pendingPayment)).thenReturn(pendingPayment);

        Payment result = service.sync(pendingPayment);

        assertEquals(PaymentStatus.CANCELLED, result.getStatus());
        verify(repo).save(pendingPayment);
    }

    @Test
    void sync_returnsUnchanged_whenGatewayReportsOpen() {
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.fetchState(pendingPayment)).thenReturn(new GatewayState(GatewayStatus.OPEN, 0L, "INR", null));

        Payment result = service.sync(pendingPayment);

        assertSame(pendingPayment, result);
        assertEquals(PaymentStatus.PENDING, result.getStatus());
        verify(repo, never()).save(any());
    }

    @Test
    void sync_returnsReloadedPayment_whenOptimisticLockOccursOnSave() {
        Payment reloaded = newPaymentInStatus(PaymentStatus.PAID);
        when(gateways.get("RAZORPAY")).thenReturn(gateway);
        when(gateway.fetchState(pendingPayment)).thenReturn(new GatewayState(GatewayStatus.PAID, 49900L, "INR", "pay_123"));
        when(repo.save(pendingPayment)).thenThrow(new ObjectOptimisticLockingFailureException(Payment.class, paymentId));
        when(repo.findById(pendingPayment.getId())).thenReturn(Optional.of(reloaded));

        Payment result = service.sync(pendingPayment);

        assertSame(reloaded, result);
        verify(repo).findById(pendingPayment.getId());
    }
}
