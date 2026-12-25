package com.project.payment_service.controller;

import com.project.payment_service.dto.request.PaymentCreateRequest;
import com.project.payment_service.dto.response.PaymentResponse;
import com.project.payment_service.dto.response.TotalResponse;
import com.project.payment_service.entity.enums.PaymentStatus;
import com.project.payment_service.service.PaymentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/payments")
public class PaymentController {

    private final PaymentService paymentService;

    @PostMapping
    @PreAuthorize("hasAnyRole('user', 'admin')")
    public ResponseEntity<PaymentResponse> createPayment(
            @Valid @RequestBody PaymentCreateRequest request,
            Authentication authentication) {

        UUID userId = UUID.fromString(authentication.getName());

        PaymentResponse response = paymentService.createPayment(request, userId);

        paymentService.updatePaymentStatusAsync(response.id());

        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('user', 'admin')")
    public ResponseEntity<Page<PaymentResponse>> searchPayments(
            @RequestParam(required = false) UUID userId,
            @RequestParam(required = false) UUID orderId,
            @RequestParam(required = false) PaymentStatus status,
            @PageableDefault(size = 15, sort = "timestamp") Pageable pageable,
            Authentication authentication
    ) {
        UUID jwtUserId = authentication.getAuthorities()
                .stream()
                .anyMatch(a ->
                        Objects.equals(a.getAuthority(), "ROLE_admin"))
                ? userId : UUID.fromString(authentication.getName());
        Page<PaymentResponse> page = paymentService.searchPayments(jwtUserId, orderId, status, pageable);
        return ResponseEntity.ok(page);
    }

    @GetMapping("/users/{userId}/summary")
    @PreAuthorize("hasRole('admin') or @securityService.isOwner(#userId, authentication)")
    public ResponseEntity<TotalResponse> getPaymentsTotalSumForUser(
            @PathVariable("userId") UUID userId,
            @RequestParam Instant from,
            @RequestParam Instant to
    ) {
        TotalResponse response = paymentService.getPaymentsTotalSumForUser(userId, from, to);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/summary")
    @PreAuthorize("hasRole('admin')")
    public ResponseEntity<TotalResponse> getPaymentsTotalSumForAll(
            @RequestParam Instant from,
            @RequestParam Instant to
    ) {
        TotalResponse response = paymentService.getPaymentsTotalSumForAll(from, to);
        return ResponseEntity.ok(response);
    }
}
