package com.project.payment_service;

import com.project.payment_service.client.RandomNumberClient;
import com.project.payment_service.dto.request.PaymentCreateRequest;
import com.project.payment_service.dto.response.PaymentResponse;
import com.project.payment_service.dto.response.TotalResponse;
import com.project.payment_service.entity.Payment;
import com.project.payment_service.entity.enums.PaymentStatus;
import com.project.payment_service.kafka.PaymentEventProducer;
import com.project.payment_service.kafka.event.PaymentEvent;
import com.project.payment_service.repository.PaymentRepository;
import com.project.payment_service.service.impl.PaymentServiceImpl;
import com.project.payment_service.service.mapper.PaymentMapper;
import feign.FeignException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentServiceImplTest {

    @Mock private PaymentRepository paymentRepository;
    @Mock private PaymentMapper paymentMapper;
    @Mock private RandomNumberClient randomNumberClient;
    @Mock private PaymentEventProducer paymentEventProducer;

    @InjectMocks private PaymentServiceImpl paymentService;

    private final UUID userId = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();

    private PaymentCreateRequest request() {
        return new PaymentCreateRequest(orderId, new BigDecimal("25.00"));
    }

    private Payment entity() {
        return Payment.builder()
                .orderId(orderId)
                .paymentAmount(new BigDecimal("25.00"))
                .build();
    }

    private Payment pending() {
        Payment payment = entity();
        payment.setUserId(userId);
        payment.setStatus(PaymentStatus.PENDING);
        return payment;
    }

    private PaymentResponse response(PaymentStatus status) {
        return new PaymentResponse(UUID.randomUUID(), orderId, userId, status,
                Instant.now(), new BigDecimal("25.00"));
    }

    @Test
    void createPayment_savesPending_andDoesNotCallExternalApi() {
        when(paymentMapper.toEntity(any())).thenReturn(entity());
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentMapper.toDto(any(Payment.class))).thenReturn(response(PaymentStatus.PENDING));

        PaymentResponse result = paymentService.createPayment(request(), userId);

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        assertThat(captor.getValue().getUserId()).isEqualTo(userId);
        assertThat(captor.getValue().getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(captor.getValue().getTimestamp()).isNotNull();
        assertThat(result.status()).isEqualTo(PaymentStatus.PENDING);
        verifyNoInteractions(randomNumberClient, paymentEventProducer);
    }

    @Test
    void updatePaymentStatusAsync_evenNumber_savesSuccessAndSendsEvent() {
        Payment payment = pending();
        when(paymentRepository.findById(payment.getId())).thenReturn(Optional.of(payment));
        when(randomNumberClient.getRandomNumber()).thenReturn("42\n");
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        paymentService.updatePaymentStatusAsync(payment.getId());

        ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(PaymentStatus.SUCCESS);

        ArgumentCaptor<PaymentEvent> event = ArgumentCaptor.forClass(PaymentEvent.class);
        verify(paymentEventProducer).send(event.capture());
        assertThat(event.getValue().status()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(event.getValue().orderId()).isEqualTo(orderId);
    }

    @Test
    void updatePaymentStatusAsync_oddNumber_savesFailed() {
        Payment payment = pending();
        when(paymentRepository.findById(payment.getId())).thenReturn(Optional.of(payment));
        when(randomNumberClient.getRandomNumber()).thenReturn("7");
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        paymentService.updatePaymentStatusAsync(payment.getId());

        ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(PaymentStatus.FAILED);
    }

    @Test
    void updatePaymentStatusAsync_externalApiError_savesFailed() {
        Payment payment = pending();
        when(paymentRepository.findById(payment.getId())).thenReturn(Optional.of(payment));
        when(randomNumberClient.getRandomNumber()).thenThrow(FeignException.class);
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        paymentService.updatePaymentStatusAsync(payment.getId());

        ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(PaymentStatus.FAILED);
    }

    @Test
    void updatePaymentStatusAsync_nonNumericResponse_savesFailed() {
        Payment payment = pending();
        when(paymentRepository.findById(payment.getId())).thenReturn(Optional.of(payment));
        when(randomNumberClient.getRandomNumber()).thenReturn("quota exceeded");
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        paymentService.updatePaymentStatusAsync(payment.getId());

        ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(PaymentStatus.FAILED);
    }

    @Test
    void updatePaymentStatusAsync_paymentNotFound_doesNothing() {
        UUID id = UUID.randomUUID();
        when(paymentRepository.findById(id)).thenReturn(Optional.empty());

        paymentService.updatePaymentStatusAsync(id);

        verify(paymentRepository, never()).save(any());
        verifyNoInteractions(randomNumberClient, paymentEventProducer);
    }

    @Test
    void updatePaymentStatusAsync_alreadyProcessed_doesNothing() {
        Payment payment = pending();
        payment.setStatus(PaymentStatus.SUCCESS);
        when(paymentRepository.findById(payment.getId())).thenReturn(Optional.of(payment));

        paymentService.updatePaymentStatusAsync(payment.getId());

        verify(paymentRepository, never()).save(any());
        verifyNoInteractions(randomNumberClient, paymentEventProducer);
    }

    @Test
    void searchPayments_returnsMappedPage() {
        Pageable pageable = PageRequest.of(0, 10);
        Payment payment = entity();
        PaymentResponse dto = response(PaymentStatus.SUCCESS);

        when(paymentRepository.search(userId, orderId, PaymentStatus.SUCCESS, pageable))
                .thenReturn(new PageImpl<>(List.of(payment), pageable, 1));
        when(paymentMapper.toDto(payment)).thenReturn(dto);

        Page<PaymentResponse> result =
                paymentService.searchPayments(userId, orderId, PaymentStatus.SUCCESS, pageable);

        assertThat(result.getContent()).containsExactly(dto);
        assertThat(result.getTotalElements()).isEqualTo(1);
    }

    @Test
    void searchPayments_noResults_returnsEmptyPage() {
        Pageable pageable = PageRequest.of(0, 10);
        when(paymentRepository.search(null, null, null, pageable)).thenReturn(Page.empty());

        Page<PaymentResponse> result = paymentService.searchPayments(null, null, null, pageable);

        assertThat(result).isEmpty();
    }

    @Test
    void getPaymentsTotalSumForUser_returnsSum() {
        Instant from = Instant.parse("2026-11-01T00:00:00Z");
        Instant to = Instant.parse("2026-11-30T23:59:59Z");
        when(paymentRepository.getTotalSumForUser(userId, from, to)).thenReturn(new BigDecimal("125.50"));

        TotalResponse result = paymentService.getPaymentsTotalSumForUser(userId, from, to);

        assertThat(result.total()).isEqualByComparingTo("125.50");
    }

    @Test
    void getPaymentsTotalSumForUser_noPayments_returnsZero() {
        Instant from = Instant.parse("2026-11-01T00:00:00Z");
        Instant to = Instant.parse("2026-11-30T23:59:59Z");
        when(paymentRepository.getTotalSumForUser(userId, from, to)).thenReturn(BigDecimal.ZERO);

        assertThat(paymentService.getPaymentsTotalSumForUser(userId, from, to).total())
                .isEqualByComparingTo("0");
    }

    @Test
    void getPaymentsTotalSumForAll_returnsSum() {
        Instant from = Instant.parse("2026-11-01T00:00:00Z");
        Instant to = Instant.parse("2026-11-30T23:59:59Z");
        when(paymentRepository.getTotalSumForAll(from, to)).thenReturn(new BigDecimal("999.99"));

        TotalResponse result = paymentService.getPaymentsTotalSumForAll(from, to);

        assertThat(result.total()).isEqualByComparingTo("999.99");
    }
}