package com.project.payment_service.kafka.event;

import com.project.payment_service.entity.enums.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PaymentEvent(
        String eventType,
        UUID paymentId,
        UUID orderId,
        UUID userId,
        PaymentStatus status,
        BigDecimal paymentAmount,
        Instant timestamp
) {}
