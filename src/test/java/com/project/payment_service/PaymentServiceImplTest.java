package com.project.payment_service;

import com.project.payment_service.client.RandomNumberClient;
import com.project.payment_service.dto.request.PaymentCreateRequest;
import com.project.payment_service.dto.response.PaymentResponse;
import com.project.payment_service.dto.response.TotalResponse;
import com.project.payment_service.entity.Payment;
import com.project.payment_service.entity.enums.PaymentStatus;
import com.project.payment_service.kafka.PaymentEventProducer;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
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
        return new PaymentCreateRequest(orderId, userId, new BigDecimal("25.00"));
    }

    private Payment entity() {
        return Payment.builder()
                .orderId(orderId)
                .userId(userId)
                .paymentAmount(new BigDecimal("25.00"))
                .build();
    }

    private PaymentResponse response(PaymentStatus status) {
        return new PaymentResponse(UUID.randomUUID(), orderId, userId, status,
                Instant.now(), new BigDecimal("25.00"));
    }

    @Test
    void createPayment_evenNumber_savesWithSuccessAndSendsEvent() {
        when(paymentMapper.toEntity(any())).thenReturn(entity());
        when(randomNumberClient.getRandomNumber()).thenReturn("42\n");
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentMapper.toDto(any(Payment.class))).thenReturn(response(PaymentStatus.SUCCESS));

        PaymentResponse result = paymentService.createPayment(request());

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(captor.getValue().getTimestamp()).isNotNull();
        assertThat(result.status()).isEqualTo(PaymentStatus.SUCCESS);
        verify(paymentEventProducer).send(any());
    }

    @Test
    void createPayment_oddNumber_savesWithFailed() {
        when(paymentMapper.toEntity(any())).thenReturn(entity());
        when(randomNumberClient.getRandomNumber()).thenReturn("7");
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentMapper.toDto(any(Payment.class))).thenReturn(response(PaymentStatus.FAILED));

        paymentService.createPayment(request());

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(PaymentStatus.FAILED);
    }

    @Test
    void createPayment_externalApiError_savesWithFailed() {
        when(paymentMapper.toEntity(any())).thenReturn(entity());
        when(randomNumberClient.getRandomNumber()).thenThrow(FeignException.class);
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentMapper.toDto(any(Payment.class))).thenReturn(response(PaymentStatus.FAILED));

        paymentService.createPayment(request());

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(PaymentStatus.FAILED);
    }

    @Test
    void createPayment_nonNumericResponse_savesWithFailed() {
        when(paymentMapper.toEntity(any())).thenReturn(entity());
        when(randomNumberClient.getRandomNumber()).thenReturn("quota exceeded");
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentMapper.toDto(any(Payment.class))).thenReturn(response(PaymentStatus.FAILED));

        paymentService.createPayment(request());

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(PaymentStatus.FAILED);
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