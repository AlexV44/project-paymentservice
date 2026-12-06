package com.project.payment_service.service.impl;

import com.project.payment_service.client.RandomNumberClient;
import com.project.payment_service.dto.request.PaymentCreateRequest;
import com.project.payment_service.dto.response.PaymentResponse;
import com.project.payment_service.dto.response.TotalResponse;
import com.project.payment_service.entity.Payment;
import com.project.payment_service.entity.enums.PaymentStatus;
import com.project.payment_service.kafka.PaymentEventProducer;
import com.project.payment_service.kafka.event.PaymentEvent;
import com.project.payment_service.repository.PaymentRepository;
import com.project.payment_service.service.PaymentService;
import com.project.payment_service.service.mapper.PaymentMapper;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentServiceImpl implements PaymentService {

    private final PaymentRepository paymentRepository;
    private final PaymentMapper paymentMapper;
    private final RandomNumberClient randomNumberClient;
    private final PaymentEventProducer paymentEventProducer;

    @Override
    public PaymentResponse createPayment(PaymentCreateRequest request, UUID userId) {

        var payment = paymentMapper.toEntity(request);

        payment.setUserId(userId);

        payment.setStatus(PaymentStatus.PENDING);

        var savedPayment = paymentRepository.save(payment);

        return paymentMapper.toDto(savedPayment);
    }

    @Async
    public void updatePaymentStatusAsync(UUID paymentId) {
        var payment = paymentRepository.findById(paymentId).orElse(null);
        if (payment == null) {
            log.error("Payment {} not found, status was not updated", paymentId);
            return;
        }
        if (payment.getStatus() != PaymentStatus.PENDING) {
            log.info("Payment {} already processed with status {}", paymentId, payment.getStatus());
            return;
        }

        payment.setStatus(resolveStatus());

        var saved = paymentRepository.save(payment);

        paymentEventProducer.send(new PaymentEvent(
                "CREATE_PAYMENT", saved.getId(), saved.getOrderId(),
                saved.getUserId(), saved.getStatus(),
                saved.getPaymentAmount(), saved.getTimestamp()));
    }

    @Override
    public Page<PaymentResponse> searchPayments(UUID userId, UUID orderId, PaymentStatus status, Pageable pageable) {
        Page<Payment> page = paymentRepository.search(userId, orderId, status, pageable);
        return page.map(paymentMapper::toDto);
    }

    @Override
    public TotalResponse getPaymentsTotalSumForUser(UUID userId, Instant from, Instant to) {
        BigDecimal total = paymentRepository.getTotalSumForUser(userId, from, to);
        return new TotalResponse(total);
    }

    @Override
    public TotalResponse getPaymentsTotalSumForAll(Instant from, Instant to) {
        BigDecimal total = paymentRepository.getTotalSumForAll(from, to);
        return new TotalResponse(total);
    }

    private PaymentStatus resolveStatus() {
        try {
            int number = Integer.parseInt(randomNumberClient.getRandomNumber().trim());
            return number % 2 == 0 ? PaymentStatus.SUCCESS : PaymentStatus.FAILED;
        } catch(FeignException | NumberFormatException ex) {
            log.error(ex.toString());
            return PaymentStatus.FAILED;
        }
    }
}